package io.github.bitpirate.companion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

internal fun validWifiCredentials(ssid: String, password: String): Boolean =
    ssid.isNotBlank() && ssid == ssid.trim() && ssid.toByteArray().size in 1..32 &&
        password.toByteArray().size in 8..63 &&
        (ssid + password).none { it.code < 32 || it.code == 127 || it == '|' || it == ';' } &&
        password.none { it.isWhitespace() }

internal fun validHostname(value: String): Boolean =
    value.length in 1..31 && value.first() != '-' && value.last() != '-' &&
        value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }

@Composable
internal fun CompanionSettings(
    host: String, baud: Int, connected: Boolean, autoReconnect: Boolean,
    onAutoReconnect: (Boolean) -> Unit,
    onBack: () -> Unit,
    onSaveConnection: (String, Int) -> Unit,
    onPrepare: (List<String>) -> Unit,
    onCredentials: (String, String) -> Unit,
    onHotspot: (String, String) -> Unit,
    onSaveHotspot: (String, String) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("connection", Context.MODE_PRIVATE) }
    var notifications by remember { mutableStateOf(prefs.getBoolean("notifications", false)) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifications = granted
        prefs.edit().putBoolean("notifications", granted).apply()
    }
    var address by remember { mutableStateOf(host) }
    var rate by remember { mutableIntStateOf(baud) }
    var rateMenu by remember { mutableStateOf(false) }
    var ssid by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var wifiMode by remember { mutableStateOf(false) }
    var hostname by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var confirmHotspot by remember { mutableStateOf(false) }
    var confirmSaveHotspot by remember { mutableStateOf(false) }
    var apName by remember { mutableStateOf("ESP32-Bit-Pirate") }
    var apPassword by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)
        .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenHeader("Settings", "Connection and board preferences", onBack)
        Spacer(Modifier.height(8.dp))
        SectionHeader("App preferences", Icons.Default.Settings)
        OutlinedTextField(address, { address = it }, modifier = Modifier.fillMaxWidth(),
            enabled = !connected, singleLine = true, label = { Text("Default device IP or hostname") })
        Box {
            OutlinedButton(onClick = { rateMenu = true }, enabled = !connected) { Text("USB baud · $rate") }
            DropdownMenu(expanded = rateMenu, onDismissRequest = { rateMenu = false }) {
                listOf(9600, 57600, 115200, 230400, 460800).forEach { speed ->
                    DropdownMenuItem(text = { Text("$speed") }, onClick = { rate = speed; rateMenu = false })
                }
            }
        }
        Button(onClick = {
            if (wifiSocketUrl(address) == null) notice = "Enter a valid device address"
            else { onSaveConnection(address.trim(), rate); notice = "Connection defaults saved" }
        }, enabled = !connected) { Text("Save app defaults") }
        Row {
            Switch(checked = autoReconnect, onCheckedChange = onAutoReconnect)
            Text("Retry interrupted Wi-Fi connections", Modifier.padding(start = 10.dp, top = 12.dp))
        }
        Row {
            Switch(checked = notifications, onCheckedChange = { enabled ->
                if (enabled && Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    notifications = enabled
                    prefs.edit().putBoolean("notifications", enabled).apply()
                }
            })
            Text("Firmware completion notifications", Modifier.padding(start = 10.dp, top = 12.dp))
        }
        if (connected) Text("Disconnect to change app defaults.")

        HorizontalDivider()
        SectionHeader("Board Wi-Fi", Icons.Default.Lock)
        Text("To save a router network on the board, enter Wi-Fi mode first. Then return here and confirm the mode.")
        OutlinedButton(onClick = { onPrepare(listOf("mode wifi")) }, enabled = connected) {
            Text("Prepare Wi-Fi mode in terminal")
        }
        Row {
            Checkbox(checked = wifiMode, onCheckedChange = { wifiMode = it })
            Text("The board is in Wi-Fi mode", modifier = Modifier.padding(top = 12.dp))
        }
        OutlinedTextField(ssid, { ssid = it }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Router SSID") })
        OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Router password") },
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation())
        TextButton(onClick = { showPassword = !showPassword }) {
            Text(if (showPassword) "Hide password" else "Show password")
        }
        Text("Use a WPA password of 8–63 bytes without spaces. Wi-Fi CLI traffic is unencrypted. Changing the network may disconnect the session.")
        Button(onClick = { confirm = true },
            enabled = connected && wifiMode && validWifiCredentials(ssid, password)) {
            Text("Connect board and save network")
        }
        Text("The firmware saves credentials after a successful connection. Setup output is hidden to keep passwords out of the session log.")
        Text("Temporary hotspot", style = MaterialTheme.typography.titleLarge)
        Text("The Wi-Fi shell can start an access point with a different name and password. This may disconnect the current session. The startup hotspot defaults remain in firmware.")
        OutlinedTextField(apName, { apName = it }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Hotspot name") })
        OutlinedTextField(apPassword, { apPassword = it }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Hotspot password") },
            visualTransformation = PasswordVisualTransformation())
        Button(onClick = { confirmHotspot = true },
            enabled = connected && wifiMode && validWifiCredentials(apName, apPassword)) {
            Text("Start temporary hotspot")
        }
        Text("Startup hotspot", style = MaterialTheme.typography.titleLarge)
        Text("Custom firmware only. Save these credentials for the next startup in WiFi Hotspot mode. The current connection stays unchanged.")
        Button(onClick = { confirmSaveHotspot = true },
            enabled = connected && wifiMode && validWifiCredentials(apName, apPassword)) {
            Text("Save startup hotspot")
        }
        TextButton(onClick = { onPrepare(listOf("apconfig reset")) }, enabled = connected) {
            Text("Prepare reset to firmware defaults")
        }
        TextButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                .onFailure { notice = "Open Android Wi-Fi settings manually" }
        }) { Text("Android Wi-Fi settings ↗") }

        HorizontalDivider()
        Text("Device settings", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(hostname, { hostname = it.take(31) }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Device hostname") })
        OutlinedButton(onClick = { onPrepare(listOf("mode wifi", "hostname", hostname)) },
            enabled = connected && validHostname(hostname)) { Text("Prepare hostname change") }
        Text("Send each step in the terminal. The firmware applies hostname changes after restart.")
        Text("Hostname changes require firmware with the hostname command. Version 1.8 does not support it.")
        OutlinedButton(onClick = { onPrepare(listOf("system")) }, enabled = connected) {
            Text("Open system settings")
        }
        Text("The system shell provides device information and available settings.")
        if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.primary)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Save router credentials?") },
        text = { Text("Send credentials to the board for $ssid? The connection may drop. Resume terminal output only after setup has finished.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            onCredentials(ssid, password)
            password = ""
        }) { Text("Send") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
    if (confirmHotspot) AlertDialog(
        onDismissRequest = { confirmHotspot = false },
        title = { Text("Change active hotspot?") },
        text = { Text("The phone may disconnect. Reconnect to $apName with the new password. The startup defaults remain unchanged.") },
        confirmButton = { TextButton(onClick = {
            confirmHotspot = false
            onHotspot(apName, apPassword)
            apPassword = ""
        }) { Text("Send") } },
        dismissButton = { TextButton(onClick = { confirmHotspot = false }) { Text("Cancel") } }
    )
    if (confirmSaveHotspot) AlertDialog(
        onDismissRequest = { confirmSaveHotspot = false },
        title = { Text("Save startup hotspot?") },
        text = { Text("Save the name $apName and password on the board? Restart and select WiFi Hotspot to use them. Resume output after saving to check the result.") },
        confirmButton = { TextButton(onClick = {
            confirmSaveHotspot = false
            onSaveHotspot(apName, apPassword)
            apPassword = ""
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { confirmSaveHotspot = false }) { Text("Cancel") } }
    )
}
