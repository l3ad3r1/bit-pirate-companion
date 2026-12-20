package io.github.bitpirate.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal const val S3_FLASH_BYTES = 0x400000
internal const val TABLE_OFFSET = 0x8000
internal const val TABLE_BYTES = 0xc00
internal const val APP_OFFSET = 0x10000
internal enum class ImageRole { BOOTLOADER, APPLICATION }
internal data class ImageCheck(val summary: String, val valid: Boolean)
internal fun sha256Hex(data: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

/** Returns the exact image extent. Only a raw board snapshot may contain bytes after an image. */
internal fun checkImage(
    bytes: ByteArray,
    role: ImageRole,
    revision: Int?,
    snapshot: Boolean = false
): Int {
    require(bytes.size in 48..S3_FLASH_BYTES && bytes[0] == 0xe9.toByte()) { "Invalid image header" }
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    require(buf.getShort(12).toInt() == 9 && (bytes[3].toInt() and 0xf0) == 0x20) {
        "Expected an ESP32-S3 image for 4 MB flash"
    }
    val min = maxOf(buf.getShort(15).toInt() and 65535, (bytes[14].toInt() and 255) * 100)
    val max = buf.getShort(17).toInt() and 65535
    if (revision != null) {
        require(revision >= min && (max == 0 || max == 65535 || revision <= max)) {
            "Board revision is incompatible with this image"
        }
    }
    val count = bytes[1].toInt() and 255
    require(count in 1..16 && bytes[23].toInt() in 0..1) { "Unsupported image format" }
    var pos = 24
    var checksum = 0xef
    repeat(count) { segment ->
        require(pos + 8 <= bytes.size) { "Truncated segment header" }
        val length = buf.getInt(pos + 4)
        pos += 8
        require(length in 0..bytes.size - pos) { "Truncated segment" }
        if (segment == 0) {
            require(length >= 4) { "Missing image descriptor" }
            when (role) {
                ImageRole.APPLICATION -> require(buf.getInt(pos) == 0xabcd5432.toInt()) {
                    "Expected an application descriptor"
                }
                ImageRole.BOOTLOADER -> require(bytes[pos] == 0x50.toByte()) {
                    "Expected an ESP-IDF bootloader descriptor"
                }
            }
        }
        repeat(length) { checksum = checksum xor (bytes[pos++].toInt() and 255) }
    }
    val end = ((pos + 16) / 16) * 16
    require(end <= bytes.size && (bytes[end - 1].toInt() and 255) == checksum) { "Image checksum failed" }
    val extent = end + 32 * bytes[23].toInt()
    require(extent <= bytes.size && (snapshot || extent == bytes.size)) { "Image truncated or unexpected trailer" }
    if (extent != end) {
        val digest = MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, end) }.digest()
        require(digest.contentEquals(bytes.copyOfRange(end, extent))) { "Image SHA-256 failed" }
    }
    if (role == ImageRole.BOOTLOADER) require(extent <= TABLE_OFFSET) { "Bootloader too large" }
    return extent
}

internal fun inspectEspImage(bytes: ByteArray): ImageCheck = try {
    val size = checkImage(bytes, ImageRole.APPLICATION, null)
    ImageCheck("ESP32-S3 Â· 4 MB Â· application checksum verified Â· $size bytes", true)
} catch (e: IllegalArgumentException) { ImageCheck(e.message ?: "Invalid application", false) }

