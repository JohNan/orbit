package com.johnan.orbit.tui.config

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

private val OWNER_ONLY_DIR_PERMS = PosixFilePermissions.fromString("rwx------")
private val OWNER_ONLY_FILE_PERMS = PosixFilePermissions.fromString("rw-------")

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

internal fun applyFallbackOwnerOnlyPermissions(
    file: File,
    isDirectory: Boolean,
) {
    file.setReadable(false, false)
    file.setReadable(true, true)
    file.setWritable(false, false)
    file.setWritable(true, true)
    if (isDirectory) {
        file.setExecutable(false, false)
        file.setExecutable(true, true)
    }
}

private fun ensureOwnerOnlyDirectory(dirPath: Path) {
    try {
        Files.createDirectories(dirPath, PosixFilePermissions.asFileAttribute(OWNER_ONLY_DIR_PERMS))
        Files.setPosixFilePermissions(dirPath, OWNER_ONLY_DIR_PERMS)
    } catch (_: UnsupportedOperationException) {
        Files.createDirectories(dirPath)
        applyFallbackOwnerOnlyPermissions(dirPath.toFile(), isDirectory = true)
    }
}

private fun ensureOwnerOnlyFile(filePath: Path) {
    if (!Files.exists(filePath)) {
        try {
            Files.createFile(filePath, PosixFilePermissions.asFileAttribute(OWNER_ONLY_FILE_PERMS))
        } catch (_: FileAlreadyExistsException) {
            // File was created concurrently; tighten permissions below.
        } catch (_: UnsupportedOperationException) {
            try {
                Files.createFile(filePath)
            } catch (_: FileAlreadyExistsException) {
            }
        }
    }
    try {
        Files.setPosixFilePermissions(filePath, OWNER_ONLY_FILE_PERMS)
    } catch (_: UnsupportedOperationException) {
        applyFallbackOwnerOnlyPermissions(filePath.toFile(), isDirectory = false)
    }
}

actual fun writeTextFile(
    path: String,
    content: String,
) {
    try {
        val filePath = Paths.get(path)
        filePath.parent?.let { ensureOwnerOnlyDirectory(it) }
        ensureOwnerOnlyFile(filePath)
        Files.write(
            filePath,
            content.toByteArray(Charsets.UTF_8),
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )
    } catch (_: Throwable) {
    }
}
