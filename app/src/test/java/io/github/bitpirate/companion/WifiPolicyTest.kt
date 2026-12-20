package io.github.bitpirate.companion

import org.junit.Assert.*
import org.junit.Test

class WifiPolicyTest {
    @Test fun onlyCompleteStatusCommandsAreAllowed() {
        assertTrue(safeWifiCommand("companion info\n"))
        assertTrue(safeWifiCommand("help\n"))
        for (text in listOf("connect Test example123\n", "apconfig", "help\nhelp\n", "ap Test example123\n", "x"))
            assertFalse(safeWifiCommand(text))
    }
}
