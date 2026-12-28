package com.johnan.orbit.server.pty

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile

/**
 * JVM fallback [PtyProcess] backed by [ProcessBuilder] for development and JVM integration testing.
 */
class JvmPtyProcess private constructor(
    private val process: Process,
) : PtyProcess {
    private val writeMutex = Mutex()

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var cachedExitCode: Int? = null

    override val pid: Int = process.pid().toInt()

    override suspend fun readOutput(
        buffer: ByteArray,
        timeoutMs: Int,
    ): Int {
        if (closed || buffer.isEmpty()) return -1
        val stream = process.inputStream
        val initialAvail = availableOrNegative(stream)
        if (initialAvail < 0) return -1
        if (initialAvail > 0) {
            return readFromStream(stream, buffer, minOf(initialAvail, buffer.size))
        }
        if (!process.isAlive) {
            return readFromStream(stream, buffer, buffer.size).let { if (it > 0) it else -1 }
        }
        if (timeoutMs <= 0) return 0

        val deadlineNs = System.nanoTime() + timeoutMs.toLong() * 1_000_000L
        while (!closed) {
            val remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0L) return 0
            delay(minOf(remainingMs, POLL_INTERVAL_MS))
            if (closed) return -1
            val postAvail = availableOrNegative(stream)
            if (postAvail < 0) return -1
            if (postAvail > 0) {
                return readFromStream(stream, buffer, minOf(postAvail, buffer.size))
            }
            if (!process.isAlive) {
                return readFromStream(stream, buffer, buffer.size).let { if (it > 0) it else -1 }
            }
        }
        return -1
    }

    private fun availableOrNegative(stream: InputStream): Int =
        try {
            stream.available()
        } catch (_: Throwable) {
            -1
        }

    private suspend fun readFromStream(
        stream: InputStream,
        buffer: ByteArray,
        maxBytes: Int,
    ): Int =
        withContext(Dispatchers.IO) {
            try {
                stream.read(buffer, 0, maxBytes)
            } catch (_: Throwable) {
                -1
            }
        }

    override suspend fun writeInput(data: ByteArray): Boolean {
        if (closed) return false
        if (data.isEmpty()) return true
        return writeMutex.withLock {
            if (closed) return@withLock false
            withContext(Dispatchers.IO) {
                try {
                    process.outputStream.write(data)
                    process.outputStream.flush()
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }

    override fun resize(
        cols: Int,
        rows: Int,
        xpixel: Int,
        ypixel: Int,
    ): Boolean = process.isAlive

    override fun pollExitCode(): Int? {
        cachedExitCode?.let { return it }
        if (process.isAlive) return null
        val code = process.exitValue()
        cachedExitCode = code
        return code
    }

    override fun readCurrentWorkingDirectory(): String? = null

    override suspend fun terminate(graceMs: Long): Int? {
        pollExitCode()?.let { code ->
            close()
            return code
        }
        process.destroy()
        withContext(Dispatchers.IO) {
            process.waitFor(graceMs, TimeUnit.MILLISECONDS)
        }
        if (process.isAlive) {
            process.destroyForcibly()
            withContext(Dispatchers.IO) {
                process.waitFor(500L, TimeUnit.MILLISECONDS)
            }
        }
        val exit = pollExitCode()
        close()
        return exit
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 25L

        fun spawn(spec: PtySpawnSpec): JvmPtyProcess {
            val builder =
                ProcessBuilder(listOf(spec.executable) + spec.args)
                    .directory(File(spec.cwd))
                    .redirectErrorStream(true)
            builder.environment().apply {
                clear()
                putAll(spec.env)
            }
            return JvmPtyProcess(builder.start())
        }
    }
}
