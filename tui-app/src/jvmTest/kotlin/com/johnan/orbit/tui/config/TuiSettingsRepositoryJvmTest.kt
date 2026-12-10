package com.johnan.orbit.tui.config

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TuiSettingsRepositoryJvmTest {
    @Test
    fun testSaveCreatesOwnerOnlyDirectoryAndFilePermissions() {
        val tempRoot = Files.createTempDirectory("orbit-tui-perm-test-")
        try {
            val orbitDir = tempRoot.resolve(".config").resolve("orbit")
            val configFile = orbitDir.resolve("config.json")
            val repo = TuiSettingsRepository(configPath = configFile.toString())

            val expected =
                TuiSettings(
                    serverUrl = "wss://orbit.example.com",
                    httpBasicUser = "alice",
                    httpBasicPass = "s3cr3t",
                    theme = "dracula",
                )
            repo.save(expected)

            assertTrue(Files.isDirectory(orbitDir))
            assertTrue(Files.isRegularFile(configFile))
            assertEquals(expected, repo.load())

            if (Files.getFileStore(configFile).supportsFileAttributeView("posix")) {
                assertEquals(
                    PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(orbitDir),
                )
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(configFile),
                )
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun testSaveTightensPreExistingPermissiveDirectoryAndFile() {
        val tempRoot = Files.createTempDirectory("orbit-tui-tighten-test-")
        try {
            val orbitDir = tempRoot.resolve("orbit")
            val configFile = orbitDir.resolve("config.json")
            Files.createDirectories(orbitDir)
            Files.write(configFile, "{}".toByteArray(Charsets.UTF_8))

            val supportsPosix = Files.getFileStore(configFile).supportsFileAttributeView("posix")
            if (supportsPosix) {
                Files.setPosixFilePermissions(orbitDir, PosixFilePermissions.fromString("rwxr-xr-x"))
                Files.setPosixFilePermissions(configFile, PosixFilePermissions.fromString("rw-r--r--"))
            }

            val repo = TuiSettingsRepository(configPath = configFile.toString())
            val updated = TuiSettings(httpBasicUser = "bob", httpBasicPass = "top-secret")
            repo.save(updated)

            assertEquals(updated, repo.load())
            if (supportsPosix) {
                assertEquals(
                    PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(orbitDir),
                )
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(configFile),
                )
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun testFallbackOwnerOnlyPermissionsRestrictsAccess() {
        val tempRoot = Files.createTempDirectory("orbit-tui-fallback-test-")
        try {
            val orbitDir = tempRoot.resolve("orbit")
            val configFile = orbitDir.resolve("config.json")
            Files.createDirectories(orbitDir)
            Files.write(configFile, "{}".toByteArray(Charsets.UTF_8))

            val supportsPosix = Files.getFileStore(configFile).supportsFileAttributeView("posix")
            if (supportsPosix) {
                Files.setPosixFilePermissions(orbitDir, PosixFilePermissions.fromString("rwxr-xr-x"))
                Files.setPosixFilePermissions(configFile, PosixFilePermissions.fromString("rw-r--r--"))
            }

            applyFallbackOwnerOnlyPermissions(orbitDir.toFile(), isDirectory = true)
            applyFallbackOwnerOnlyPermissions(configFile.toFile(), isDirectory = false)

            if (supportsPosix) {
                assertEquals(
                    PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(orbitDir),
                )
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(configFile),
                )
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }
}
