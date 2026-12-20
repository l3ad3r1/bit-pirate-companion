package io.github.bitpirate.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    @Test fun validatesCredentials() {
        assertTrue(validWifiCredentials("Home WiFi", "password123"))
        assertFalse(validWifiCredentials("Home", "short"))
        assertFalse(validWifiCredentials("Home", "pass word"))
        assertFalse(validWifiCredentials("Home\nother", "password123"))
        assertFalse(validWifiCredentials("Home", "pass||word"))
    }
    @Test fun validatesHostnames() {
        assertTrue(validHostname("pirate-s3"))
        assertFalse(validHostname("-pirate"))
        assertFalse(validHostname(""))
    }
}
