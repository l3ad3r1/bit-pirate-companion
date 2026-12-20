package io.github.bitpirate.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScriptLinesTest {
    @Test fun parsesCommandsAndComments() {
        assertEquals(listOf("help", "system"), parseCliLines("# example\r\n help \n\nsystem"))
    }

    @Test fun rejectsEmptyAndOversizedScripts() {
        assertNull(parseCliLines("# empty"))
        assertNull(parseCliLines("a".repeat(257)))
        assertNull(parseCliLines("help\u0000"))
        assertNull(parseCliLines(List(101) { "help" }.joinToString("\n")))
    }
}
