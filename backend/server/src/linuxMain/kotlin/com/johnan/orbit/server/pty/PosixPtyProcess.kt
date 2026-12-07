package com.johnan.orbit.server.pty

import com.johnan.orbit.server.cinterop.pty.orbit_pipe_create
import com.johnan.orbit.server.cinterop.pty.orbit_pipe_wake
import com.johnan.orbit.server.cinterop.pty.orbit_pty_close
import com.johnan.orbit.server.cinterop.pty.orbit_pty_poll_read
import com.johnan.orbit.server.cinterop.pty.orbit_pty_read_nonblocking
import com.johnan.orbit.server.cinterop.pty.orbit_pty_read_proc_cwd
import com.johnan.orbit.server.cinterop.pty.orbit_pty_resize
import com.johnan.orbit.server.cinterop.pty.orbit_pty_signal_group
import com.johnan.orbit.server.cinterop.pty.orbit_pty_spawn
import com.johnan.orbit.server.cinterop.pty.orbit_pty_wait_nonblocking
import com.johnan.orbit.server.cinterop.pty.orbit_pty_write_all
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.posix.SIGKILL
import platform.posix.SIGTERM
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * POSIX `forkpty()`-backed [PtyProcess] using native C interop for fork/exec safety
 * and non-blocking PTY master I/O.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
