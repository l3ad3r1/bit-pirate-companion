package io.github.bitpirate.companion

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal data class BoardProfile(val name: String, val address: String, val mac: String)
internal fun parseBoardInfo(output: String): Map<String, String> {
    val line = output.lineSequence().lastOrNull { it.contains("BPINFO chip=") } ?: return emptyMap()
    return Regex("""(chip|flash|heap|psram|uptime|mac|version)=([^\s]+)""")
        .findAll(line.substringAfter("BPINFO ")).associate { it.groupValues[1] to it.groupValues[2] }
}
internal fun isMainPrompt(output: String): Boolean =
    Regex("""(?:^|[\r\n])(?:HIZ|WIFI)>\s*$""").containsMatchIn(output.takeLast(80))

private fun profileJson(profiles: List<BoardProfile>): String = JSONArray().apply {
    profiles.forEach { put(JSONObject().put("name", it.name).put("address", it.address).put("mac", it.mac)) }
}.toString()

private fun parseProfiles(raw: String): List<BoardProfile> {
    val a = JSONArray(raw)
    require(a.length() <= 100)
    return (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        val p = BoardProfile(o.getString("name").take(60), o.getString("address"), o.optString("mac").take(17))
        require(p.name.isNotBlank() && wifiSocketUrl(p.address) != null)
        require(p.mac.isEmpty() || Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}").matches(p.mac))
        p
    }.distinctBy { it.address }
}
internal fun readLimited(context: Context, uri: Uri, limit: Int): ByteArray {
    val stream = context.contentResolver.openInputStream(uri) ?: error("Cannot open file")
    return stream.use {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            require(out.size() + n <= limit) { "File is too large" }
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }
}

