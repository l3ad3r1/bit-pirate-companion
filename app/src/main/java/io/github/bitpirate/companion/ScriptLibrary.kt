package io.github.bitpirate.companion

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

internal data class CliScript(val title: String, val description: String, val lines: List<String>)
internal data class PythonExample(val file: String, val description: String)

private val builtIns = listOf(
    CliScript("Command help", "Open the firmware help selector.", listOf("help")),
    CliScript("Quick guide", "Open the firmware guide and examples.", listOf("man")),
    CliScript("Mode selector", "Choose a protocol mode on the device.", listOf("mode")),
    CliScript("System status", "Open the interactive system shell for device information.", listOf("system")),
    CliScript("Pin profiles", "Open the pin profile shell. Review settings before saving.", listOf("profile")),
    CliScript("Wi-Fi status", "Enter Wi-Fi mode, then request status. Finish any prompts before sending the next step.", listOf("mode wifi", "status")),
    CliScript("Explore firmware", "Open help, then the guide. Send each step after closing the previous menu.", listOf("help", "man"))
)

private val examples = listOf(
    PythonExample("bpio2_status.py", "Read BPIO2 adapter status."),
    PythonExample("bpio2_gpio.py", "GPIO adapter example. Requires BPIO2 support."),
    PythonExample("bpio2_i2c_scan.py", "Scan an attached I2C bus using BPIO2."),
    PythonExample("bpio2_spi_jedec.py", "Read an SPI device's JEDEC identification through BPIO2."),
    PythonExample("bpio2_spi_read.py", "Read an attached SPI device through BPIO2."),
    PythonExample("i2c_identify_all.py", "Identify devices on an attached I2C bus."),
    PythonExample("i2c_dump_eeprom_hex.py", "Read an I2C EEPROM as hex."),
    PythonExample("i2c_dump_eeprom_bin.py", "Read an I2C EEPROM into a binary file."),
    PythonExample("spi_dump_flash_hex.py", "Read SPI flash into a hex file."),
    PythonExample("spi_dump_flash_bin.py", "Read SPI flash into a binary file."),
    PythonExample("spi_dump_eeprom_hex.py", "Read an SPI EEPROM as hex."),
    PythonExample("spi_dump_eeprom_bin.py", "Read an SPI EEPROM into a binary file."),
    PythonExample("uart_read_log.py", "Log data from an attached UART."),
    PythonExample("uart_connect_helper.py", "Interactive UART connection helper."),
    PythonExample("wifi_networks_log.py", "Log nearby Wi-Fi network information."),
    PythonExample("led_custom_animation.py", "Send a custom animation to an attached LED."),
    PythonExample("gps_util.py", "Parse NMEA data from a connected GPS module."),
    PythonExample("dio_wait_and_pulse.py", "Wait for a digital input and pulse an output.")
)

internal fun parseCliLines(text: String): List<String>? {
    if (text.length > 16000) return null
    val lines = text.lineSequence().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
    if (lines.isEmpty() || lines.size > 100 || lines.any { line ->
            line.length > 256 || line.any { it.code < 32 || it.code == 127 }
        }) return null
    return lines
}

private fun loadCustom(context: Context): List<CliScript> = runCatching {
    val array = JSONArray(context.getSharedPreferences("scripts", Context.MODE_PRIVATE).getString("items", "[]"))
    (0 until array.length()).mapNotNull { i ->
        val obj = array.getJSONObject(i)
        val lines = parseCliLines(obj.getString("commands")) ?: return@mapNotNull null
        CliScript(obj.getString("title"), obj.optString("description"), lines)
    }
}.getOrDefault(emptyList())

private fun saveCustom(context: Context, scripts: List<CliScript>) {
    val array = JSONArray()
    scripts.forEach {
        array.put(JSONObject().put("title", it.title).put("description", it.description)
            .put("commands", it.lines.joinToString("\n")))
    }
    context.getSharedPreferences("scripts", Context.MODE_PRIVATE).edit().putString("items", array.toString()).apply()
}

private const val REPO = "https://github.com/geo-tp/ESP32-Bit-Pirate-Scripts"
private const val RAW = "https://raw.githubusercontent.com/geo-tp/ESP32-Bit-Pirate-Scripts/main/"

private fun cachedExample(context: Context, name: String) =
    java.io.File(context.filesDir, "python-examples/$name")

private fun exampleBytes(context: Context, name: String): ByteArray {
    require(examples.any { it.file == name })
    val file = cachedExample(context, name)
    if (file.isFile && file.length() <= 262144) return file.readBytes()
    val connection = URL(RAW + name).openConnection().apply {
        connectTimeout = 10000
        readTimeout = 10000
    }
    val bytes = connection.getInputStream().use { input ->
        val buffer = ByteArray(8192)
        val result = java.io.ByteArrayOutputStream()
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(result.size() + count <= 262144) { "File too large" }
            result.write(buffer, 0, count)
        }
        result.toByteArray()
    }
    file.parentFile?.mkdirs()
    file.writeBytes(bytes)
    return bytes
}

