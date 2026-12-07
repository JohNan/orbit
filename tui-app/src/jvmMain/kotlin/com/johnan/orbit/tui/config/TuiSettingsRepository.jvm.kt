package com.johnan.orbit.tui.config

import java.io.File

actual fun getPlatformEnv(name: String): String? = System.getenv(name)

actual fun defaultConfigPath(): String {
    val home = System.getProperty("user.home") ?: "."
    return "$home/.config/orbit/config.json"
}

actual fun readTextFile(path: String): String? =
    try {
        val file = File(path)
        if (file.exists()) file.readText(Charsets.UTF_8) else null
    } catch (_: Throwable) {
        null
    }

actual fun writeTextFile(
    path: String,
    content: String,
) {
    try {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
    } catch (_: Throwable) {
    }
}