class PosixPtyProcess private constructor(
    override val pid: Int,
    initialMasterFd: Int,
    initialWakeupReadFd: Int = -1,
    initialWakeupWriteFd: Int = -1,
    private val writeTimeoutMs: Int = PtySpawnSpec.DEFAULT_WRITE_TIMEOUT_MS,
) : PtyProcess {
    private val writeMutex = Mutex()

    @Volatile
    private var masterFd: Int = initialMasterFd

    private val wakeupReadFd = AtomicInt(initialWakeupReadFd)
    private val wakeupWriteFd = AtomicInt(initialWakeupWriteFd)
    private val readerInFlight = AtomicBoolean(false)

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var cachedExitCode: Int? = null

    private fun closeWakeupWriteFdOnce() {
        val wfd = wakeupWriteFd.exchange(-1)
        if (wfd >= 0) {
            orbit_pipe_wake(wfd)
            orbit_pty_close(wfd)
        }
    }

    private fun closeWakeupReadFdOnce() {
        val rfd = wakeupReadFd.exchange(-1)
        if (rfd >= 0) {
            orbit_pty_close(rfd)
        }
    }

    override suspend fun readOutput(
        buffer: ByteArray,
        timeoutMs: Int,
    ): Int {
        if (closed || buffer.isEmpty()) return -1
        val fd = masterFd
        if (fd < 0) return -1
        readerInFlight.store(true)
        return try {
            withContext(Dispatchers.IO) {
                if (closed) {
                    -1
                } else {
                    val wfd = wakeupReadFd.load()
                    buffer.usePinned { pinned ->
                        orbit_pty_poll_read(fd, wfd, pinned.addressOf(0), buffer.size, timeoutMs)
                    }
                }
            }
        } finally {
            readerInFlight.store(false)
            if (closed) {
                closeWakeupReadFdOnce()
            }
        }
    }

    override suspend fun readAvailable(
        buffer: ByteArray,
        offset: Int,
        maxLength: Int,
    ): Int {
        if (closed) return -1
        if (offset < 0 || maxLength <= 0 || offset + maxLength > buffer.size) return 0
        val fd = masterFd
        if (fd < 0) return -1
        return withContext(Dispatchers.IO) {
            if (closed) {
                -1
            } else {
                buffer.usePinned { pinned ->
                    orbit_pty_read_nonblocking(fd, pinned.addressOf(offset), maxLength)
                }
            }
        }
    }

    override suspend fun writeInput(data: ByteArray): Boolean {
        if (closed) return false
        if (data.isEmpty()) return true
        return writeMutex.withLock {
            if (closed) return@withLock false
            val fd = masterFd
            if (fd < 0) return@withLock false
            withContext(Dispatchers.IO) {
                data.usePinned { pinned ->
                    orbit_pty_write_all(fd, pinned.addressOf(0), data.size, writeTimeoutMs) == 0
                }
            }
        }
    }

    override fun resize(
        cols: Int,
        rows: Int,
        xpixel: Int,
        ypixel: Int,
    ): Boolean {
        val fd = masterFd
        if (closed || fd < 0) return false
        return orbit_pty_resize(fd, cols, rows, xpixel, ypixel) == 0
    }

    override fun pollExitCode(): Int? {
        cachedExitCode?.let { return it }
        return memScoped {
            val out = alloc<IntVar>()
            val status = orbit_pty_wait_nonblocking(pid, out.ptr)
            if (status == 1) {
                cachedExitCode = out.value
                out.value
            } else {
                null
            }
        }
    }

    override fun readCurrentWorkingDirectory(): String? {
        if (closed || cachedExitCode != null) return null
        val buf = ByteArray(4096)
        val len =
            buf.usePinned { pinned ->
                orbit_pty_read_proc_cwd(pid, pinned.addressOf(0), buf.size)
            }
        return if (len > 0) buf.decodeToString(0, len) else null
    }

    override suspend fun terminate(graceMs: Long): Int? {
        pollExitCode()?.let { code ->
            close()
            return code
        }

        orbit_pty_signal_group(pid, SIGTERM)
        val gracefulCode = awaitExitCode(graceMs)
        if (gracefulCode != null) {
            close()
            return gracefulCode
        }

        orbit_pty_signal_group(pid, SIGKILL)
        val forcedCode = awaitExitCode(500L)
        close()
        return forcedCode
    }

    override fun close() {
        if (closed) return
        closed = true
        closeWakeupWriteFdOnce()
        val fd = masterFd
        masterFd = -1
        if (fd >= 0) {
            orbit_pty_close(fd)
        }
        if (!readerInFlight.load()) {
            closeWakeupReadFdOnce()
        }
        pollExitCode()
    }

    companion object {
        fun spawn(spec: PtySpawnSpec): PosixPtyProcess =
            memScoped {
                val argvItems = listOf(spec.executable) + spec.args
                val argv = allocArray<CPointerVar<ByteVar>>(argvItems.size + 1)
                for (i in argvItems.indices) {
                    argv[i] = argvItems[i].cstr.ptr
                }
                argv[argvItems.size] = null

                val envItems = spec.env.entries.map { (k, v) -> "$k=$v" }
                val envp = allocArray<CPointerVar<ByteVar>>(envItems.size + 1)
                for (i in envItems.indices) {
                    envp[i] = envItems[i].cstr.ptr
                }
                envp[envItems.size] = null

                val pipeFds = allocArray<IntVar>(2)
                val hasPipe = orbit_pipe_create(pipeFds) == 0
                val wakeupRfd = if (hasPipe) pipeFds[0] else -1
                val wakeupWfd = if (hasPipe) pipeFds[1] else -1

                val masterFdVar = alloc<IntVar>()
                masterFdVar.value = -1

                val childPid =
                    orbit_pty_spawn(
                        cwd = spec.cwd,
                        exe = spec.executable,
                        argv = argv,
                        envp = envp,
                        cols = spec.cols,
                        rows = spec.rows,
                        xpixel = spec.xpixel,
                        ypixel = spec.ypixel,
                        out_master_fd = masterFdVar.ptr,
                    )
                val fd = masterFdVar.value
                if (childPid <= 0 || fd < 0) {
                    if (fd >= 0) {
                        orbit_pty_close(fd)
                    }
                    if (wakeupRfd >= 0) {
                        orbit_pty_close(wakeupRfd)
                    }
                    if (wakeupWfd >= 0) {
                        orbit_pty_close(wakeupWfd)
                    }
                    throw IllegalStateException("Failed to forkpty for '${spec.executable}'")
                }
                PosixPtyProcess(
                    pid = childPid,
                    initialMasterFd = fd,
                    initialWakeupReadFd = wakeupRfd,
                    initialWakeupWriteFd = wakeupWfd,
                    writeTimeoutMs = spec.writeTimeoutMs,
                )
            }
    }
}
