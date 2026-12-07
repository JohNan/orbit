package com.johnan.orbit.server

import com.johnan.orbit.server.pty.JvmPtyProcess
import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

actual fun getEnv(name: String): String? = System.getenv(name)

actual fun getAllEnv(): Map<String, String> = System.getenv()

actual fun fileExists(path: String): Boolean = File(path).exists()

actual fun isDirectory(path: String): Boolean = File(path).isDirectory

actual fun mkdirs(path: String): Boolean {
    val file = File(path)
    return file.isDirectory || file.mkdirs()
}

actual fun chmod0700(path: String): Boolean =
    try {
        Files.setPosixFilePermissions(
            File(path).toPath(),
            PosixFilePermissions.fromString("rwx------"),
        )
        true
    } catch (_: UnsupportedOperationException) {
        val file = File(path)
        file.setReadable(true, true) && file.setWritable(true, true) && file.setExecutable(true, true)
    } catch (_: Throwable) {
        false
    }

actual fun readTextOrNull(path: String): String? =
    try {
        val file = File(path)
        if (file.isFile) file.readText(Charsets.UTF_8) else null
    } catch (_: Throwable) {
        null
    }

actual fun writeText(
    path: String,
    content: String,
): Boolean =
    try {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        true
    } catch (_: Throwable) {
        false
    }

actual fun listSubdirectories(path: String): List<String> =
    File(path)
        .listFiles()
        ?.filter { it.isDirectory }
        ?.map { it.name }
        ?: emptyList()

actual fun listFiles(path: String): List<String> =
    File(path)
        .listFiles()
        ?.filter { it.isFile }
        ?.map { it.name }
        ?: emptyList()

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun spawnPty(spec: PtySpawnSpec): PtyProcess = JvmPtyProcess.spawn(spec)