internal fun checkTable(bytes: ByteArray, appBytes: Int) {
    require(bytes.size in 64..0x1000 && bytes.size % 32 == 0) { "Invalid partition table size" }
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var appFits = false
    var lastEnd = 0x9000
    var pos = 0
    while (pos + 32 <= minOf(TABLE_BYTES, bytes.size)) {
        val magic = buf.getShort(pos).toInt() and 65535
        if (magic == 0xebeb) {
            val expected = MessageDigest.getInstance("MD5").digest(bytes.copyOfRange(0, pos))
            require(expected.contentEquals(bytes.copyOfRange(pos + 16, pos + 32))) { "Partition checksum failed" }
            require((pos + 2 until pos + 16).all { bytes[it] == (-1).toByte() } &&
                (pos + 32 until bytes.size).all { bytes[it] == (-1).toByte() }) { "Unexpected partition data" }
            require(appFits) { "No suitable application partition at 0x10000" }
            return
        }
        require(magic == 0x50aa) { "Invalid partition entry or missing checksum" }
        val offset = buf.getInt(pos + 4)
        val size = buf.getInt(pos + 8)
        require(offset >= lastEnd && offset % 4096 == 0 && size > 0 && size % 4096 == 0 &&
            offset.toLong() + size <= S3_FLASH_BYTES) { "Invalid partition order, alignment or size" }
        lastEnd = offset + size
        if (bytes[pos + 2].toInt() == 0) {
            val subtype = bytes[pos + 3].toInt() and 255
            require(offset % 0x10000 == 0 && (subtype == 0 || subtype in 0x10..0x1f)) {
                "Unsupported app partition"
            }
            if (offset == APP_OFFSET && appBytes in 1..size) appFits = true
        }
        pos += 32
    }
    throw IllegalArgumentException("Missing partition checksum")
}
internal fun inspectPartitions(bytes: ByteArray, appBytes: Int): ImageCheck = try {
    checkTable(bytes, appBytes)
    ImageCheck("Application fits the verified 4 MB partition table", true)
} catch (e: IllegalArgumentException) { ImageCheck(e.message ?: "Invalid partition table", false) }

internal data class FlashBoard(val mac: String, val revision: Int) {
    init {
        require(mac.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")) &&
            mac != "00:00:00:00:00:00" && mac != "FF:FF:FF:FF:FF:FF" && revision in 0..65534) {
            "Invalid board identity"
        }
    }
}

internal data class BackupRecord(val board: FlashBoard, val digest: String, val layout: String) {
    val key get() = "backup.${board.mac}.$digest"
    val value get() = "${board.revision}:$S3_FLASH_BYTES:$layout"

    fun verify(boardNow: FlashBoard, bytes: ByteArray) {
        require(boardNow == board && bytes.size == S3_FLASH_BYTES && digest == sha256Hex(bytes)) {
            "Saved backup is incomplete, changed or for another board"
        }
    }

    companion object {
        fun from(board: FlashBoard, bytes: ByteArray): BackupRecord {
            require(bytes.size == S3_FLASH_BYTES) { "Expected a full 4 MB backup" }
            return BackupRecord(board, sha256Hex(bytes),
                sha256Hex(bytes.copyOfRange(TABLE_OFFSET, TABLE_OFFSET + TABLE_BYTES)))
        }
    }
}

internal fun checkRestore(board: FlashBoard, data: ByteArray, lookup: (String) -> String?): BackupRecord {
    val record = BackupRecord.from(board, data)
    require(lookup(record.key) == record.value) {
        "Backup origin unverified. Choose a backup saved for this board by this installation."
    }
    checkImage(data.copyOfRange(0, TABLE_OFFSET), ImageRole.BOOTLOADER, board.revision, snapshot = true)
    val extent = checkImage(data.copyOfRange(APP_OFFSET, data.size), ImageRole.APPLICATION, board.revision, snapshot = true)
    checkTable(data.copyOfRange(TABLE_OFFSET, TABLE_OFFSET + TABLE_BYTES), extent)
    return record
}

internal data class BuildHashes(val boot: String, val table: String, val app: String) {
    init {
        require(listOf(boot, table, app).all { it.matches(Regex("[0-9a-f]{64}")) }) { "Invalid manifest hashes" }
    }

    fun verify(bootBytes: ByteArray, tableBytes: ByteArray, appBytes: ByteArray, revision: Int, snapshot: ByteArray) {
        require(boot == sha256Hex(bootBytes) && table == sha256Hex(tableBytes) && app == sha256Hex(appBytes)) {
            "Files do not match the selected manifest"
        }
        checkImage(bootBytes, ImageRole.BOOTLOADER, revision)
        checkImage(appBytes, ImageRole.APPLICATION, revision)
        checkTable(tableBytes, appBytes.size)
        val expected = ByteArray(TABLE_BYTES) { -1 }
        tableBytes.copyInto(expected, endIndex = minOf(tableBytes.size, TABLE_BYTES))
        require(snapshot.size == S3_FLASH_BYTES &&
            expected.contentEquals(snapshot.copyOfRange(TABLE_OFFSET, TABLE_OFFSET + TABLE_BYTES))) {
            "Installed partition table differs"
        }
        require(bootBytes.contentEquals(snapshot.copyOfRange(0, bootBytes.size))) {
            "Installed bootloader differs. App update blocked."
        }
    }
}
