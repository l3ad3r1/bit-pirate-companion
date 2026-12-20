package io.github.bitpirate.companion

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FirmwareInspectionTest {
    private fun artifact(name: String) = File("src/main/assets/workbench-s3-4mb/$name").readBytes()

    @Test fun bundledImagesAndLayoutPass() {
        val boot = artifact("bootloader.bin")
        val app = artifact("firmware.bin")
        val table = artifact("partitions.bin")
        assertTrue(inspectEspImage(boot).summary, inspectEspImage(boot).valid)
        assertTrue(inspectEspImage(app).summary, inspectEspImage(app).valid)
        assertTrue(inspectPartitions(table, app.size).summary, inspectPartitions(table, app.size).valid)
    }
    @Test fun rejectsCorruptionAndWrongChip() {
        val app = artifact("firmware.bin")
        app[40] = (app[40].toInt() xor 1).toByte()
        assertFalse(inspectEspImage(app).valid)
        val other = artifact("bootloader.bin")
        other[12] = 5
        assertFalse(inspectEspImage(other).valid)
    }
    @Test fun rejectsOversizedApplication() {
        assertFalse(inspectPartitions(artifact("partitions.bin"), 0x400000).valid)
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