@Composable
internal fun ScriptLibrary(onBack: () -> Unit, onLoad: (List<String>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var custom by remember { mutableStateOf(loadCustom(context)) }
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var editIndex by remember { mutableIntStateOf(-1) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var download by remember { mutableStateOf<PythonExample?>(null) }
    var cached by remember { mutableStateOf(examples.filter { cachedExample(context, it.file).isFile }.map { it.file }.toSet()) }
    BackHandler { if (editing) { editing = false; message = "" } else onBack() }

    fun openUrl(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { message = "Could not open link" }
    }
    val savePython = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-python")) { uri ->
        val example = download
        download = null
        if (uri != null && example != null) scope.launch {
            message = "Downloading ${example.file}…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = exampleBytes(context, example.file)
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: error("Cannot open destination")
                }
            }
            cached = examples.filter { cachedExample(context, it.file).isFile }.map { it.file }.toSet()
            message = result.fold({ "Saved ${example.file}" }, { "Download failed: ${it.message}" })
        }
    }
    val importText = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                    val chars = CharArray(16001)
                    var size = 0
                    while (size < chars.size) {
                        val n = reader.read(chars, size, chars.size - size)
                        if (n < 0) break
                        size += n
                    }
                    String(chars, 0, size)
                }
            }.getOrNull()
            if (text == null || parseCliLines(text) == null) message = "Invalid or oversized script file"
            else {
                editIndex = -1
                title = "Imported script"
                description = ""
                body = text
                editing = true
            }
        }
    }
    val exportText = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(body) }
                ?: error("Cannot open destination")
        }.onSuccess { message = "Script exported" }.onFailure { message = "Export failed" }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("Script library", "Browse and manage scripts", onBack)
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
        if (editing) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(80) }, label = { Text("Title") })
                OutlinedTextField(description, { description = it.take(300) }, label = { Text("Description") })
                Text("One CLI command per line. Lines starting with # are comments.")
                OutlinedTextField(body, { body = it.take(16001) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Commands") }, minLines = 6)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val lines = parseCliLines(body)
                        if (title.isBlank() || lines == null) message = "Enter a title and valid commands"
                        else {
                            val updated = custom.toMutableList()
                            val item = CliScript(title.trim(), description.trim(), lines)
                            if (editIndex in updated.indices) updated[editIndex] = item else updated.add(item)
                            custom = updated
                            saveCustom(context, custom)
                            editing = false
                            tab = 1
                            message = "Script saved"
                        }
                    }) { Text("Save") }
                    TextButton(onClick = { editing = false; message = "" }) { Text("Cancel") }
                    TextButton(onClick = { exportText.launch("bit-pirate-script.txt") }) { Text("Export") }
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Built-in", "My scripts", "Python").forEachIndexed { index, name ->
                    FilterChip(selected = tab == index, onClick = { tab = index; message = "" }, label = { Text(name) })
                }
            }
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(),
                singleLine = true, label = { Text("Search scripts") })
            if (tab == 1) Row {
                TextButton(onClick = {
                    editIndex = -1; title = ""; description = ""; body = ""; editing = true; message = ""
                }) { Text("New script") }
                TextButton(onClick = { importText.launch(arrayOf("text/*", "application/octet-stream")) }) { Text("Import") }
            }
            if (tab == 2) {
                Text("Official Python examples run on a computer with bit-pirate installed. Download or view source here.")
                TextButton(onClick = { openUrl(REPO) }) { Text("Official repository ↗") }
            }
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab != 2) {
                    val scripts = if (tab == 0) builtIns else custom
                    items(scripts.withIndex().filter {
                        (it.value.title + " " + it.value.description + " " + it.value.lines.joinToString(" ")).contains(query, true)
                    }) { indexed ->
                        val script = indexed.value
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(script.title, style = MaterialTheme.typography.titleMedium)
                                Text(script.description)
                                Text(script.lines.joinToString("\n"), fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.primary)
                                Row {
                                    TextButton(onClick = { onLoad(script.lines) }) { Text("Load to terminal") }
                                    if (tab == 1) {
                                        TextButton(onClick = {
                                            editIndex = indexed.index; title = script.title
                                            description = script.description; body = script.lines.joinToString("\n")
                                            editing = true; message = ""
                                        }) { Text("Edit") }
                                        TextButton(onClick = {
                                            custom = custom.toMutableList().also { it.removeAt(indexed.index) }
                                            saveCustom(context, custom); message = "Script deleted"
                                        }) { Text("Delete") }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(examples.filter { (it.file + " " + it.description).contains(query, true) }) { example ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(example.file, style = MaterialTheme.typography.titleMedium)
                                Text(example.description)
                                Row {
                                    TextButton(onClick = { openUrl("$REPO/blob/main/${example.file}") }) { Text("Source ↗") }
                                    TextButton(onClick = { download = example; savePython.launch(example.file) }) { Text("Export") }
                                    TextButton(onClick = {
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) { runCatching { exampleBytes(context, example.file) } }
                                            result.onSuccess { cached = cached + example.file; message = "Available offline" }
                                                .onFailure { message = "Cache failed: ${it.message}" }
                                        }
                                    }, enabled = example.file !in cached) {
                                        Text(if (example.file in cached) "Offline" else "Cache")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