@Composable
internal fun WorkbenchScreen(output: String, status: String, connected: Boolean, initialTab: Int = 0,
    events: List<String>, host: String, onBack: () -> Unit, onCommand: (String) -> Unit,
    onConnectHost: (String) -> Unit, onOpenFlash: () -> Unit, onReadInfo: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("boards", Context.MODE_PRIVATE) }
    var profiles by remember {
        mutableStateOf(runCatching { parseProfiles(prefs.getString("profiles", "[]") ?: "[]") }.getOrDefault(emptyList()))
    }
    fun save(list: List<BoardProfile>) {
        profiles = list
        prefs.edit().putString("profiles", profileJson(list)).apply()
    }
    var tab by remember { mutableIntStateOf(initialTab.coerceIn(0, 4)) }
    var live by remember { mutableStateOf(false) }
    val latestOutput by rememberUpdatedState(output)
    val refreshInfo by rememberUpdatedState(onReadInfo)
    LaunchedEffect(live, connected, tab) {
        while (live && connected && tab == 0) {
            kotlinx.coroutines.delay(10000)
            if (isMainPrompt(latestOutput)) refreshInfo()
        }
    }
    var query by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("My board") }
    var address by remember { mutableStateOf(host) }
    var notice by remember { mutableStateOf("") }
    var appSize by remember { mutableIntStateOf(0) }
    var imageResult by remember { mutableStateOf("") }
    var partitionResult by remember { mutableStateOf("") }
    var qr by remember { mutableStateOf<String?>(null) }
    var pins by remember { mutableStateOf(prefs.getStringSet("pins", emptySet())!!.toSet()) }
    val info = remember(output) { parseBoardInfo(output) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(profileJson(profiles).toByteArray()) }
                ?: error("Cannot open destination")
            notice = "Profiles exported"
        }.onFailure { notice = it.message.orEmpty() }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                val list = withContext(Dispatchers.IO) { parseProfiles(readLimited(context, uri, 128000).decodeToString()) }
                save((profiles + list).distinctBy { it.address }); notice = "Profiles imported"
            }.onFailure { notice = "Import failed: ${it.message}" }
        }
    }
    val scanQr = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) runCatching {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = com.google.zxing.RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            val result = com.google.zxing.MultiFormatReader().decode(
                com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)))
            val list = parseProfiles(result.text)
            save((profiles + list).distinctBy { it.address })
            notice = "QR profile imported"
        }.onFailure { notice = "Could not read a valid board profile QR" }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            appSize = 0; partitionResult = ""
            runCatching {
                val bytes = withContext(Dispatchers.IO) { readLimited(context, uri, 16 * 1024 * 1024) }
                val check = withContext(Dispatchers.Default) { inspectEspImage(bytes) }
                imageResult = check.summary + if (check.valid) "" else " · incompatible or invalid"
                if (check.valid) appSize = bytes.size
            }.onFailure { imageResult = "Image check failed: ${it.message}" }
        }
    }
    val partitionPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                val bytes = withContext(Dispatchers.IO) { readLimited(context, uri, 4096) }
                partitionResult = inspectPartitions(bytes, appSize).summary
            }.onFailure { partitionResult = "Partition check failed: ${it.message}" }
        }
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("Workbench tools", "Device and firmware utilities", onBack)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Device", "Profiles", "Commands", "Firmware", "History").forEachIndexed { i, label ->
                FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(label) })
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (tab) {
                0 -> {
                    Text("Connection doctor", style = MaterialTheme.typography.titleLarge)
                    Text(status, color = MaterialTheme.colorScheme.primary)
                    if (!connected) {
                        Text("Choose Wi-Fi, USB or BLE on the terminal screen. For Wi-Fi, check that the phone and board share a network. For USB, check host permission and the cable.")
                    } else {
                        Text("Request device information from compatible custom firmware.")
                        Button(onClick = onReadInfo) { Text("Refresh device info") }
                        Text("Use at the main CLI prompt. The reply appears below.")
                        Row {
                            Switch(checked = live, onCheckedChange = { live = it })
                            Text("Refresh every 10 seconds at the main prompt", Modifier.padding(start = 8.dp, top = 12.dp))
                        }
                    }
                    Text("Device passport", style = MaterialTheme.typography.titleLarge)
                    if (info.isEmpty()) Text("No device information received yet.")
                    else {
                        listOf("chip" to "Chip", "mac" to "MAC", "version" to "Firmware", "flash" to "Flash bytes",
                            "psram" to "PSRAM bytes", "heap" to "Free heap bytes", "uptime" to "Uptime seconds").forEach { (key, label) ->
                            Text("$label · ${info[key] ?: "Unknown"}")
                        }
                    }
                }
                1 -> {
                    Text("Remember boards", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(name, { name = it.take(60) }, label = { Text("Board name") }, singleLine = true)
                    OutlinedTextField(address, { address = it }, label = { Text("Wi-Fi address") }, singleLine = true)
                    Button(onClick = {
                        save((profiles.filterNot { it.address == address.trim() } + BoardProfile(name.trim(), address.trim(), info["mac"].orEmpty())))
                        notice = "Profile saved"
                    }, enabled = name.isNotBlank() && wifiSocketUrl(address) != null) { Text("Save profile") }
                    profiles.forEach { p ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                Text(p.address + if (p.mac.isNotEmpty()) " · ${p.mac}" else "")
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    TextButton(onClick = { onConnectHost(p.address) }, enabled = !connected) { Text("Use address") }
                                    TextButton(onClick = { qr = profileJson(listOf(p)) }) { Text("Share QR") }
                                    TextButton(onClick = { save(profiles - p) }) { Text("Remove") }
                                }
                            }
                        }
                    }
                    Row {
                        OutlinedButton(onClick = { export.launch("bit-pirate-profiles.json") }) { Text("Export") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { import.launch(arrayOf("application/json", "text/*")) }) { Text("Import") }
                    }
                    OutlinedButton(onClick = { scanQr.launch(null) }) { Text("Scan profile QR") }
                    Text("Profiles contain addresses and device IDs. Passwords are excluded.")
                }
                2 -> {
                    Text("Command palette", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(query, { query = it }, label = { Text("Search commands") }, singleLine = true)
                    val commands = listOf(
                        Triple("companion info", "Read board identity and health", "device firmware memory"),
                        Triple("help", "Open firmware help", "guide commands"),
                        Triple("mode wifi", "Enter Wi-Fi mode", "network"),
                        Triple("apconfig", "Show saved startup hotspot name", "wifi settings"),
                        Triple("system", "Open system information menu", "hardware status"),
                        Triple("companion off", "Stop the BLE companion", "bluetooth disconnect")
                    )
                    commands.filter { "${it.first} ${it.second} ${it.third}".contains(query, true) }
                        .sortedByDescending { it.first in pins }.forEach { (cmd, desc, _) ->
                        Row(Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { onCommand(cmd) }, modifier = Modifier.weight(1f)) {
                                Column(Modifier.fillMaxWidth()) { Text(cmd); Text(desc, style = MaterialTheme.typography.bodySmall) }
                            }
                            TextButton(onClick = {
                                pins = if (cmd in pins) pins - cmd else pins + cmd
                                prefs.edit().putStringSet("pins", pins).apply()
                            }) { Text(if (cmd in pins) "Unpin" else "Pin") }
                        }
                    }
                    Text("Selecting a command prepares it in the terminal for review.")
                }
                3 -> {
                    Text("Firmware library", style = MaterialTheme.typography.titleLarge)
                    Text("Bit Pirate Workbench 1.9 · ESP32-S3 Super Mini · 4 MB")
                    Text("Upstream creator geo-tp. Custom build adds persistent hotspot settings, BLE companion and device health.")
                    TextButton(onClick = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/geo-tp/ESP32-Bit-Pirate")))
                    }) { Text("Upstream repository ↗") }
                    HorizontalDivider()
                    CommunityPanel()
                    HorizontalDivider()
                    Text("Firmware inspection", style = MaterialTheme.typography.titleLarge)
                    Text("Check an ESP32-S3 4 MB application image and its matching partition table before flashing.")
                    Button(onClick = { imagePicker.launch(arrayOf("application/octet-stream", "*/*")) }) { Text("Choose app image") }
                    if (imageResult.isNotEmpty()) Text(imageResult)
                    OutlinedButton(onClick = { partitionPicker.launch(arrayOf("*/*")) }, enabled = appSize > 0) { Text("Choose partition table") }
                    if (partitionResult.isNotEmpty()) Text(partitionResult)
                    Text("This check does not verify board identity, signatures, bootloader compatibility or a complete flash package.")
                    HorizontalDivider()
                    Text("Flashing and recovery", style = MaterialTheme.typography.titleLarge)
                    Text("Back up the full flash first. Enter ROM download mode by holding BOOT while resetting. Verify the chip, flash size and offsets in your flasher before writing.")
                    Button(onClick = onOpenFlash, enabled = !connected) { Text("Open USB firmware manager") }
                    if (connected) Text("Disconnect the terminal before opening the firmware manager.")
                }
                4 -> {
                    Text("Session timeline", style = MaterialTheme.typography.titleLarge)
                    if (events.isEmpty()) Text("No connection events this session.")
                    events.asReversed().forEach { Text(it) }
                    Text("Events are kept in memory for this session.")
                }
            }
            if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.primary)
        }
    }
    qr?.let { value ->
        AlertDialog(onDismissRequest = { qr = null }, title = { Text("Board profile") },
            text = {
                val bitmap = remember(value) { makeProfileQr(value) }
                if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = "Profile QR code", modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                else Text("Profile too large for QR")
            },
            confirmButton = { TextButton(onClick = { qr = null }) { Text("Close") } },
            dismissButton = { TextButton(onClick = {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value), "Share profile"))
                qr = null
            }) { Text("Share text") } })
    }
}
