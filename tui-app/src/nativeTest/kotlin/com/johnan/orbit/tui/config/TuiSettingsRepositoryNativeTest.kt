package com.johnan.orbit.tui.config

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.chmod
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.getpid
import platform.posix.mkdir
import platform.posix.rmdir
import platform.posix.stat
import platform.posix.umask
import platform.posix.unlink
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class)
class TuiSettingsRepositoryNativeTest {
    private fun fileModeBits(path: String): Int =
        memScoped {
            val st = alloc<stat>()
            val result = stat(path, st.ptr)
            assertEquals(0, result, "stat failed for $path")
            st.st_mode.toInt() and 0x1FF
        }

    @Test
    fun testSaveUnderUmask022CreatesOwnerOnlyDirectoryAndFile() {
        val baseDir = "/tmp/orbit-tui-native-perm-${getpid()}"
        val configParent = "$baseDir/.config"
        val orbitDir = "$configParent/orbit"
        val configFile = "$orbitDir/config.json"

        val previousUmask = umask(18u) // 022 octal
        try {
            val repo = TuiSettingsRepository(configPath = configFile)
            val expected =
                TuiSettings(
                    serverUrl = "wss://orbit.example.com",
                    httpBasicUser = "alice",
                    httpBasicPass = "s3cr3t",
                    theme = "nord",
                )
            repo.save(expected)

            assertEquals(expected, repo.load())
            assertEquals(448, fileModeBits(orbitDir)) // 0700 octal
            assertEquals(384, fileModeBits(configFile)) // 0600 octal
        } finally {
            umask(previousUmask)
            unlink(configFile)
            rmdir(orbitDir)
            rmdir(configParent)
            rmdir(baseDir)
        }
    }

    @Test
    fun testSaveTightensPreExisting0755DirectoryAnd0644File() {
        val baseDir = "/tmp/orbit-tui-native-tighten-${getpid()}"
        val orbitDir = "$baseDir/orbit"
        val configFile = "$orbitDir/config.json"

        val previousUmask = umask(18u) // 022 octal
        try {
            mkdir(baseDir, 493u) // 0755
            mkdir(orbitDir, 493u) // 0755
            chmod(orbitDir, 493u)

            val fp = fopen(configFile, "wb")
            if (fp != null) {
                fputs("{}", fp)
                fclose(fp)
            }
            chmod(configFile, 420u) // 0644 octal

            assertEquals(493, fileModeBits(orbitDir))
            assertEquals(420, fileModeBits(configFile))

            val repo = TuiSettingsRepository(configPath = configFile)
            val updated = TuiSettings(httpBasicUser = "bob", httpBasicPass = "top-secret")
            repo.save(updated)

            assertEquals(updated, repo.load())
            assertEquals(448, fileModeBits(orbitDir)) // 0700 octal
            assertEquals(384, fileModeBits(configFile)) // 0600 octal
        } finally {
            umask(previousUmask)
            unlink(configFile)
            rmdir(orbitDir)
            rmdir(baseDir)
        }
    }
}
