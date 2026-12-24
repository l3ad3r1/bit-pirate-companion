package io.github.bitpirate.companion

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class FlashActivity : ComponentActivity() {
    private val session by viewModels<FlashSession>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { WorkbenchTheme { Screen(session) } }
    }

    @Composable private fun Screen(state: FlashSession) {
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), state::picked)
        val save = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"), state::saveBackup)
        fun choose(file: FlashFile) {
            state.picking(file)
            pick.launch(arrayOf("*/*"))
        }
        val enabled = !state.busy
        BackHandler(enabled = !enabled) { }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ScreenHeader("USB firmware manager", "Backup, update and recover") { if (enabled) finish() }
                Text(state.message)
                if (state.progress.isNotEmpty()) Text(state.progress)
                if (!enabled) LinearProgressIndicator(Modifier.fillMaxWidth())
                val board = state.board
                if (board == null) {
                    OutlinedButton(onClick = state::refresh, enabled = enabled) { Text("Refresh USB devices") }
                    state.devices.forEach { device ->
                        Button(onClick = { state.request(device) }, enabled = enabled) {
                            Text("${device.productName ?: "USB board"} · ${device.deviceName}")
                        }
                    }
                    return@Column
                }
                Text("Board · ${board.mac} · rev ${board.revision / 100}.${board.revision % 100}")
                TextButton(onClick = state::disconnect, enabled = enabled) { Text("Disconnect") }
                HorizontalDivider()
                Text("1. Back up this board", style = MaterialTheme.typography.titleMedium)
                Text("Backups can contain passwords. Save privately and keep previous recovery files.")
                Button(onClick = state::readBackup, enabled = enabled) { Text("Read full flash backup") }
                if (state.canSave) Button(onClick = {
                    save.launch("esp32-${board.mac.replace(":", "")}-${System.currentTimeMillis()}.bin")
                }) { Text("Save and verify backup") }
                if (!state.verifiedBackup) return@Column
                HorizontalDivider()
                Text("2. Verify an application update", style = MaterialTheme.typography.titleMedium)
                Text("Use a trusted manifest and matching files. The installed bootloader and partition table must match and will be preserved.")
                Text("For firmware you built yourself, choose the workbench-manifest.json from the same build. The reference hashes match only the original Workbench 1.9 files.")
                OutlinedButton(onClick = state::reference, enabled = enabled) { Text("Use Workbench 1.9 reference hashes") }
                OutlinedButton(onClick = { choose(FlashFile.MANIFEST) }, enabled = enabled) {
                    Text("Choose local build manifest")
                }
                if (state.selected(FlashFile.MANIFEST)) {
                    listOf(FlashFile.BOOT, FlashFile.TABLE, FlashFile.APP).forEach { file ->
                        OutlinedButton(onClick = { choose(file) }, enabled = enabled) {
                            Text("${file.label} · ${if (state.selected(file)) "Hash matched" else "Choose file"}")
                        }
                    }
                    Button(onClick = state::reviewUpdate, enabled = state.canReview) { Text("Review app update") }
                }
                HorizontalDivider()
                Text("Recovery", style = MaterialTheme.typography.titleMedium)
                Text("Use a full backup previously verified for this board on this installation. A restore replaces firmware, settings and files.")
                OutlinedButton(onClick = { choose(FlashFile.BACKUP) }, enabled = enabled) { Text("Check recovery backup") }
            }
            state.review?.let { review ->
                AlertDialog(onDismissRequest = state::cancelReview,
                    title = { Text(if (review.restore) "Restore all flash?" else "Update the app partition?") },
                    text = {
                        Text("Board ${review.board.mac}\nVerified backup ${review.saved.digest.take(16)}…\n" +
                            "Selected file ${review.imageHash.take(16)}…\n\n" +
                            if (review.restore) "All flash contents will be replaced. Keep USB connected."
                            else "Only the app at 0x10000 will be replaced. Boot selection stays unchanged. Keep USB connected.")
                    },
                    confirmButton = { TextButton(onClick = { state.write(review) }, enabled = enabled) {
                        Text(if (review.restore) "Restore" else "Update")
                    } },
                    dismissButton = { TextButton(onClick = state::cancelReview) { Text("Cancel") } })
            }
        }
    }
}
