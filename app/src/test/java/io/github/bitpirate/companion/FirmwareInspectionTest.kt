package io.github.bitpirate.companion

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

class FirmwareInspectionTest {
    private val board = FlashBoard("02:11:22:33:44:55", 2)

    private fun image(app: Boolean, length: Int = 64, min: Int = 0, max: Int = 65535): ByteArray {
        val end = (32 + length + 16) / 16 * 16
        val bytes = ByteArray(end + 32)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 0xe9.toByte()).put(1, 1).put(3, 0x20).putShort(12, 9)
        buf.putShort(15, min.toShort()).putShort(17, max.toShort()).put(23, 1)
        buf.putInt(28, length).putInt(32, if (app) 0xabcd5432.toInt() else 0x50)
        var xor = 0xef
        for (i in 32 until 32 + length) xor = xor xor (bytes[i].toInt() and 255)
        bytes[end - 1] = xor.toByte()
        MessageDigest.getInstance("SHA-256").digest(bytes.copyOf(end)).copyInto(bytes, end)
        return bytes
    }

    private fun table(size: Int = 0x20000, subtype: Int = 0): ByteArray {
        val bytes = ByteArray(TABLE_BYTES) { -1 }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, 0x50aa).put(2, 0).put(3, subtype.toByte()).putInt(4, APP_OFFSET).putInt(8, size)
        buf.putShort(32, 0xebeb.toShort())
        MessageDigest.getInstance("MD5").digest(bytes.copyOf(32)).copyInto(bytes, 48)
        return bytes
    }

    private fun dump(tab: ByteArray = table(), app: ByteArray = image(true)): ByteArray {
        val data = ByteArray(S3_FLASH_BYTES) { -1 }
        image(false).copyInto(data)
        tab.copyInto(data, TABLE_OFFSET)
        app.copyInto(data, APP_OFFSET)
        return data
    }

    private fun verifyRestore(data: ByteArray, saved: BackupRecord = BackupRecord.from(board, data),
                              target: FlashBoard = board) =
        checkRestore(target, data) { key -> saved.value.takeIf { key == saved.key } }

    @Test fun verifiesBuildAndInstalledLayout() {
        val boot = image(false)
        val app = image(true)
        val partitions = table()
        val hashes = BuildHashes(sha256Hex(boot), sha256Hex(partitions), sha256Hex(app))
        hashes.verify(boot, partitions, app, 2, dump())
        assertThrows(IllegalArgumentException::class.java) { hashes.verify(app, partitions, boot, 2, dump()) }
        assertThrows(IllegalArgumentException::class.java) { hashes.verify(boot, partitions, app, 2, dump(table(0x30000))) }
        assertThrows(IllegalArgumentException::class.java) {
            hashes.verify(boot, partitions, app, 2, dump().also { it[40] = 1 })
        }
    }

    @Test fun verifiesImageRoleAndRevision() {
        val app = image(true, min = 2, max = 3)
        assertEquals(app.size, checkImage(app, ImageRole.APPLICATION, 2))
        assertThrows(IllegalArgumentException::class.java) { checkImage(app, ImageRole.APPLICATION, 1) }
        assertThrows(IllegalArgumentException::class.java) { checkImage(app, ImageRole.APPLICATION, 4) }
        assertThrows(IllegalArgumentException::class.java) { checkImage(app, ImageRole.BOOTLOADER, 2) }
        assertFalse(inspectEspImage(image(false)).valid)
    }

    @Test fun rejectsInvalidChecksumsChipFlashAndTrailers() {
        assertTrue(inspectEspImage(image(true)).valid)
        for (at in listOf(3, 12, 23, 40, image(true).lastIndex)) {
            val bytes = image(true)
            bytes[at] = (bytes[at].toInt() xor 0x20).toByte()
            assertFalse("corrupt byte $at", inspectEspImage(bytes).valid)
        }
        assertFalse(inspectEspImage(image(true) + 0.toByte()).valid)
        assertFalse(inspectEspImage(image(true).copyOf(50)).valid)
    }

    @Test fun requiresValidTableAndRealAppSize() {
        assertTrue(inspectPartitions(table(), 0x20000).valid)
        assertFalse(inspectPartitions(table(), 0x20001).valid)
        assertFalse(inspectPartitions(table(0x20123), 1).valid)
        assertFalse(inspectPartitions(table(subtype = 0x20), 1).valid)
        assertFalse(inspectPartitions(table().also { it[48] = (it[48].toInt() xor 1).toByte() }, 1).valid)
        assertFalse(inspectPartitions(table().copyOf(32), 1).valid)
        assertFalse(inspectPartitions(table().also { it[80] = 0 }, 1).valid)
    }

    @Test fun restoreBindsFileToVerifiedBoard() {
        val data = dump()
        val saved = BackupRecord.from(board, data)
        saved.verify(board, data)
        assertEquals(saved, verifyRestore(data))
        assertThrows(IllegalArgumentException::class.java) {
            verifyRestore(data, saved, FlashBoard("02:11:22:33:44:56", 2))
        }
        assertThrows(IllegalArgumentException::class.java) { checkRestore(board, data) { null } }
        assertThrows(IllegalArgumentException::class.java) { saved.verify(board, data.copyOf(data.size - 1)) }
        data[data.lastIndex] = 0
        assertThrows(IllegalArgumentException::class.java) { saved.verify(board, data) }
        assertThrows(IllegalArgumentException::class.java) { verifyRestore(data, saved) }
    }

    @Test fun rejectsBrokenRestoreEvenWithMatchingRecord() {
        assertThrows(IllegalArgumentException::class.java) { verifyRestore(dump(table(0x1000), image(true, 0x2000))) }
        assertThrows(IllegalArgumentException::class.java) { verifyRestore(dump(app = image(false))) }
        assertThrows(IllegalArgumentException::class.java) { verifyRestore(dump(app = image(true, min = 3))) }
        assertThrows(IllegalArgumentException::class.java) { verifyRestore(dump().also { it[TABLE_OFFSET+32] = 0 }) }
    }

    @Test fun confirmationExpiresWithBoardBackupOrSelection() {
        val saved = BackupRecord.from(board, dump())
        val review = FlashReview(board, saved, saved.digest, restore = true)
        assertTrue(review.isCurrent(review, board, saved))
        assertFalse(review.isCurrent(null, board, saved))
        assertFalse(review.isCurrent(review, board, null))
        assertFalse(review.isCurrent(review, board, saved.copy()))
        assertFalse(review.isCurrent(review, FlashBoard("02:11:22:33:44:56", 2), saved))
        assertFalse(review.isCurrent(FlashReview(board, saved, saved.digest, true), board, saved))
    }

    @Test fun recognizesOnlyMainPrompts() {
        assertTrue(isMainPrompt("output\nHIZ> "))
        assertTrue(isMainPrompt("output\nWIFI> "))
        assertFalse(isMainPrompt("Select action: "))
        assertFalse(isMainPrompt("HIZ> command"))
    }
    @Test fun parsesDeviceInfo() {
        val info = parseBoardInfo("prompt\nBPINFO chip=ESP32-S3 flash=4194304 heap=100 psram=2 uptime=30 mac=AA:BB:CC:DD:EE:FF version=1.9\n")
        assertEquals("ESP32-S3", info["chip"])
        assertEquals("AA:BB:CC:DD:EE:FF", info["mac"])
        assertTrue(parseBoardInfo("unrelated").isEmpty())
    }
}
