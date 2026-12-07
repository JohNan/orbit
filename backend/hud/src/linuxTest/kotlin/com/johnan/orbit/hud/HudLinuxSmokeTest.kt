package com.johnan.orbit.hud

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.fread
import platform.posix.getpid
import platform.posix.mkdir
import platform.posix.remove
import platform.posix.rmdir
import platform.posix.setenv
import platform.posix.unsetenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class HudLinuxSmokeTest {
    @Test
    fun runsStatuslineAndTitleWithPlatformIoAndDebugSentinel() {
        val tempDir = "/tmp/orbit-hud-linux-test-${getpid()}"
        val debugFlag = "$tempDir/debug.on"
        val payloadsFile = "$tempDir/payloads.jsonl"
        val prevCacheDir = PlatformIo.getEnv("AGY_CACHE_DIR")
        val prevClassic = PlatformIo.getEnv("AGY_CLASSIC_MODE")
        val prevDebug = PlatformIo.getEnv("AGY_STATUSLINE_DEBUG")
        val prevDebugFile = PlatformIo.getEnv("AGY_STATUSLINE_DEBUG_FILE")
        val prevDebugFlag = PlatformIo.getEnv("AGY_STATUSLINE_DEBUG_FLAG")

        mkdir(tempDir, 493u)
        val flagFile = fopen(debugFlag, "w")
        if (flagFile != null) {
            fputs("1\n", flagFile)
            fclose(flagFile)
        }

        setenv("AGY_CACHE_DIR", tempDir, 1)
        setenv("AGY_CLASSIC_MODE", "1", 1)
        unsetenv("AGY_STATUSLINE_DEBUG")
        unsetenv("AGY_STATUSLINE_DEBUG_FILE")
        unsetenv("AGY_STATUSLINE_DEBUG_FLAG")

        try {
            assertTrue(PlatformIo.fileExists(debugFlag))
            assertTrue(PlatformIo.currentEpochSeconds() > 0L)

            val samplePayload =
                """{"agent_state":"working","cwd":"/workspace/orbit-smoke","terminal_width":100,""" +
                    """"model":{"display_name":"Orchestrator (Neon)"},""" +
                    """"context_window":{"used_percentage":45.0}}"""

            val statusOut = StringBuilder()
            HudRunner.run(
                args = arrayOf("statusline"),
                stdinProvider = { samplePayload },
                stdoutConsumer = { statusOut.append(it) },
                env = PlatformIo,
            )
            assertTrue(statusOut.toString().contains("[RUN]"))
            assertTrue(statusOut.toString().contains("Orchestrator (Neon)"))

            val titleOut = StringBuilder()
            HudRunner.run(
                args = arrayOf("title"),
                stdinProvider = { samplePayload },
                stdoutConsumer = { titleOut.append(it) },
                env = PlatformIo,
            )
            assertEquals("⚙ working | orbit-smoke\n", titleOut.toString())

            assertTrue(PlatformIo.fileExists(payloadsFile))
            val captured = readFileText(payloadsFile)
            val lines = captured.trim().split('\n')
            assertEquals(1, lines.size)
            assertTrue(lines[0].contains("orbit-smoke"))
        } finally {
            restoreEnv("AGY_CACHE_DIR", prevCacheDir)
            restoreEnv("AGY_CLASSIC_MODE", prevClassic)
            restoreEnv("AGY_STATUSLINE_DEBUG", prevDebug)
            restoreEnv("AGY_STATUSLINE_DEBUG_FILE", prevDebugFile)
            restoreEnv("AGY_STATUSLINE_DEBUG_FLAG", prevDebugFlag)
            remove(payloadsFile)
            remove(debugFlag)
            rmdir(tempDir)
        }
    }

    private fun restoreEnv(
        name: String,
        previous: String?,
    ) {
        if (previous == null) {
            unsetenv(name)
        } else {
            setenv(name, previous, 1)
        }
    }

    private fun readFileText(path: String): String {
        val file = fopen(path, "rb") ?: return ""
        return try {
            val chunk = ByteArray(4096)
            val sb = StringBuilder()
            while (true) {
                val n =
                    chunk.usePinned { pinned ->
                        fread(pinned.addressOf(0), 1uL, chunk.size.toULong(), file).toInt()
                    }
                if (n <= 0) break
                sb.append(chunk.decodeToString(0, n))
            }
            sb.toString()
        } finally {
            fclose(file)
        }
    }
}
