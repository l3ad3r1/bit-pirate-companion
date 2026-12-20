package io.github.bitpirate.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiAddressTest {
    @Test fun buildsFirmwareEndpoint() {
        assertEquals("ws://192.168.1.50/ws", wifiSocketUrl(" 192.168.1.50 "))
        assertEquals("ws://pirate.local:8080/ws", wifiSocketUrl("http://pirate.local:8080/"))
        assertEquals("ws://pirate.local/ws", wifiSocketUrl("ws://pirate.local/ws"))
    }

    @Test fun rejectsInvalidAddresses() {
        listOf("", "https://example.com", "http://user@host", "host/path", "host?token=x", "host:99999")
            .forEach { assertNull(it, wifiSocketUrl(it)) }
    }
}
