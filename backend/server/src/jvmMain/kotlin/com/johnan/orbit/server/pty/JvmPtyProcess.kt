package com.johnan.orbit.server.pty

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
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
        return withContext(Dispatchers.IO) {
            try {
                val stream = process.inputStream
                val avail = stream.available()
                if (avail > 0) {
                    val count = stream.read(buffer, 0, minOf(avail, buffer.size))
                    return@withContext count
                }
                if (!process.isAlive) {
                    val count = stream.read(buffer, 0, buffer.size)
                    return@withContext if (count > 0) count else -1
                }
                Thread.sleep(minOf(timeoutMs.toLong().coerceAtLeast(1L), 50L))
                val postAvail = stream.available()
                if (postAvail > 0 || !process.isAlive) {
                    val count = stream.read(buffer, 0, buffer.size)
                    if (count > 0) count else -1
                } else {
                    0
                }
            } catch (_: Throwable) {
                -1
            }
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
