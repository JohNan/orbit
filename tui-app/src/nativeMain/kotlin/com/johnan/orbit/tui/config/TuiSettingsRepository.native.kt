package com.johnan.orbit.tui.config

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.O_CREAT
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.chmod
import platform.posix.close
import platform.posix.errno
import platform.posix.fchmod
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.open
import platform.posix.write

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
    val parts = clean.split('/').filter { it.isNotEmpty() }
    if (clean.startsWith('/')) {
        sb.append('/')
    }
    for ((index, part) in parts.withIndex()) {
        if (sb.length > 1 || (sb.isNotEmpty() && sb[0] != '/')) {
            sb.append('/')
        }
        sb.append(part)
        if (index == parts.lastIndex) {
            mkdir(sb.toString(), 448u) // 0700 octal
        } else {
            mkdir(sb.toString(), 493u) // 0755 octal
        }
    }
    chmod(clean, 448u) // 0700 octal - tighten existing leaf directory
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

        val fd = open(path, O_WRONLY or O_CREAT or O_TRUNC, 384) // 0600 octal
        if (fd < 0) return
        try {
            fchmod(fd, 384u) // 0600 octal - tighten pre-existing file before writing
            val bytes = content.encodeToByteArray()
            if (bytes.isNotEmpty()) {
                bytes.usePinned { pinned ->
                    var offset = 0
                    while (offset < bytes.size) {
                        val written = write(fd, pinned.addressOf(offset), (bytes.size - offset).convert())
                        if (written < 0L) {
                            if (errno == EINTR) continue
                            break
                        }
                        if (written == 0L) break
                        offset += written.toInt()
                    }
                }
            }
        } finally {
            close(fd)
        }
        chmod(path, 384u) // 0600 octal
    } catch (_: Throwable) {
    }
}
