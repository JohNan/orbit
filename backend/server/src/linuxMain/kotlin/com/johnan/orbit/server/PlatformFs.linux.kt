package com.johnan.orbit.server

import com.johnan.orbit.server.cinterop.pty.orbit_get_environ
import com.johnan.orbit.server.pty.PosixPtyProcess
import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.CLOCK_REALTIME
import platform.posix.F_OK
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.access
import platform.posix.chmod
import platform.posix.clock_gettime
import platform.posix.closedir
import platform.posix.fclose
import platform.posix.ferror
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.stat
import platform.posix.timespec

@OptIn(ExperimentalForeignApi::class)
actual fun getEnv(name: String): String? = getenv(name)?.toKString()

@OptIn(ExperimentalForeignApi::class)
actual fun getAllEnv(): Map<String, String> {
    val envPtr = orbit_get_environ() ?: return emptyMap()
    val result = LinkedHashMap<String, String>()
    var index = 0
    while (true) {
        val entryPtr = envPtr[index] ?: break
        val entry = entryPtr.toKString()
        val eqIdx = entry.indexOf('=')
        if (eqIdx > 0) {
            result[entry.substring(0, eqIdx)] = entry.substring(eqIdx + 1)
        }
        index++
    }
    return result
}

@OptIn(ExperimentalForeignApi::class)
actual fun fileExists(path: String): Boolean = access(path, F_OK) == 0

@OptIn(ExperimentalForeignApi::class)
actual fun isDirectory(path: String): Boolean =
    memScoped {
        val st = alloc<stat>()
        stat(path, st.ptr) == 0 && (st.st_mode.toInt() and S_IFMT) == S_IFDIR
    }

@OptIn(ExperimentalForeignApi::class)
actual fun mkdirs(path: String): Boolean {
    val clean = path.trimEnd('/')
    if (clean.isEmpty()) return isDirectory("/")
    if (isDirectory(clean)) return true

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
    return isDirectory(clean)
}

@OptIn(ExperimentalForeignApi::class)
actual fun chmod0700(path: String): Boolean = chmod(path, 448u) == 0

private const val MAX_READ_TEXT_BYTES = 1024 * 1024

@OptIn(ExperimentalForeignApi::class)
actual fun readTextOrNull(path: String): String? {
    if (isDirectory(path)) return null
    val file = fopen(path, "rb") ?: return null
    return try {
        val chunk = ByteArray(4096)
        var buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val bytesRead =
                chunk.usePinned { pinned ->
                    fread(pinned.addressOf(0), 1uL, chunk.size.toULong(), file).toInt()
                }
            if (bytesRead <= 0) break
            val nextTotal = total + bytesRead
            if (nextTotal > MAX_READ_TEXT_BYTES) {
                return null
            }
            if (nextTotal > buffer.size) {
                val newCap = maxOf(buffer.size * 2, nextTotal).coerceAtMost(MAX_READ_TEXT_BYTES)
                buffer = buffer.copyOf(newCap)
            }
            chunk.copyInto(buffer, destinationOffset = total, startIndex = 0, endIndex = bytesRead)
            total = nextTotal
        }
        if (ferror(file) != 0) null else buffer.decodeToString(0, total)
    } catch (_: Throwable) {
        null
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun writeText(
    path: String,
    content: String,
): Boolean {
    val lastSlash = path.lastIndexOf('/')
    if (lastSlash > 0) {
        mkdirs(path.substring(0, lastSlash))
    }
    val file = fopen(path, "wb") ?: return false
    return try {
        val bytes = content.encodeToByteArray()
        if (bytes.isEmpty()) {
            true
        } else {
            val written =
                bytes.usePinned { pinned ->
                    fwrite(pinned.addressOf(0), 1uL, bytes.size.toULong(), file)
                }
            written == bytes.size.toULong()
        }
    } catch (_: Throwable) {
        false
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun listSubdirectories(path: String): List<String> {
    val dir = opendir(path) ?: return emptyList()
    val cleanBase = path.trimEnd('/').ifEmpty { "/" }
    val result = ArrayList<String>()
    try {
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == "..") continue
            val childPath = if (cleanBase == "/") "/$name" else "$cleanBase/$name"
            if (isDirectory(childPath)) {
                result.add(name)
            }
        }
    } finally {
        closedir(dir)
    }
    return result
}

@OptIn(ExperimentalForeignApi::class)
actual fun listFiles(path: String): List<String> {
    val dir = opendir(path) ?: return emptyList()
    val cleanBase = path.trimEnd('/').ifEmpty { "/" }
    val result = ArrayList<String>()
    try {
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == "..") continue
            val childPath = if (cleanBase == "/") "/$name" else "$cleanBase/$name"
            val isRegularFile =
                memScoped {
                    val st = alloc<stat>()
                    stat(childPath, st.ptr) == 0 && (st.st_mode.toInt() and S_IFMT) == S_IFREG
                }
            if (isRegularFile) {
                result.add(name)
            }
        }
    } finally {
        closedir(dir)
    }
    return result
}

@OptIn(ExperimentalForeignApi::class)
actual fun currentTimeMillis(): Long =
    memScoped {
        val ts = alloc<timespec>()
        clock_gettime(CLOCK_REALTIME, ts.ptr)
        ts.tv_sec * 1000L + ts.tv_nsec / 1_000_000L
    }

actual fun spawnPty(spec: PtySpawnSpec): PtyProcess = PosixPtyProcess.spawn(spec)
