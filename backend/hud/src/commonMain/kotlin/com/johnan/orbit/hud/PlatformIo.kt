package com.johnan.orbit.hud

interface HudEnvironment {
    fun getEnv(name: String): String?

    fun currentEpochSeconds(): Long

    fun fileExists(path: String): Boolean

    fun appendLine(
        path: String,
        line: String,
    )
}

expect object PlatformIo : HudEnvironment {
    fun readAllStdin(): String

    fun writeStdout(text: String)
}
