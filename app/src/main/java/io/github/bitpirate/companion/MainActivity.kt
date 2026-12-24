package io.github.bitpirate.companion

import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.*
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private val usb by lazy { getSystemService(Context.USB_SERVICE) as UsbManager }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var port: UsbSerialPort? = null
    private var connection: android.hardware.usb.UsbDeviceConnection? = null
    private var reader: Job? = null
    private var deviceId: Int? = null
    private var generation = 0
    private var devices by mutableStateOf<List<UsbDevice>>(emptyList())
    private var selected by mutableStateOf<Int?>(null)
    private var status by mutableStateOf("Disconnected")
    private var connected by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var output by mutableStateOf("")
    private var baud by mutableIntStateOf(115200)
    private val terminal = TerminalText()
    private val usbDecoder = Utf8Chunks()
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).connectTimeout(8, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var wifi by mutableStateOf(true)
    private var ble by mutableStateOf(false)
    private var bleDevices by mutableStateOf<List<BluetoothDevice>>(emptyList())
    private val events = mutableStateListOf<String>()
    private fun event(message: String) {
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        events.add("$time · $message")
        BoardWidget.update(this, "Last session · $message")
        if (events.size > 100) events.removeAt(0)
    }
    private val bleClient by lazy {
        CompanionBleClient(this, { bleDevices = it }, {
            busy = false; connected = true; status = "Bluetooth LE connected"; event(status)
            bleClientSendPrompt()
        }, { chunk ->
            if (!hideCredentialOutput) output = (output + terminal.accept(chunk)).takeLast(60000)
        }, { message ->
            if (busy || connected) disconnect(message) else status = message
        })
    }
    private fun bleClientSendPrompt() { bleClient.send("\n") }
    private var host by mutableStateOf("192.168.4.1")
    private var received by mutableLongStateOf(0L)
    private var autoReconnect by mutableStateOf(false)
    private var hideCredentialOutput by mutableStateOf(false)
    private val permissionAction get() = "$packageName.USB_PERMISSION"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            when (intent.action) {
                permissionAction -> {
                    busy = false
                    if (device != null && usb.hasPermission(device)) open(device)
                    else status = "USB permission denied"
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device?.deviceId == deviceId) disconnect("USB device removed")
                    refresh()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> refresh()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = getSharedPreferences("connection", Context.MODE_PRIVATE)
        host = prefs.getString("host", "192.168.4.1") ?: "192.168.4.1"
        baud = prefs.getInt("baud", 115200)
        autoReconnect = prefs.getBoolean("autoReconnect", false)
        val filter = IntentFilter().apply {
            addAction(permissionAction)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else registerReceiver(receiver, filter)
        refresh()
        setContent { CompanionScreen() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Without a recreate, the system bar icons must be told about a light or dark theme change.
        enableEdgeToEdge()
    }

    private fun refresh() {
        devices = UsbSerialProber.getDefaultProber().findAllDrivers(usb).map { it.device }
        if (devices.none { it.deviceId == selected }) selected = devices.firstOrNull()?.deviceId
    }

    private fun connect() {
        val device = devices.find { it.deviceId == selected } ?: return
        if (usb.hasPermission(device)) open(device)
        else {
            busy = true
            status = "Waiting for USB permission"
            val intent = Intent(permissionAction).setPackage(packageName)
            val mutability = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or mutability)
            usb.requestPermission(device, pending)
        }
    }

    private fun connectWifi(attempt: Int = 0) {
        val url = wifiSocketUrl(host)
        if (url == null) {
            status = "Enter the Bit Pirate IP address or hostname"
            return
        }
        busy = true
        received = 0
        status = "Connecting to $url"
        val token = ++generation
        val request = Request.Builder().url(url).build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    if (token != generation) { webSocket.cancel(); return@launch }
                    busy = false
                    connected = true
                    status = "Wi-Fi connected"
                    event(status)
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch {
                    if (token == generation) {
                        received += text.toByteArray(Charsets.UTF_8).size
                        if (!hideCredentialOutput) output = (output + terminal.accept(text)).takeLast(60000)
                    }
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scope.launch { if (token == generation) wifiFailed("Wi-Fi connection closed", attempt) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scope.launch {
                    if (token == generation) wifiFailed("Wi-Fi failed: ${t.message ?: "connection error"}", attempt)
                }
            }
        })
    }

    private fun wifiFailed(message: String, attempt: Int) {
        disconnect(message)
        if (!autoReconnect || attempt >= 3) return
        val retryGeneration = generation
        status = "$message · retrying ${attempt + 1}/3"
        scope.launch {
            delay(2000L * (attempt + 1))
            if (generation == retryGeneration && wifi && !ble && !connected && !busy) connectWifi(attempt + 1)
        }
    }

    private fun open(device: UsbDevice) {
        if (port != null || busy) return
        busy = true
        status = "Opening USB serial"
        val token = ++generation
        val speed = baud
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val driver = UsbSerialProber.getDefaultProber().probeDevice(device)
                        ?: throw IOException("Unsupported USB serial device")
                    val p = driver.ports.firstOrNull() ?: throw IOException("No serial port")
                    val c = usb.openDevice(device) ?: throw IOException("Cannot open USB device")
                    try {
                        p.open(c)
                        p.setParameters(speed, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                        Pair(p, c)
                    } catch (e: Exception) {
                        runCatching { p.close() }
                        c.close()
                        throw e
                    }
                }
            }
            if (token != generation) {
                result.getOrNull()?.let { (p, c) -> runCatching { p.close() }; c.close() }
                return@launch
            }
            busy = false
            result.onFailure { status = "Connection failed: ${it.message}" }
            result.onSuccess { (p, c) ->
                port = p
                connection = c
                deviceId = device.deviceId
                connected = true
                status = "Connected · $speed baud"
                event(status)
                reader = scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val buffer = ByteArray(4096)
                            while (isActive) {
                                val count = p.read(buffer, 200)
                                if (count > 0) {
                                    val bytes = buffer.copyOf(count)
                                    withContext(Dispatchers.Main) {
                                        if (token == generation) {
                                            val chunk = usbDecoder.accept(bytes)
                                            if (!hideCredentialOutput) output = (output + terminal.accept(chunk)).takeLast(60000)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (e !is CancellationException && token == generation)
                            disconnect("Serial error: ${e.message}")
                    }
                }
            }
        }
    }

    private fun disconnect(message: String = "Disconnected") {
        generation++
        bleClient.close()
        if (connected || busy) event(message)
        socket?.cancel()
        socket = null
        reader?.cancel()
        reader = null
        val p = port
        val c = connection
        port = null
        connection = null
        deviceId = null
        terminal.reset()
        usbDecoder.reset()
        hideCredentialOutput = false
        connected = false
        busy = false
        status = message
        runCatching { p?.close() }
        runCatching { c?.close() }
    }

    private fun send(text: String) {
        if ((socket != null || wifi) && !safeWifiCommand(text)) {
            status = "Wi-Fi is read-only. Use USB for setup or other commands."
            return
        }
        if (ble) { bleClient.send(text); return }
        val ws = socket
        if (ws != null) {
            if (!ws.send(text)) disconnect("Wi-Fi send failed")
            return
        }
        val p = port ?: return
        val token = generation
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching { p.write(text.toByteArray(Charsets.UTF_8), 1000) }.exceptionOrNull()
            }
            if (error != null && token == generation) disconnect("Write failed: ${error.message}")
        }
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        disconnect()
        scope.cancel()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
        super.onDestroy()
    }

    @Composable
    private fun CompanionScreen() {
        var command by remember { mutableStateOf("") }
        var destination by remember { mutableIntStateOf(0) }
        val libraryOpen = destination == 2
        val settingsOpen = destination == 3
        var workbenchOpen by remember { mutableStateOf(false) }
        var workbenchTab by remember { mutableIntStateOf(0) }
        BackHandler(enabled = destination != 0 && !workbenchOpen) { destination = 0 }
        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants.values.all { it }) bleClient.startScan() else status = "Bluetooth permission denied"
        }
        fun scanBle() {
            if (blePermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) bleClient.startScan()
            else permissionLauncher.launch(blePermissions())
        }
        var remainingSteps by remember { mutableStateOf<List<String>>(emptyList()) }
        fun sendCommand() {
            if (!connected) return
            if (wifi && !safeWifiCommand(command + "\n")) { status = "Use USB for this command"; return }
            send(command + if (wifi || ble) "\n" else "\r")
            command = remainingSteps.firstOrNull().orEmpty()
            remainingSteps = remainingSteps.drop(1)
        }
        var deviceMenu by remember { mutableStateOf(false) }
        var baudMenu by remember { mutableStateOf(false) }
        var webAddress by remember { mutableStateOf("") }
        var webError by remember { mutableStateOf(false) }
        var showTools by remember { mutableStateOf(false) }
        val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(output.toByteArray()) }
            }.onFailure { status = "Export failed: ${it.message}" }
        }
        val context = LocalContext.current
        val scroll = rememberScrollState()
        LaunchedEffect(output) { scroll.scrollTo(scroll.maxValue) }
        WorkbenchTheme {
            Scaffold(
                contentWindowInsets = WindowInsets(0),
                bottomBar = {
                    if (!workbenchOpen) NavigationBar {
                        val items = listOf(
                            Triple("Home", Icons.Default.Home, 0),
                            Triple("Terminal", Icons.Default.List, 1),
                            Triple("Library", Icons.Default.Star, 2),
                            Triple("Settings", Icons.Default.Settings, 3)
                        )
                        items.forEach { (label, icon, index) ->
                            NavigationBarItem(selected = destination == index,
                                onClick = { destination = index },
                                icon = { Icon(icon, contentDescription = null) },
                                label = { Text(label) })
                        }
                    }
                }
            ) { insets ->
            Surface(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
                color = MaterialTheme.colorScheme.background) {
                if (workbenchOpen) {
                    WorkbenchScreen(
                        output = output, status = status, connected = connected, initialTab = workbenchTab,
                        events = events.toList(), host = host,
                        onBack = { workbenchOpen = false },
                        onCommand = { command = it; remainingSteps = emptyList(); workbenchOpen = false },
                        onConnectHost = { address ->
                            host = address; wifi = true; ble = false
                            getSharedPreferences("connection", Context.MODE_PRIVATE).edit().putString("host", address).apply()
                            workbenchOpen = false; destination = 1
                        },
                        onOpenFlash = { startActivity(Intent(this@MainActivity, FlashActivity::class.java)) },
                        onReadInfo = { send("companion info" + if (wifi || ble) "\n" else "\r") }
                    )
                    return@Surface
                }
                if (settingsOpen) {
                    CompanionSettings(
                        host = host, baud = baud, connected = connected, usbSetup = connected && !wifi && !ble && port != null,
                        autoReconnect = autoReconnect,
                        onAutoReconnect = { enabled ->
                            autoReconnect = enabled
                            getSharedPreferences("connection", Context.MODE_PRIVATE).edit().putBoolean("autoReconnect", enabled).apply()
                        },
                        onBack = { destination = 0 },
                        onSaveConnection = { address, rate ->
                            host = address
                            baud = rate
                            getSharedPreferences("connection", Context.MODE_PRIVATE).edit()
                                .putString("host", address).putInt("baud", rate).apply()
                        },
                        onPrepare = { steps ->
                            command = steps.firstOrNull().orEmpty()
                            remainingSteps = steps.drop(1)
                            destination = 1
                        },
                        onCredentials = { ssid, password ->
                            if (connected && port != null && socket == null && !wifi && !ble && validWifiCredentials(ssid, password)) {
                                hideCredentialOutput = true
                                output = "[Wi-Fi credential setup output hidden]\n"
                                terminal.reset()
                                send("connect $ssid $password" + if (wifi) "\n" else "\r")
                                destination = 1
                            }
                        },
                        onHotspot = { ssid, password ->
                            if (connected && port != null && socket == null && !wifi && !ble && validWifiCredentials(ssid, password)) {
                                hideCredentialOutput = true
                                output = "[Hotspot setup output hidden]\n"
                                terminal.reset()
                                send("ap $ssid $password" + if (wifi) "\n" else "\r")
                                destination = 1
                            }
                        },
                        onSaveHotspot = { ssid, password ->
                            if (connected && port != null && socket == null && !wifi && !ble && validWifiCredentials(ssid, password)) {
                                hideCredentialOutput = true
                                output = "[Startup hotspot setup output hidden]\n"
                                terminal.reset()
                                send("apconfig $ssid $password" + if (wifi) "\n" else "\r")
                                destination = 1
                            }
                        }
                    )
                    return@Surface
                }
                if (libraryOpen) {
                    ScriptLibrary(
                        onBack = { destination = 0 },
                        onLoad = { steps ->
                            command = steps.firstOrNull().orEmpty()
                            remainingSteps = steps.drop(1)
                            destination = 1
                        }
                    )
                    return@Surface
                }
                if (destination == 0) {
                    HomeDashboard(
                        connected = connected, status = status,
                        transport = if (ble) "Bluetooth LE" else if (wifi) "Wi-Fi" else "USB",
                        events = events.toList(),
                        onConnect = { kind ->
                            if (!connected && !busy) {
                                bleClient.stopScan()
                                wifi = kind == "Wi-Fi"; ble = kind == "BLE"; status = "Disconnected"
                                destination = 1
                            }
                        },
                        onTerminal = { destination = 1 },
                        onTool = { tab -> workbenchTab = tab; workbenchOpen = true }
                    )
                    return@Surface
                }
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("Terminal", style = MaterialTheme.typography.headlineMedium)
                            Text("Interactive session", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FilledTonalButton(onClick = { workbenchTab = 0; workbenchOpen = true }) { Text("Workbench") }
                    }
                    Surface(shape = RoundedCornerShape(50), color = if (connected)
                        MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                        Text(if (wifi && connected) "$status · $received bytes" else status,
                            Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (connected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!connected) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = wifi, onClick = { bleClient.stopScan(); wifi = true; ble = false; status = "Disconnected" },
                            enabled = !connected && !busy, label = { Text("Wi-Fi") })
                        FilterChip(selected = !wifi && !ble, onClick = { bleClient.stopScan(); wifi = false; ble = false; status = "Disconnected" },
                            enabled = !connected && !busy, label = { Text("USB") })
                        FilterChip(selected = ble, onClick = { wifi = false; ble = true; status = "Disconnected" },
                            enabled = !connected && !busy, label = { Text("BLE") })
                    }
                    }
                    if (connected) {
                        TextButton(onClick = { disconnect() }) { Text("Disconnect · ${if (ble) "BLE" else if (wifi) host else "USB"}") }
                    } else {
                    if (ble) {
                        Text("Enable companion on the board over USB with: companion on")
                        Button(onClick = { scanBle() }, enabled = !busy) { Text("Find nearby boards") }
                        bleDevices.forEach { d ->
                            OutlinedButton(onClick = {
                                busy = true; status = "Pairing Bluetooth"
                                bleClient.connect(d)
                            }, enabled = !busy) {
                                @Suppress("MissingPermission")
                                Text("${runCatching { d.name }.getOrNull() ?: "Bit Pirate"} · ${d.address}")
                            }
                        }
                        if (busy) TextButton(onClick = { disconnect() }) { Text("Cancel") }
                    } else if (wifi) {
                        Text("Unencrypted Wi-Fi · status and help only. Use USB for passwords.")
                        OutlinedTextField(value = host, onValueChange = { host = it },
                            modifier = Modifier.fillMaxWidth(), singleLine = true,
                            enabled = !connected && !busy, label = { Text("Bit Pirate IP or hostname") },
                            placeholder = { Text("192.168.1.50") })
                        Button(onClick = { if (connected || busy) disconnect() else connectWifi() },
                            enabled = connected || busy || host.isNotBlank()) {
                            Text(if (connected) "Disconnect" else if (busy) "Cancel" else "Connect over Wi-Fi")
                        }
                    } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box {
                            OutlinedButton(onClick = { deviceMenu = true }, enabled = !connected && !busy) {
                                Text(selected?.let { "USB $it" } ?: "Select USB")
                            }
                            DropdownMenu(expanded = deviceMenu, onDismissRequest = { deviceMenu = false }) {
                                if (devices.isEmpty()) DropdownMenuItem(text = { Text("No serial devices") }, onClick = { deviceMenu = false })
                                devices.forEach { d ->
                                    DropdownMenuItem(text = { Text("${d.productName ?: "USB serial"} · ${d.deviceId}") },
                                        onClick = { selected = d.deviceId; deviceMenu = false })
                                }
                            }
                        }
                        Box {
                            OutlinedButton(onClick = { baudMenu = true }, enabled = !connected && !busy) { Text("$baud") }
                            DropdownMenu(expanded = baudMenu, onDismissRequest = { baudMenu = false }) {
                                listOf(9600, 57600, 115200, 230400, 460800).forEach { rate ->
                                    DropdownMenuItem(text = { Text("$rate") }, onClick = { baud = rate; baudMenu = false })
                                }
                            }
                        }
                        Button(onClick = { if (connected) disconnect() else connect() },
                            enabled = connected || (!busy && selected != null)) {
                            Text(if (connected) "Disconnect" else "Connect")
                        }
                    }
                    }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!wifi && !ble) TextButton(onClick = { refresh() }) { Text("Refresh") }
                        TextButton(onClick = { output = "" }) { Text("Clear") }
                        TextButton(onClick = { export.launch("bit-pirate-session.txt") }, enabled = output.isNotEmpty()) { Text("Export") }
                        TextButton(onClick = { showTools = !showTools }) { Text(if (showTools) "Less" else "Tools") }
                        TextButton(onClick = { destination = 2 }) { Text("Scripts") }
                    }
                    if (hideCredentialOutput) TextButton(onClick = {
                        terminal.reset()
                        hideCredentialOutput = false
                        output += "\n[Output resumed. Check Wi-Fi status.]\n"
                    }) { Text("Resume output") }
                    Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp))
                        .background(Color(0xff101b18)).padding(14.dp)
                        .verticalScroll(scroll).horizontalScroll(rememberScrollState())) {
                        Text(output.ifEmpty { "Connect to Bit Pirate to view terminal output." },
                            color = Color(0xffa5efce), fontFamily = FontFamily.Monospace,
                            softWrap = false)
                    }
                    if (showTools) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Tab" to "\t", "Esc" to "\u001b", "↑" to "\u001b[A", "↓" to "\u001b[B",
                            "←" to "\u001b[D", "→" to "\u001b[C", "Ctrl+C" to "\u0003").forEach { (label, value) ->
                            OutlinedButton(onClick = { send(value) }, enabled = connected) { Text(label) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = command, onValueChange = { command = it },
                            modifier = Modifier.weight(1f), singleLine = true, label = { Text("CLI command") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = {
                                sendCommand()
                            }))
                        Button(onClick = { sendCommand() }, enabled = connected) { Text("Send") }
                    }
                    if (remainingSteps.isNotEmpty()) {
                        TextButton(onClick = { remainingSteps = emptyList(); command = "" }) {
                            Text("${remainingSteps.size} further steps queued · Cancel")
                        }
                    }
                    if (showTools) TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://github.com/geo-tp/ESP32-Bit-Pirate/wiki/00-Terminal"))) }
                    }) { Text("Official terminal guide ↗") }
                    if (showTools) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = webAddress, onValueChange = { webAddress = it; webError = false },
                            modifier = Modifier.weight(1f), singleLine = true, label = { Text("Web CLI address") },
                            isError = webError)
                        Button(onClick = {
                            val uri = android.net.Uri.parse(webAddress.trim())
                            if (uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank()) {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                    .onFailure { webError = true }
                            } else webError = true
                        }) { Text("Open ↗") }
                    }
                }
            }
            }
        }
    }
}
