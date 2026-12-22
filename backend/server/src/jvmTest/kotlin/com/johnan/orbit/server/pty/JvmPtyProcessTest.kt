package com.johnan.orbit.server.pty

import com.johnan.orbit.server.spawnPty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class JvmPtyProcessTest {
    @Test
    fun seventyIdleReadersDoNotStarveDispatchersIoOrWriteInput() =
        runBlocking {
            val sessionCount = 70
            val ptys = mutableListOf<PtyProcess>()
            val readerJobs = mutableListOf<Job>()
            try {
                repeat(sessionCount) {
                    val pty =
                        spawnPty(
                            PtySpawnSpec(
                                executable = "/bin/sh",
                                args = listOf("-c", "cat"),
                                cwd = "/tmp",
                                env = mapOf("PATH" to "/usr/local/bin:/usr/bin:/bin"),
                                cols = 80,
                                rows = 24,
                            ),
                        )
                    ptys += pty
                    readerJobs +=
                        launch(Dispatchers.Default) {
                            val buf = ByteArray(4096)
                            while (true) {
                                val n = pty.readOutput(buf, timeoutMs = 5_000)
                                if (n < 0) break
                            }
                        }
                }

                // Allow all 70 reader loops to enter readOutput.
                delay(200)

                val osThreads = readCurrentProcessThreadCount()

                // Measure Dispatchers.IO dispatch latency.
                val ioMark = TimeSource.Monotonic.markNow()
                withTimeout(5_000L) {
                    withContext(Dispatchers.IO) {
                        // Simple IO-dispatched task
                    }
                }
                val ioDispatchMs = ioMark.elapsedNow()

                // Measure writeInput latencies across 20 writes to compute p99.
                val writeLatenciesMs = mutableListOf<Double>()
                val targetPty = ptys.first()
                repeat(20) { idx ->
                    val payload = "ping-$idx\n".encodeToByteArray()
                    val mark = TimeSource.Monotonic.markNow()
                    val ok =
                        withTimeout(5_000L) {
                            targetPty.writeInput(payload)
                        }
                    val elapsedMs = mark.elapsedNow().inWholeMicroseconds / 1000.0
                    assertTrue(ok, "Expected writeInput to succeed on idle PTY")
                    writeLatenciesMs += elapsedMs
                }
                writeLatenciesMs.sort()
                val p99Index = ((writeLatenciesMs.size * 99 + 99) / 100 - 1).coerceIn(0, writeLatenciesMs.lastIndex)
                val writeP99Ms = writeLatenciesMs[p99Index]

                println(
                    "JVM_70_IDLE_METRICS: ioDispatchMs=${ioDispatchMs.inWholeMicroseconds / 1000.0}, " +
                        "writeInputP99Ms=$writeP99Ms, osThreads=$osThreads",
                )

                assertTrue(
                    ioDispatchMs < 100.milliseconds,
                    "Expected Dispatchers.IO task to finish in <100ms under 70 idle readers, took $ioDispatchMs",
                )
                assertTrue(
                    writeP99Ms < 100.0,
                    "Expected writeInput p99 latency <100ms under 70 idle readers, got ${writeP99Ms}ms",
                )
            } finally {
                readerJobs.forEach { it.cancelAndJoin() }
                ptys.forEach { pty ->
                    runCatching { pty.terminate(graceMs = 100L) }
                    runCatching { pty.close() }
                }
            }
        }

    private fun readCurrentProcessThreadCount(): Int {
        val status = runCatching { File("/proc/self/status").readText() }.getOrNull() ?: return Thread.activeCount()
        val line = status.lineSequence().firstOrNull { it.startsWith("Threads:") } ?: return Thread.activeCount()
        return line.substringAfter("Threads:").trim().toIntOrNull() ?: Thread.activeCount()
    }
}
