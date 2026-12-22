package com.johnan.orbit.server.pty

import com.johnan.orbit.server.cinterop.pty.orbit_epoll_arm_fd
import com.johnan.orbit.server.cinterop.pty.orbit_epoll_create
import com.johnan.orbit.server.cinterop.pty.orbit_epoll_register_eventfd
import com.johnan.orbit.server.cinterop.pty.orbit_epoll_remove_fd
import com.johnan.orbit.server.cinterop.pty.orbit_epoll_wait_fds
import com.johnan.orbit.server.cinterop.pty.orbit_eventfd_create
import com.johnan.orbit.server.cinterop.pty.orbit_eventfd_drain
import com.johnan.orbit.server.cinterop.pty.orbit_eventfd_wake
import com.johnan.orbit.server.cinterop.pty.orbit_pty_close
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
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.posix.SIGKILL
import platform.posix.SIGTERM
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Process-wide `epoll` reactor multiplexing all Linux PTY master descriptor read waits onto a
 * single dedicated OS thread so idle sessions never pin [Dispatchers.IO] workers.
 */
@OptIn(ExperimentalForeignApi::class, DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
internal object PosixPtyReactor {
    private const val MAX_BATCH_EVENTS = 64

    private val lockPtr =
        nativeHeap.alloc<pthread_mutex_t>().also {
            pthread_mutex_init(it.ptr, null)
        }
    private val waiters = HashMap<Int, CompletableDeferred<Unit>>()

    private val epollFd: Int
    private val eventFd: Int

    init {
        val epfd = orbit_epoll_create()
        check(epfd >= 0) { "Failed to create epoll instance for PosixPtyReactor" }
        val efd = orbit_eventfd_create()
        if (efd < 0) {
            orbit_pty_close(epfd)
            error("Failed to create eventfd for PosixPtyReactor")
        }
        if (orbit_epoll_register_eventfd(epfd, efd) != 0) {
            orbit_pty_close(efd)
            orbit_pty_close(epfd)
            error("Failed to register eventfd with epoll in PosixPtyReactor")
        }
        epollFd = epfd
        eventFd = efd

        val reactorDispatcher = newSingleThreadContext("orbit-pty-reactor")
        CoroutineScope(reactorDispatcher).launch {
            runReactorLoop()
        }
    }

    private inline fun <T> withLock(block: () -> T): T {
        pthread_mutex_lock(lockPtr.ptr)
        return try {
            block()
        } finally {
            pthread_mutex_unlock(lockPtr.ptr)
        }
    }

    /**
     * Registers a one-shot waiter for [fd] if [isClosed] returns false under the reactor lock.
     *
     * Checking [isClosed] under the same lock used by [unregisterAndComplete] guarantees that
     * [fd] can never be armed in `epoll` after [PosixPtyProcess.close] has unregistered and
     * closed it.
     */
    fun armWaiter(
        fd: Int,
        isClosed: () -> Boolean,
    ): CompletableDeferred<Unit>? {
        val waiter = CompletableDeferred<Unit>()
        var previous: CompletableDeferred<Unit>? = null
        val armed =
            withLock {
                if (isClosed()) {
                    false
                } else {
                    previous = waiters.put(fd, waiter)
                    if (orbit_epoll_arm_fd(epollFd, fd) == 0) {
                        true
                    } else {
                        waiters.remove(fd)
                        false
                    }
                }
            }
        previous?.complete(Unit)
        return if (armed) waiter else null
    }

    /**
     * Removes [waiter] and clears the `epoll` registration for [fd] only if [waiter] is still the
     * active registration for [fd] (safe against FD reuse after close).
     */
    fun cancelWaiter(
        fd: Int,
        waiter: CompletableDeferred<Unit>,
    ) {
        withLock {
            if (waiters[fd] === waiter) {
                waiters.remove(fd)
                orbit_epoll_remove_fd(epollFd, fd)
            }
        }
    }

    /**
     * Removes [fd] from `epoll` and completes any active waiter before the caller closes [fd].
     */
    fun unregisterAndComplete(fd: Int) {
        val waiter =
            withLock {
                orbit_epoll_remove_fd(epollFd, fd)
                waiters.remove(fd)
            }
        if (waiter != null) {
            waiter.complete(Unit)
            orbit_eventfd_wake(eventFd)
        }
    }

    private fun runReactorLoop() {
        val readyFds = IntArray(MAX_BATCH_EVENTS)
        val toComplete = ArrayList<CompletableDeferred<Unit>>(MAX_BATCH_EVENTS)
        while (true) {
            val count =
                readyFds.usePinned { pinned ->
                    orbit_epoll_wait_fds(epollFd, pinned.addressOf(0), MAX_BATCH_EVENTS, -1)
                }
            if (count <= 0) continue

            toComplete.clear()
            withLock {
                for (i in 0 until count) {
                    val fd = readyFds[i]
                    if (fd == eventFd) {
                        orbit_eventfd_drain(eventFd)
                    } else {
                        waiters.remove(fd)?.let { toComplete.add(it) }
                    }
                }
            }
            for (i in 0 until toComplete.size) {
                toComplete[i].complete(Unit)
            }
        }
    }
}

/**
 * POSIX `forkpty()`-backed [PtyProcess] using native C interop for fork/exec safety
 * and non-blocking PTY master I/O multiplexed over [PosixPtyReactor].
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
class PosixPtyProcess private constructor(
    override val pid: Int,
    initialMasterFd: Int,
    private val writeTimeoutMs: Int = PtySpawnSpec.DEFAULT_WRITE_TIMEOUT_MS,
) : PtyProcess {
    private val writeMutex = Mutex()
    private val masterFd = AtomicInt(initialMasterFd)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var cachedExitCode: Int? = null

    private fun readNonBlockingInline(
        fd: Int,
        buffer: ByteArray,
        offset: Int,
        maxLength: Int,
    ): Int =
        buffer.usePinned { pinned ->
            orbit_pty_read_nonblocking(fd, pinned.addressOf(offset), maxLength)
        }

    override suspend fun readOutput(
        buffer: ByteArray,
        timeoutMs: Int,
    ): Int {
        if (closed.load() || buffer.isEmpty()) return -1
        val fd = masterFd.load()
        if (fd < 0) return -1

        val immediate = readNonBlockingInline(fd, buffer, 0, buffer.size)
        if (immediate != 0) return immediate
        if (timeoutMs <= 0) return 0

        val waiter = PosixPtyReactor.armWaiter(fd) { closed.load() || masterFd.load() != fd } ?: return -1
        val signalled =
            try {
                withTimeoutOrNull(timeoutMs.toLong()) {
                    waiter.await()
                } != null
            } finally {
                PosixPtyReactor.cancelWaiter(fd, waiter)
            }

        if (closed.load()) return -1
        val currentFd = masterFd.load()
        if (currentFd != fd) return -1
        if (!signalled) return 0

        return readNonBlockingInline(currentFd, buffer, 0, buffer.size)
    }

    override suspend fun readAvailable(
        buffer: ByteArray,
        offset: Int,
        maxLength: Int,
    ): Int {
        if (closed.load()) return -1
        if (offset < 0 || maxLength <= 0 || offset + maxLength > buffer.size) return 0
        val fd = masterFd.load()
        if (fd < 0) return -1
        return readNonBlockingInline(fd, buffer, offset, maxLength)
    }

    override suspend fun writeInput(data: ByteArray): Boolean {
        if (closed.load()) return false
        if (data.isEmpty()) return true
        return writeMutex.withLock {
            if (closed.load()) return@withLock false
            val fd = masterFd.load()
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
        val fd = masterFd.load()
        if (closed.load() || fd < 0) return false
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
        if (closed.load() || cachedExitCode != null) return null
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
        if (!closed.compareAndSet(false, true)) return
        val fd = masterFd.exchange(-1)
        if (fd >= 0) {
            PosixPtyReactor.unregisterAndComplete(fd)
            orbit_pty_close(fd)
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
                    throw IllegalStateException("Failed to forkpty for '${spec.executable}'")
                }
                PosixPtyProcess(
                    pid = childPid,
                    initialMasterFd = fd,
                    writeTimeoutMs = spec.writeTimeoutMs,
                )
            }
    }
}
