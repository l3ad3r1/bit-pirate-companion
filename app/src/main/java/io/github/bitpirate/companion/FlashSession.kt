package io.github.bitpirate.companion

import android.app.Application
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import com.hoho.android.usbserial.driver.UsbSerialProber
import io.github.dzarda7.espflasher.Flasher
import io.github.dzarda7.espflasher.UsbSerialBridge
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.concurrent.Executors

internal enum class FlashFile(val label: String, val maxBytes: Int) {
    MANIFEST("Build manifest", 16384), BOOT("Bootloader", TABLE_OFFSET), TABLE("Partition table", 4096),
    APP("Application", S3_FLASH_BYTES - APP_OFFSET), BACKUP("Full backup", S3_FLASH_BYTES)
}

/** Each review is a single-use identity, even across repeat attempts with identical files. */
internal class FlashReview(
    val board: FlashBoard, val saved: BackupRecord, val imageHash: String, val restore: Boolean
) {
    fun isCurrent(active: FlashReview?, currentBoard: FlashBoard?, currentBackup: BackupRecord?): Boolean =
        active === this && currentBoard == board && saved.board == board && currentBackup === saved
}

/** The activity owns only the file pickers. A retained owner serializes USB tasks through rotation. */
internal class FlashSession(private val context: Application) : AndroidViewModel(context) {
    private val usb = context.getSystemService(UsbManager::class.java)
    private val prefs = context.getSharedPreferences("flash-backups", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val permissionAction = context.packageName + ".FLASH_USB"
    private var waitingFor: Int? = null
    private var deviceId: Int? = null
    private var closed = false
    @Volatile private var detached = false
    private var flasher: Flasher? = null
    private var backup: ByteArray? = null
    private var savedUri: Uri? = null
    private var saved by mutableStateOf<BackupRecord?>(null)
    private var restoration: ByteArray? = null
    private var manifest by mutableStateOf<BuildHashes?>(null)
    private val artifacts = mutableStateMapOf<FlashFile, ByteArray>()
    private var pendingFile: FlashFile? = null
    private var pendingSave by mutableStateOf(false)

    var board by mutableStateOf<FlashBoard?>(null)
        private set
    var devices by mutableStateOf<List<UsbDevice>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var review by mutableStateOf<FlashReview?>(null)
        private set
    var message by mutableStateOf(prefs.getString("interrupted", null)?.let {
        "Previous write on $it may be incomplete. Reconnect in ROM mode and verify or restore your backup."
    } ?: "Connect a USB serial board in ROM download mode.")
        private set
    var progress by mutableStateOf("")
        private set
    val verifiedBackup get() = saved != null
    val canReview get() = manifest != null && artifacts.size == 3 && verifiedBackup && !busy

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
            when (intent.action) {
                permissionAction -> if (device.deviceId == waitingFor) {
                    waitingFor = null
                    if (usb.hasPermission(device)) open(device) else message = "USB permission denied"
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device.deviceId == waitingFor) waitingFor = null
                    if (device.deviceId == deviceId) {
                        detached = true
                        review = null
                        if (!busy) disconnect()
                    }
                    refresh()
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    fun refresh() {
        devices = UsbSerialProber.getDefaultProber().findAllDrivers(usb).map { it.device }
    }

    fun request(device: UsbDevice) {
        if (busy || board != null) return
        waitingFor = null
        if (usb.hasPermission(device)) open(device)
        else {
            waitingFor = device.deviceId
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(permissionAction).setPackage(context.packageName)
            runCatching {
                usb.requestPermission(device, PendingIntent.getBroadcast(context, device.deviceId, intent, flags))
            }.onFailure { waitingFor = null; message = "Could not request USB permission" }
        }
    }

    private fun resetBackup() {
        backup = null
        saved = null
        savedUri = null
        pendingFile = null
        pendingSave = false
        review = null
        restoration = null
    }

    private fun clearConnection() {
        resetBackup()
        deviceId = null
        board = null
        manifest = null
        artifacts.clear()
    }

    /** Long USB transfers set [keepAlive] so they survive the app going to the background. */
    private fun runTask(start: String, keepAlive: Boolean = false, task: suspend () -> Unit) {
        if (busy || closed) return
        busy = true
        message = start
        if (keepAlive) FlashService.start(context)
        scope.launch {
            try { task() }
            catch (e: Exception) { message = e.message ?: "USB operation failed" }
            finally {
                if (detached || closed) {
                    clearConnection()
                    withContext(worker) { closePort() }
                    if (detached) message = "Board disconnected. Verify the board in ROM mode before retrying."
                    detached = false
                }
                if (keepAlive) FlashService.stop(context)
                progress = ""
                busy = false
                if (closed) shutdown()
            }
        }
    }

    private fun closePort() {
        runCatching { flasher?.close() }
        flasher = null
    }

    fun disconnect() = runTask("Disconnected") {
        clearConnection()
        withContext(worker) { closePort() }
        refresh()
    }

    private fun identify(f: Flasher): FlashBoard {
        require(f.chip() == "ESP32-S3" && f.detectFlashSize() == S3_FLASH_BYTES) {
            "Only ESP32-S3 with 4 MB flash is supported"
        }
        val flags = f.securityInfo().toMap()
        require(listOf("Flash encryption", "Secure boot", "Secure download mode").all { flags[it] == false }) {
            "Cannot confirm a supported device security configuration"
        }
        return FlashBoard(f.readMac(), f.chipRevision())
    }

    private fun open(device: UsbDevice) = runTask("Connecting…") {
        clearConnection()
        deviceId = device.deviceId
        board = withContext(worker) {
            closePort()
            val driver = UsbSerialProber.getDefaultProber().probeDevice(device) ?: error("Unsupported USB device")
            val bridge = UsbSerialBridge(usb, driver) { _, _ -> }
            val f = try { Flasher(bridge) } catch (e: Exception) { bridge.close(); throw e }
            try {
                f.connect()
                identify(f).also { flasher = f }
            } catch (e: Exception) { f.close(); throw e }
        }
        message = "Connected · ESP32-S3 · 4 MB"
    }

    private fun updateProgress(label: String, done: Int, total: Int) {
        if (total > 0) scope.launch { if (busy) progress = "$label ${done * 100L / total}%" }
    }

    fun readBackup() = runTask("Reading full flash backup", keepAlive = true) {
        resetBackup()
        val current = requireNotNull(board)
        backup = withContext(worker) {
            val f = requireNotNull(flasher)
            require(identify(f) == current) { "Board identity changed" }
            f.readFlash(0, S3_FLASH_BYTES) { done, total -> updateProgress("Backup", done, total) }
        }
        pendingSave = true
        message = "Save the backup to a private location."
    }

    val canSave get() = pendingSave && !busy && board != null

    fun saveBackup(uri: Uri?) {
        if (!pendingSave || busy) return
        pendingSave = false
        val current = board ?: return
        val data = backup ?: return
        if (uri == null) {
            resetBackup()
            message = "Backup cancelled. Read again before writing."
            return
        }
        runTask("Verifying saved backup…") {
            saved = withContext(Dispatchers.IO) {
                val record = BackupRecord.from(current, data)
                context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(data) } ?: error("Cannot save backup")
                record.verify(current, readLimited(context, uri, S3_FLASH_BYTES))
                check(prefs.edit().putString(record.key, record.value).commit()) { "Cannot record backup provenance" }
                record
            }
            savedUri = uri
            message = "Full backup verified by readback."
        }
    }

    private fun parseManifest(bytes: ByteArray): BuildHashes {
        val json = JSONObject(bytes.decodeToString())
        require(json.getString("board") == "ESP32-S3 Super Mini" && json.getInt("flashBytes") == S3_FLASH_BYTES) {
            "Expected an S3 Super Mini 4 MB manifest"
        }
        val files = json.getJSONObject("files")
        return BuildHashes(files.getString("bootloader.bin"), files.getString("partitions.bin"), files.getString("firmware.bin"))
    }

    fun reference() = runTask("Checking reference manifest…") {
        review = null
        artifacts.clear()
        manifest = null
        manifest = withContext(Dispatchers.IO) {
            context.assets.open("workbench-s3-4mb/manifest.json").use { parseManifest(it.readBytes()) }
        }
        message = "Reference selected. Choose the three matching files."
    }

    fun selected(file: FlashFile) = if (file == FlashFile.MANIFEST) manifest != null else file in artifacts

    fun picking(file: FlashFile) {
        review = null
        restoration = null
        pendingFile = file
        if (file == FlashFile.MANIFEST) {
            manifest = null
            artifacts.clear()
        } else artifacts.remove(file)
    }

    fun picked(uri: Uri?) {
        val file = pendingFile ?: return
        pendingFile = null
        val current = board ?: return
        if (uri == null) return
        runTask("Checking ${file.label}…") {
            val bytes = withContext(Dispatchers.IO) { readLimited(context, uri, file.maxBytes) }
            when (file) {
                FlashFile.MANIFEST -> manifest = parseManifest(bytes)
                FlashFile.BACKUP -> {
                    val verified = requireNotNull(saved)
                    val record = withContext(worker) {
                        checkRestore(current, bytes) { prefs.getString(it, null) }
                    }
                    restoration = bytes
                    review = FlashReview(current, verified, record.digest, restore = true)
                }
                else -> {
                    val hashes = requireNotNull(manifest)
                    val expected = when (file) {
                        FlashFile.BOOT -> hashes.boot
                        FlashFile.TABLE -> hashes.table
                        else -> hashes.app
                    }
                    require(withContext(worker) { sha256Hex(bytes) } == expected) { "File differs from the manifest" }
                    artifacts[file] = bytes
                }
            }
            message = "${file.label} selected"
        }
    }

    private fun validatedApplication(current: FlashBoard): ByteArray {
        val hashes = requireNotNull(manifest)
        val boot = artifacts.getValue(FlashFile.BOOT)
        val table = artifacts.getValue(FlashFile.TABLE)
        val app = artifacts.getValue(FlashFile.APP)
        hashes.verify(boot, table, app, current.revision, requireNotNull(backup))
        return app
    }

    fun reviewUpdate() = runTask("Checking installed layout and bootloader…") {
        val current = requireNotNull(board)
        val verified = requireNotNull(saved)
        val hash = withContext(worker) { sha256Hex(validatedApplication(current)) }
        review = FlashReview(current, verified, hash, restore = false)
        message = "Application matches the manifest and board layout."
    }

    fun cancelReview() {
        review = null
        restoration = null
    }

    fun write(approved: FlashReview) {
        if (busy || !approved.isCurrent(review, board, saved)) return
        val restore = restoration
        cancelReview()
        val uri = savedUri ?: return
        runTask("Writing and verifying. Keep USB connected.", keepAlive = true) {
            try {
                withContext(worker) {
                    val target = approved.board
                    val f = requireNotNull(flasher)
                    approved.saved.verify(target, readLimited(context, uri, S3_FLASH_BYTES))
                    val image = if (approved.restore) {
                        requireNotNull(restore).also { bytes ->
                            checkRestore(target, bytes) { prefs.getString(it, null) }
                        }
                    } else validatedApplication(target)
                    require(sha256Hex(image) == approved.imageHash) { "Selection changed" }
                    require(identify(f) == target) { "Board identity changed" }
                    val actual = f.readFlash(0, S3_FLASH_BYTES) { done, total -> updateProgress("Checking board", done, total) }
                    approved.saved.verify(target, actual)
                    check(!detached && f.readMac() == target.mac) { "USB connection changed" }
                    check(prefs.edit().putString("interrupted", target.mac).commit()) { "Could not record recovery state" }
                    val offset = if (approved.restore) 0 else APP_OFFSET
                    f.flash(image, offset) { done, total -> updateProgress("Writing", done, total) }
                    val read = f.readFlash(offset, image.size) { done, total -> updateProgress("Verifying", done, total) }
                    check(sha256Hex(read) == approved.imageHash) { "USB readback mismatch" }
                    f.reset()
                    prefs.edit().remove("interrupted").commit()
                }
                // A verified reset can legitimately disconnect and re-enumerate native USB.
                detached = false
                message = "Write verified by readback. Board reset."
            } catch (e: Exception) {
                message = "Operation stopped. ${e.message}. Keep the backup and reconnect in ROM mode."
            } finally {
                clearConnection()
                withContext(worker) { closePort() }
                refresh()
            }
            notifyOperation(context, message)
        }
    }

    override fun onCleared() {
        closed = true
        context.unregisterReceiver(receiver)
        if (!busy) shutdown()
    }

    private fun shutdown() {
        scope.cancel()
        worker.executor.execute { closePort() }
        worker.close()
    }
}
