package com.johnan.orbit.tui.config

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.mkdir

@OptIn(ExperimentalForeignApi::class)
actual fun getPlatformEnv(name: String): String? = getenv(name)?.toKString()

@OptIn(ExperimentalForeignApi::class)
actual fun defaultConfigPath(): String {
    val home = getenv("HOME")?.toKString() ?: "."
    return "$home/.config/orbit/config.json"
}

@OptIn(ExperimentalForeignApi::class)
actual fun readTextFile(path: String): String? {
    val file = fopen(path, "rb") ?: return null
    return try {
        fseek(file, 0L, SEEK_END)
        val size = ftell(file).toInt()
        fseek(file, 0L, SEEK_SET)
        if (size <= 0) {
            ""
        } else {
            val bytes = ByteArray(size)
            bytes.usePinned { pinned ->
                fread(pinned.addressOf(0), 1UL, size.toULong(), file)
            }
            bytes.decodeToString()
        }
    } catch (_: Throwable) {
        null
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun mkdirsPosix(dirPath: String) {
    val clean = dirPath.trimEnd('/')
    if (clean.isEmpty()) return
    val sb = StringBuilder()
    val parts = clean.split('/')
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
        mkdir(sb.toString(), 493u) // 0755 octal
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun writeTextFile(
    path: String,
    content: String,
) {
    try {
        val lastSlash = path.lastIndexOf('/')
        if (lastSlash > 0) {
            val parent = path.substring(0, lastSlash)
            mkdirsPosix(parent)
        }

        val file = fopen(path, "wb") ?: return
        try {
            val bytes = content.encodeToByteArray()
            if (bytes.isNotEmpty()) {
                bytes.usePinned { pinned ->
                    fwrite(pinned.addressOf(0), 1UL, bytes.size.toULong(), file)
                }
            }
        } finally {
            fclose(file)
        }
    } catch (_: Throwable) {
    }
}
