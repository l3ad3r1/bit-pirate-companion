package io.github.bitpirate.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8ChunksTest {
    @Test fun preservesSplitCharacters() {
        val bytes = "A°✓Z".toByteArray()
        val decoder = Utf8Chunks()
        val result = bytes.map { decoder.accept(byteArrayOf(it)) }.joinToString("")
        assertEquals("A°✓Z", result)
    }
    @Test fun resetDropsPartialCharacter() {
        val decoder = Utf8Chunks()
        decoder.accept(byteArrayOf(0xc3.toByte()))
        decoder.reset()
        assertEquals("OK", decoder.accept("OK".toByteArray()))
    }
}
