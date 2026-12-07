package com.johnan.orbit.hud

import java.io.File

actual object PlatformIo : HudEnvironment {
    private const val MAX_STDIN_BYTES = 4 * 1024 * 1024

    actual fun readAllStdin(): String {
        val chunk = ByteArray(4096)
        var buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val read = System.`in`.read(chunk)
            if (read <= 0) break
            val nextTotal = total + read
            if (nextTotal > MAX_STDIN_BYTES) {
                return ""
            }
            if (nextTotal > buffer.size) {
                buffer = buffer.copyOf(maxOf(buffer.size * 2, nextTotal))
            }
            chunk.copyInto(buffer, destinationOffset = total, startIndex = 0, endIndex = read)
            total = nextTotal
        }
        return buffer.decodeToString(0, total)
    }

    actual fun writeStdout(text: String) {
        System.out.print(text)
        System.out.flush()
    }

    override fun getEnv(name: String): String? = System.getenv(name)

    override fun currentEpochSeconds(): Long = System.currentTimeMillis() / 1000L

    override fun fileExists(path: String): Boolean = File(path).exists()

    override fun appendLine(
        path: String,
        line: String,
    ) {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.appendText("$line\n", Charsets.UTF_8)
    }
}
