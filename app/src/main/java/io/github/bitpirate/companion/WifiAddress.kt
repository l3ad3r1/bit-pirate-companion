package io.github.bitpirate.companion

import java.net.URI

/** Accept a device host or its Web CLI address and use the firmware's /ws endpoint. */
internal fun wifiSocketUrl(input: String): String? {
    val value = input.trim()
    if (value.isEmpty()) return null
    return try {
        val uri = URI(if ("://" in value) value else "http://$value")
        if (uri.scheme.lowercase() !in setOf("http", "ws") ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null ||
            uri.rawPath !in listOf("", "/", "/ws") ||
            uri.port !in -1..65535 || uri.port == 0) return null
        val authority = if (uri.port == -1) uri.host else "${uri.host}:${uri.port}"
        "ws://$authority/ws"
    } catch (_: Exception) {
        null
    }
}

// Never send free-form text, partial commands, or credential setup through the legacy Web CLI.
internal fun safeWifiCommand(text: String) = text in setOf(
    "help\n", "companion info\n", "system\n", "\n", "\r"
)
