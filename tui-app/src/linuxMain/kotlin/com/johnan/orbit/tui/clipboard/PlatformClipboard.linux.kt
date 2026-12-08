package com.johnan.orbit.tui.clipboard

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.X_OK
import platform.posix.access
import platform.posix.fflush
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.pclose
import platform.posix.popen
import platform.posix.signal

@OptIn(ExperimentalForeignApi::class)
private fun findExecutableInPath(name: String): String? {
    val pathEnv = getenv("PATH")?.toKString() ?: return null
    for (rawDir in pathEnv.split(':')) {
        val dir = rawDir.trimEnd('/')
        if (dir.isEmpty()) continue
        val candidate = "$dir/$name"
        if (access(candidate, X_OK) == 0) {
            return candidate
        }
    }
    return null
}

@OptIn(ExperimentalForeignApi::class)
private fun selectClipboardCommand(): String? {
    if (getenv("WAYLAND_DISPLAY")?.toKString()?.isNotBlank() == true && findExecutableInPath("wl-copy") != null) {
        return "wl-copy >/dev/null 2>&1"
    }
    if (getenv("DISPLAY")?.toKString()?.isNotBlank() == true) {
        if (findExecutableInPath("xclip") != null) {
            return "xclip -selection clipboard -in >/dev/null 2>&1"
        }
        if (findExecutableInPath("xsel") != null) {
            return "xsel --clipboard --input >/dev/null 2>&1"
        }
    }
    if (getenv("WSL_DISTRO_NAME")?.toKString()?.isNotBlank() == true && findExecutableInPath("clip.exe") != null) {
        return "clip.exe >/dev/null 2>&1"
    }
    return null
}

@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
actual fun writeSystemClipboard(text: String): Boolean =
    try {
        val cmd = selectClipboardCommand()
        if (cmd == null) {
            false
        } else {
            signal(SIGPIPE, SIG_IGN)
            val pipe = popen(cmd, "w")
            if (pipe == null) {
                false
            } else {
                var writeOk = true
                try {
                    val bytes = text.encodeToByteArray()
                    if (bytes.isNotEmpty()) {
                        bytes.usePinned { pinned ->
                            val written = fwrite(pinned.addressOf(0), 1.convert(), bytes.size.convert(), pipe)
                            writeOk = written.toLong() == bytes.size.toLong()
                        }
                    }
                    if (fflush(pipe) != 0) {
                        writeOk = false
                    }
                } finally {
                    val status = pclose(pipe)
                    if (status != 0) {
                        writeOk = false
                    }
                }
                writeOk
            }
        }
    } catch (_: Throwable) {
        false
    }
