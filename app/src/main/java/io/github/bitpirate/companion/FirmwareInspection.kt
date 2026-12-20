package io.github.bitpirate.companion

import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class ImageCheck(val summary: String, val valid: Boolean)

internal fun inspectEspImage(bytes: ByteArray): ImageCheck {
    if (bytes.size < 24 || bytes[0].toInt() and 255 != 0xe9) return ImageCheck("Not an ESP image", false)
    val chip = (bytes[12].toInt() and 255) or ((bytes[13].toInt() and 255) shl 8)
    val flashCode = (bytes[3].toInt() and 255) ushr 4
    val flashMb = if (flashCode in 0..7) 1 shl flashCode else 0
    val count = bytes[1].toInt() and 255
    if (count !in 1..16) return ImageCheck("Invalid segment count", false)
    var pos = 24
    var checksum = 0xef
    repeat(count) {
        if (pos + 8 > bytes.size) return ImageCheck("Truncated segment header", false)
        val len = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        pos += 8
        if (len < 0 || len > bytes.size - pos) return ImageCheck("Truncated segment", false)
        for (i in pos until pos + len) checksum = checksum xor (bytes[i].toInt() and 255)
        pos += len
    }
    val checksumPos = ((pos + 16) / 16) * 16 - 1
    if (checksumPos >= bytes.size || (bytes[checksumPos].toInt() and 255) != checksum)
        return ImageCheck("Image checksum failed", false)
    if (bytes[23].toInt() != 0) {
        val end = checksumPos + 1
        if (end + 32 > bytes.size || !MessageDigest.getInstance("SHA-256")
                .digest(bytes.copyOfRange(0, end)).contentEquals(bytes.copyOfRange(end, end + 32)))
            return ImageCheck("Image SHA-256 failed", false)
    }
    val name = if (chip == 9) "ESP32-S3" else "chip ID $chip"
    return ImageCheck("$name · ${flashMb} MB header · checksum verified · ${bytes.size} bytes",
        chip == 9 && flashMb == 4)
}

internal fun inspectPartitions(bytes: ByteArray, appBytes: Int): ImageCheck {
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val ranges = mutableListOf<Pair<Int, Int>>()
    var appFits = false
    var pos = 0
    while (pos + 32 <= bytes.size) {
        val magic = buf.getShort(pos).toInt() and 65535
        if (magic == 0xffff || magic == 0xebeb) break
        if (magic != 0x50aa) return ImageCheck("Invalid partition entry", false)
        val type = bytes[pos + 2].toInt() and 255
        val offset = buf.getInt(pos + 4)
        val size = buf.getInt(pos + 8)
        if (offset < 0x9000 || size <= 0 || offset.toLong() + size > 0x400000 ||
            ranges.any { offset < it.second && offset + size > it.first })
            return ImageCheck("Partition overlaps or exceeds 4 MB", false)
        ranges.add(offset to offset + size)
        if (type == 0 && offset == 0x10000 && size >= appBytes) appFits = true
        pos += 32
    }
    return if (appFits) ImageCheck("Application fits within 4 MB partition table", true)
    else ImageCheck("No suitable application partition at 0x10000", false)
}
