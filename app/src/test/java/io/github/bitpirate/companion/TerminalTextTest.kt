package io.github.bitpirate.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalTextTest {
    @Test fun handlesChunkBoundaries() {
        val terminal = TerminalText()
        assertEquals("", terminal.accept("\u001b[3"))
        assertEquals("hello\n", terminal.accept("1mhello\r"))
        assertEquals("world", terminal.accept("\nworld\u001b[0m"))
    }

    @Test fun resetClearsState() {
        val terminal = TerminalText()
        terminal.accept("\u001b[")
        terminal.reset()
        assertEquals("ready", terminal.accept("ready"))
    }
}
