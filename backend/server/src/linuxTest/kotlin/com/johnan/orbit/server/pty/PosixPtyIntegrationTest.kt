package com.johnan.orbit.server.pty

import com.johnan.orbit.server.getAllEnv
import com.johnan.orbit.server.getEnv
import com.johnan.orbit.server.spawnPty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class PosixPtyIntegrationTest {
    @Test
    fun forkptyCapturesDevTtyOutputAndExitCode() =
        runBlocking {
            val pty =
                spawnPty(
                    PtySpawnSpec(
                        executable = "/bin/sh",
                        args = listOf("-c", "printf 'hello-pty\\n' > /dev/tty; exit 42"),
                        cwd = "/tmp",
                        env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                        cols = 80,
                        rows = 24,
                    ),
                )
            try {
                val output = readAllUntilEof(pty)
                assertTrue(output.contains("hello-pty"), "Expected /dev/tty output, got: $output")
                val exitCode = pty.awaitExitCode(2_000L)
                assertEquals(42, exitCode)
            } finally {
                pty.terminate()
                pty.close()
            }
        }

    @Test
    fun forkptyCapturesRawKittyApcFromDevTty() =
        runBlocking {
            val pty =
                spawnPty(
                    PtySpawnSpec(
                        executable = "/bin/sh",
                        args = listOf("-c", "printf '\\033_Gi=7,a=t,f=100;AQID\\033\\\\' > /dev/tty"),
                        cwd = "/tmp",
                        env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                        cols = 80,
                        rows = 24,
                    ),
                )
            try {
                val output = readAllUntilEof(pty)
                assertTrue(
                    output.contains("\u001B_Gi=7,a=t,f=100;AQID\u001B\\"),
                    "Expected Kitty APC sequence, got: ${output.replace("\u001B", "<ESC>")}",
                )
                assertEquals(0, pty.awaitExitCode(2_000L))
            } finally {
                pty.terminate()
                pty.close()
            }
        }

    @Test
    fun resizeDeliversSigwinchAndUpdatesSlaveWinsize() =
        runBlocking {
            val script =
                "trap 'stty size; exit 0' WINCH; printf 'READY\\n'; " +
                    "i=0; while [ \$i -lt 200 ]; do sleep 0.05; i=\$((i+1)); done"
            val pty =
                spawnPty(
                    PtySpawnSpec(
                        executable = "/bin/sh",
                        args = listOf("-c", script),
                        cwd = "/tmp",
                        env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                        cols = 80,
                        rows = 24,
                    ),
                )
            try {
                val buf = ByteArray(4096)
                val collected = StringBuilder()
                var readySeen = false
                repeat(100) {
                    val n = pty.readOutput(buf, timeoutMs = 50)
                    if (n > 0) {
                        collected.append(buf.decodeToString(0, n))
                        if (collected.contains("READY")) {
                            readySeen = true
                        }
                    }
                    if (readySeen) return@repeat
                }
                assertTrue(readySeen, "Child never emitted READY: $collected")

                assertTrue(pty.resize(cols = 132, rows = 43))
                val postResize = readAllUntilEof(pty)
                val combined = collected.toString() + postResize
                assertTrue(combined.contains("43 132"), "Expected stty size 43 132, got: $combined")
            } finally {
                pty.terminate()
                pty.close()
            }
        }

    @Test
    fun terminateCleanlyKillsProcessGroup() =
        runBlocking {
            val pty =
                spawnPty(
                    PtySpawnSpec(
                        executable = "/bin/sh",
                        args = listOf("-c", "sleep 60"),
                        cwd = "/tmp",
                        env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                        cols = 80,
                        rows = 24,
                    ),
                )
            try {
                delay(50)
                val exitCode = pty.terminate(graceMs = 500L)
                assertNotNull(exitCode)
                assertTrue(exitCode != 0)
            } finally {
                pty.close()
            }
        }

    @Test
    fun writeInputTimesOutWhenSlaveStopsReading() =
        runBlocking {
            val pty =
                spawnPty(
                    PtySpawnSpec(
                        executable = "/bin/sh",
                        args = listOf("-c", "stty -echo -icanon; printf 'READY\\n'; kill -STOP $$; sleep 30"),
                        cwd = "/tmp",
                        env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                        cols = 80,
                        rows = 24,
                        writeTimeoutMs = 200,
                    ),
                )
            try {
                val buf = ByteArray(4096)
                val collected = StringBuilder()
                var readySeen = false
                repeat(100) {
                    val n = pty.readOutput(buf, timeoutMs = 50)
                    if (n > 0) {
                        collected.append(buf.decodeToString(0, n))
                        if (collected.contains("READY")) {
                            readySeen = true
                        }
                    }
                    if (readySeen) return@repeat
                }
                assertTrue(readySeen, "Child never emitted READY: $collected")
                delay(100)

                val oversizedInput = ByteArray(256 * 1024) { 'A'.code.toByte() }
                val ok =
                    withTimeout(3_000L) {
                        pty.writeInput(oversizedInput)
                    }
                assertFalse(ok, "Expected writeInput to fail with timeout when PTY slave is stopped")
            } finally {
                pty.terminate(graceMs = 100L)
                pty.close()
            }
        }

    @Test
    fun getAllEnvReadsCurrentProcessEnvironment() {
        val allEnv = getAllEnv()
        assertTrue(allEnv.isNotEmpty(), "Expected non-empty process environment")
        assertEquals(getEnv("PATH"), allEnv["PATH"])
    }

    @Test
    fun closeWakesBlockedReadOutputImmediately() =
        runBlocking {
            val pty =
                spawnPty(
                    PtySpawnSpec(
                        executable = "/bin/sh",
                        args = listOf("-c", "sleep 60"),
                        cwd = "/tmp",
                        env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                        cols = 80,
                        rows = 24,
                    ),
                )
            try {
                val buf = ByteArray(4096)
                val closer =
                    launch(Dispatchers.Default) {
                        delay(100)
                        pty.close()
                    }
                val mark = TimeSource.Monotonic.markNow()
                val n =
                    withTimeout(2_000L) {
                        pty.readOutput(buf, timeoutMs = 5_000)
                    }
                val elapsed = mark.elapsedNow()
                closer.join()
                assertTrue(n <= 0, "Expected readOutput to unblock without data on close, got $n")
                assertTrue(elapsed < 1_000.milliseconds, "Expected immediate wakeup, took $elapsed")
                assertEquals(-1, pty.readOutput(buf, timeoutMs = 50))
            } finally {
                pty.terminate(graceMs = 100L)
                pty.close()
            }
        }

    @Test
    fun readAvailableDrainsBufferedOutput() =
        runBlocking {
            val pty =
                spawnPty(
                    PtySpawnSpec(
                        executable = "/bin/sh",
                        args = listOf("-c", "printf 'part1-part2\\n' > /dev/tty; sleep 5"),
                        cwd = "/tmp",
                        env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                        cols = 80,
                        rows = 24,
                    ),
                )
            try {
                val head = ByteArray(5)
                var headRead = 0
                for (attempt in 0 until 100) {
                    val n = pty.readOutput(head, timeoutMs = 50)
                    if (n > 0) {
                        headRead = n
                        break
                    }
                    if (n < 0) break
                }
                assertTrue(headRead > 0, "Expected initial readOutput bytes, got $headRead")

                val tail = ByteArray(64)
                val combined = StringBuilder(head.decodeToString(0, headRead))
                for (attempt in 0 until 20) {
                    val n = pty.readAvailable(tail, offset = 4, maxLength = tail.size - 4)
                    if (n > 0) {
                        combined.append(tail.decodeToString(4, 4 + n))
                    }
                    if (combined.contains("part1-part2")) break
                    delay(10)
                }
                assertTrue(combined.contains("part1-part2"), "Expected drained output, got: $combined")
                assertEquals(0, pty.readAvailable(tail))
            } finally {
                pty.terminate(graceMs = 100L)
                pty.close()
            }
        }

    private suspend fun readAllUntilEof(pty: PtyProcess): String {
        val buf = ByteArray(4096)
        val sb = StringBuilder()
        repeat(200) {
            val n = pty.readOutput(buf, timeoutMs = 50)
            if (n < 0) return sb.toString()
            if (n > 0) {
                sb.append(buf.decodeToString(0, n))
            }
        }
        return sb.toString()
    }
}
