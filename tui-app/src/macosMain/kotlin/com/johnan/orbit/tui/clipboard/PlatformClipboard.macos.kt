package com.johnan.orbit.tui.clipboard

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.SIGPIPE
import platform.posix.SIG_IGN
import platform.posix.X_OK
import platform.posix.access
import platform.posix.fflush
import platform.posix.fwrite
import platform.posix.pclose
import platform.posix.popen
import platform.posix.signal

@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
actual fun writeSystemClipboard(text: String): Boolean =
    try {
        if (access("/usr/bin/pbcopy", X_OK) != 0) {
            false
        } else {
            signal(SIGPIPE, SIG_IGN)
            val pipe = popen("/usr/bin/pbcopy", "w")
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
