package io.github.bitpirate.companion

/** Converts serial chunks to a readable log. Cursor movement is intentionally omitted. */
internal class TerminalText {
    private var state = 0
    private var previousCr = false

    fun reset() {
        state = 0
        previousCr = false
    }

    fun accept(chunk: String): String = buildString {
        for (c in chunk) {
            when (state) {
                1 -> { state = if (c == '[') 2 else 0 }
                2 -> { if (c in '@'..'~') state = 0 }
                else -> when (c) {
                    '\u001b' -> state = 1
                    '\r' -> { append('\n'); previousCr = true }
                    '\n' -> { if (!previousCr) append('\n'); previousCr = false }
                    '\t' -> { append(c); previousCr = false }
                    else -> {
                        previousCr = false
                        if (c >= ' ' && c != '\u007f') append(c)
                    }
                }
            }
        }
    }
}
