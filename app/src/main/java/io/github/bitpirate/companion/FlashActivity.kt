package io.github.bitpirate.companion

import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hoho.android.usbserial.driver.UsbSerialProber
import io.github.dzarda7.espflasher.Flasher
import io.github.dzarda7.espflasher.UsbSerialBridge
import kotlinx.coroutines.*
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class FlashActivity : ComponentActivity() {
    private val usb get() = getSystemService(USB_SERVICE) as UsbManager
    private val executor = Executors.newSingleThreadExecutor()
    private val worker = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val session = AtomicReference<Flasher?>()
    private var devices by mutableStateOf<List<UsbDevice>>(emptyList())
    private var busy by mutableStateOf(false)
    private var connected by mutableStateOf(false)
    private var backupSaved by mutableStateOf(false)
    private var message by mutableStateOf("Connect a USB serial board in ROM download mode.")
    private var boardMac by mutableStateOf("")
    private var boot by mutableStateOf<ByteArray?>(null)
    private var table by mutableStateOf<ByteArray?>(null)
    private var app by mutableStateOf<ByteArray?>(null)
    private var restoreImage by mutableStateOf<ByteArray?>(null)
    private var restoreConfirm by mutableStateOf(false)
    private var matchesBoard by mutableStateOf(false)
    private var originalTable: ByteArray? = null
    private var backup: ByteArray? = null
    private var confirm by mutableStateOf(false)
    private var progress by mutableStateOf("")
    private val action get() = "$packageName.FLASH_USB"
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != action) return
            @Suppress("DEPRECATION")
            val d = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            if (d != null && usb.hasPermission(d)) open(d) else message = "USB permission denied"
        }
    }
    private fun refresh() {
        devices = UsbSerialProber.getDefaultProber().findAllDrivers(usb).map { it.device }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, IntentFilter(action), RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(receiver, IntentFilter(action))
        refresh()
        setContent { WorkbenchTheme { Screen() } }
    }
    private fun request(d: UsbDevice) {
        if (usb.hasPermission(d)) open(d)
        else {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            usb.requestPermission(d, PendingIntent.getBroadcast(this, 12, Intent(action).setPackage(packageName), flags))
        }
    }
    private fun open(d: UsbDevice) = scope.launch {
        busy = true; backupSaved = false; backup = null
        runCatching {
            val info = withContext(worker) {
                session.getAndSet(null)?.close()
                val driver = UsbSerialProber.getDefaultProber().probeDevice(d) ?: error("Unsupported USB device")
                val bridge = UsbSerialBridge(usb, driver) { _, _ -> }
                val f = try { Flasher(bridge) } catch (e: Exception) { bridge.close(); throw e }
                try {
                    f.connect()
                    val chip = f.chip()
                    val size = f.detectFlashSize()
                    require(chip == "ESP32-S3" && size == 0x400000) { "Only ESP32-S3 with 4 MB flash is supported (found $chip, $size bytes)" }
                    val mac = f.readMac()
                    val security = f.securityInfo()
                    require(security.none { it.second && (it.first.equals("Flash encryption", true) || it.first.equals("Secure boot", true) || it.first.equals("Secure download mode", true)) }) {
                        "Encrypted flash or secure boot requires a dedicated signed-image workflow"
                    }
                    originalTable = f.readFlash(0x8000, 3072) { _, _ -> }
                    session.set(f); mac
                } catch (e: Exception) { f.close(); throw e }
            }
            boardMac = info; connected = true; message = "Connected · $info · ESP32-S3 4 MB"
        }.onFailure { connected = false; message = "Connection failed: ${it.message}" }
        busy = false
    }
    private fun readBackup() = scope.launch {
        busy = true; message = "Reading full flash backup"
        runCatching {
            backup = withContext(worker) {
                session.get()!!.readFlash(0, 0x400000) { done, total ->
                    runOnUiThread { progress = "Backup ${done * 100 / total}%" }
                }
            }
            message = "Backup read. Save it to a file before flashing."
        }.onFailure { message = "Backup failed: ${it.message}"; backup = null }
        busy = false; progress = ""
    }
    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val data = backup
        if (uri != null && data != null) scope.launch {
            busy = true
            runCatching {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(data) } ?: error("Cannot save backup")
                }
                backupSaved = true; message = "Full flash backup saved"
            }.onFailure { message = "Save failed: ${it.message}" }
            busy = false
        }
    }
    private fun validBundle(): Boolean {
        val b = boot ?: return false
        val t = table ?: return false
        val a = app ?: return false
        val old = originalTable ?: return false
        return b.size <= 0x8000 && t.size <= 0x1000 && t.copyOf(3072).contentEquals(old) &&
            inspectEspImage(b).valid && inspectEspImage(a).valid && inspectPartitions(t, a.size).valid
    }
    private fun flash() = scope.launch {
        if (!validBundle() || !backupSaved || busy) return@launch
        busy = true; message = "Writing and verifying. Keep USB connected."
        val images = listOf(0 to boot!!, 0x8000 to table!!, 0x10000 to app!!)
        runCatching {
            withContext(worker) {
                val f = session.get() ?: error("Board disconnected")
                require(f.readMac() == boardMac && f.detectFlashSize() == 0x400000) { "Board identity changed" }
                require(f.readFlash(0x8000, 3072) { _, _ -> }.contentEquals(originalTable!!)) { "Partition table changed" }
                for ((offset, bytes) in images) {
                    f.flash(bytes, offset) { done, total -> runOnUiThread { progress = "Writing 0x${offset.toString(16)} · ${done * 100 / total}%" } }
                    val read = f.readFlash(offset, bytes.size) { _, _ -> }
                    require(MessageDigest.getInstance("SHA-256").digest(read).contentEquals(MessageDigest.getInstance("SHA-256").digest(bytes))) {
                        "Readback mismatch at 0x${offset.toString(16)}"
                    }
                }
                f.reset()
                session.getAndSet(null)?.close()
            }
            connected = false; backupSaved = false; backup = null
            message = "Flash verified by readback. Board reset."
        }.onFailure {
            message = "Flash failed: ${it.message}. Keep the backup and reconnect in ROM mode for recovery."
            withContext(worker) { runCatching { session.getAndSet(null)?.close() } }
            connected = false; backupSaved = false
        }
        busy = false; progress = ""
        notifyOperation(this@FlashActivity, message)
    }
    private fun restore() = scope.launch {
        val bytes = restoreImage ?: return@launch
        if (!backupSaved || !matchesBoard || busy) return@launch
        busy = true; message = "Restoring full flash. Keep USB connected."
        runCatching {
            withContext(worker) {
                val f = session.get() ?: error("Board disconnected")
                require(f.readMac() == boardMac && f.detectFlashSize() == 0x400000) { "Board identity changed" }
                f.flash(bytes, 0) { done, total ->
                    runOnUiThread { progress = "Restore ${done * 100 / total}%" }
                }
                val read = f.readFlash(0, bytes.size) { _, _ -> }
                require(MessageDigest.getInstance("SHA-256").digest(read).contentEquals(MessageDigest.getInstance("SHA-256").digest(bytes))) {
                    "Restore readback mismatch"
                }
                f.reset()
                session.getAndSet(null)?.close()
            }
            message = "Full flash restored and verified. Board reset."
        }.onFailure {
            message = "Restore failed: ${it.message}. Reconnect in ROM mode to recover."
            withContext(worker) { runCatching { session.getAndSet(null)?.close() } }
        }
        connected = false; backupSaved = false; backup = null; restoreImage = null
        busy = false; progress = ""; matchesBoard = false
        notifyOperation(this@FlashActivity, message)
    }
    override fun onDestroy() {
        unregisterReceiver(receiver)
        scope.cancel()
        executor.execute { runCatching { session.getAndSet(null)?.close() } }
        worker.close()
        super.onDestroy()
    }
    @Composable private fun Screen() {
        val bootPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                runCatching { withContext(Dispatchers.IO) { readLimited(this@FlashActivity, uri, 0x8000) } }
                    .onSuccess { boot = it; message = "Bootloader selected" }.onFailure { message = "Invalid bootloader file" }
            }
        }
        val tablePick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                runCatching { withContext(Dispatchers.IO) { readLimited(this@FlashActivity, uri, 4096) } }
                    .onSuccess { table = it; message = "Partition table selected" }.onFailure { message = "Invalid partition file" }
            }
        }
        val appPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                runCatching { withContext(Dispatchers.IO) { readLimited(this@FlashActivity, uri, 0x3f0000) } }
                    .onSuccess { app = it; message = "Application selected" }.onFailure { message = "Invalid application file" }
            }
        }
        val restorePick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch {
                restoreImage = null; matchesBoard = false
                runCatching {
                    val bytes = withContext(Dispatchers.IO) { readLimited(this@FlashActivity, uri, 0x400000) }
                    require(bytes.size == 0x400000) { "Expected a full 4 MB backup" }
                    require(inspectEspImage(bytes.copyOfRange(0, 0x8000)).valid &&
                        inspectEspImage(bytes.copyOfRange(0x10000, bytes.size)).valid &&
                        inspectPartitions(bytes.copyOfRange(0x8000, 0x8c00), 1).valid) { "Backup image or layout is invalid" }
                    restoreImage = bytes; message = "Backup selected. Confirm it belongs to this board."
                }.onFailure { message = "Invalid backup: ${it.message}" }
            }
        }
        val bundleValid = remember(boot, table, app, connected, boardMac) { validBundle() }
        BackHandler(enabled = busy) { }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ScreenHeader("USB firmware manager", "Backup, flash and recover") { if (!busy) finish() }
                Text(message); if (progress.isNotEmpty()) Text(progress)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!connected) {
                    OutlinedButton(onClick = { refresh() }, enabled = !busy) { Text("Refresh USB devices") }
                    devices.forEach { d -> Button(onClick = { request(d) }, enabled = !busy) { Text(d.productName ?: d.deviceName) } }
                }
                if (connected) {
                    Text("Board · $boardMac")
                    Button(onClick = { readBackup() }, enabled = !busy) { Text("Read full flash backup") }
                    if (backup != null) Button(onClick = { saveBackup.launch("esp32-$boardMac-backup.bin") }, enabled = !busy) { Text("Save backup file") }
                }
                HorizontalDivider()
                Text("Select matching build artifacts")
                OutlinedButton(onClick = {
                    runCatching {
                        val base = "workbench-s3-4mb"
                        val manifest = org.json.JSONObject(assets.open("$base/manifest.json").bufferedReader().use { it.readText() })
                        fun load(name: String): ByteArray {
                            val bytes = assets.open("$base/$name").use { it.readBytes() }
                            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
                            require(hash == manifest.getJSONObject("files").getString(name)) { "Bundled image hash mismatch" }
                            return bytes
                        }
                        Triple(load("bootloader.bin"), load("partitions.bin"), load("firmware.bin"))
                    }.onSuccess { (b, t, a) -> boot = b; table = t; app = a; message = "Bundled workbench images loaded and verified" }
                        .onFailure { message = "Could not load bundled firmware: ${it.message}" }
                }, enabled = !busy) { Text("Load bundled Workbench 1.9 · S3 4 MB") }
                OutlinedButton(onClick = { bootPick.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Bootloader · ${if (boot == null) "Select" else "Selected"}") }
                OutlinedButton(onClick = { tablePick.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Partitions · ${if (table == null) "Select" else "Selected"}") }
                OutlinedButton(onClick = { appPick.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Application · ${if (app == null) "Select" else "Selected"}") }
                Text("Only matching 4 MB S3 images with the existing partition layout are accepted. Keep the backup private.")
                Button(onClick = { confirm = true }, enabled = connected && backupSaved && !busy && bundleValid) { Text("Review and flash") }
                if (connected && boot != null && table != null && app != null && !bundleValid)
                    Text("Images are invalid or the partition table differs from the board. Flashing is blocked.")
                HorizontalDivider()
                Text("Recovery", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = { restorePick.launch(arrayOf("*/*")) }, enabled = connected && !busy) { Text("Select full flash backup") }
                if (restoreImage != null) {
                    Row {
                        Checkbox(checked = matchesBoard, onCheckedChange = { matchesBoard = it })
                        Text("This backup belongs to $boardMac", Modifier.padding(top = 12.dp))
                    }
                    Button(onClick = { restoreConfirm = true }, enabled = connected && backupSaved && matchesBoard && !busy) {
                        Text("Review full restore")
                    }
                    Text("Save a backup of the current board first. Restore replaces all flash contents, including settings.")
                }
            }
            if (restoreConfirm) AlertDialog(onDismissRequest = { restoreConfirm = false },
                title = { Text("Restore all flash on $boardMac?") },
                text = { Text("This overwrites firmware, settings and files with the selected backup. Verify that the backup belongs to this board.") },
                confirmButton = { TextButton(onClick = { restoreConfirm = false; restore() }) { Text("Restore") } },
                dismissButton = { TextButton(onClick = { restoreConfirm = false }) { Text("Cancel") } })
            if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Flash $boardMac?") },
                text = { Text("Write the selected bootloader, partition table and application over USB. A saved full backup is required. Keep the cable connected until verification finishes.") },
                confirmButton = { TextButton(onClick = { confirm = false; flash() }) { Text("Flash") } },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
        }
    }
}
