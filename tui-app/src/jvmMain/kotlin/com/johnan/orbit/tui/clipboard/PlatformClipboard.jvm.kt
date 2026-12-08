package com.johnan.orbit.tui.clipboard

import java.util.concurrent.TimeUnit

private fun selectClipboardCommands(): List<List<String>> {
    val osName = System.getProperty("os.name")?.lowercase() ?: ""
    return when {
        osName.contains("mac") -> listOf(listOf("pbcopy"))
        osName.contains("win") -> listOf(listOf("cmd", "/c", "clip"))
        else -> {
            val candidates = mutableListOf<List<String>>()
            if (System.getenv("WAYLAND_DISPLAY")?.isNotBlank() == true) {
                candidates.add(listOf("wl-copy"))
            }
            if (System.getenv("DISPLAY")?.isNotBlank() == true) {
                candidates.add(listOf("xclip", "-selection", "clipboard", "-in"))
                candidates.add(listOf("xsel", "--clipboard", "--input"))
            }
            if (System.getenv("WSL_DISTRO_NAME")?.isNotBlank() == true) {
                candidates.add(listOf("clip.exe"))
            }
            candidates
        }
    }
}

actual fun writeSystemClipboard(text: String): Boolean {
    val bytes = text.encodeToByteArray()
    for (cmd in selectClipboardCommands()) {
        try {
            val process =
                ProcessBuilder(cmd)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            process.outputStream.use { out ->
                if (bytes.isNotEmpty()) {
                    out.write(bytes)
                }
                out.flush()
            }
            val finished = process.waitFor(1, TimeUnit.SECONDS)
            if (finished && process.exitValue() == 0) {
                return true
            }
            if (!finished) {
                process.destroyForcibly()
            }
        } catch (_: Throwable) {
            // Try next clipboard candidate
        }
    }
    return false
}
