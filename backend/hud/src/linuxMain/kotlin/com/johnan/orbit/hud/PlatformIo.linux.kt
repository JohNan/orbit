package com.johnan.orbit.hud

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.F_OK
import platform.posix.access
import platform.posix.fclose
import platform.posix.ferror
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fputc
import platform.posix.fputs
import platform.posix.fread
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.stdin
import platform.posix.stdout
import platform.posix.time

actual object PlatformIo : HudEnvironment {
    private const val MAX_STDIN_BYTES = 4 * 1024 * 1024

    @OptIn(ExperimentalForeignApi::class)
    actual fun readAllStdin(): String {
        val stream = stdin ?: return ""
        val chunk = ByteArray(4096)
        var buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val bytesRead =
                chunk.usePinned { pinned ->
                    fread(pinned.addressOf(0), 1uL, chunk.size.toULong(), stream).toInt()
                }
            if (bytesRead <= 0) break
            val nextTotal = total + bytesRead
            if (nextTotal > MAX_STDIN_BYTES) {
                return ""
            }
            if (nextTotal > buffer.size) {
                buffer = buffer.copyOf(maxOf(buffer.size * 2, nextTotal))
            }
            chunk.copyInto(buffer, destinationOffset = total, startIndex = 0, endIndex = bytesRead)
            total = nextTotal
        }
        return if (total == 0 && ferror(stream) != 0) "" else buffer.decodeToString(0, total)
    }

    @OptIn(ExperimentalForeignApi::class)
    actual fun writeStdout(text: String) {
        val stream = stdout ?: return
        val bytes = text.encodeToByteArray()
        if (bytes.isNotEmpty()) {
            bytes.usePinned { pinned ->
                fwrite(pinned.addressOf(0), 1uL, bytes.size.toULong(), stream)
            }
        }
        fflush(stream)
    }

    @OptIn(ExperimentalForeignApi::class)
    override fun getEnv(name: String): String? = getenv(name)?.toKString()

    @OptIn(ExperimentalForeignApi::class)
    override fun currentEpochSeconds(): Long = time(null)

    @OptIn(ExperimentalForeignApi::class)
    override fun fileExists(path: String): Boolean = access(path, F_OK) == 0

    @OptIn(ExperimentalForeignApi::class)
    override fun appendLine(
        path: String,
        line: String,
    ) {
        ensureParentDirs(path)
        val file = fopen(path, "a") ?: return
        try {
            fputs(line, file)
            fputc('\n'.code, file)
        } finally {
            fclose(file)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun ensureParentDirs(path: String) {
        val lastSlash = path.lastIndexOf('/')
        if (lastSlash <= 0) return
        val dirPath = path.substring(0, lastSlash).trimEnd('/')
        if (dirPath.isEmpty()) return

        val sb = StringBuilder()
        val parts = dirPath.split('/')
        for ((index, part) in parts.withIndex()) {
            if (index == 0 && part.isEmpty()) {
                sb.append('/')
                continue
            }
            if (part.isEmpty()) continue
            if (sb.length > 1 || (sb.isNotEmpty() && sb[0] != '/')) {
                sb.append('/')
            }
            sb.append(part)
            mkdir(sb.toString(), 448u)
        }
    }
}
