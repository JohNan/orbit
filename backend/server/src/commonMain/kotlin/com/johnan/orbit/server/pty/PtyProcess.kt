package com.johnan.orbit.server.pty

import kotlinx.coroutines.delay

/**
 * Process launch specification for spawning a child inside a pseudo-terminal.
 */
data class PtySpawnSpec(
    val executable: String,
    val args: List<String> = emptyList(),
    val cwd: String,
    val env: Map<String, String> = emptyMap(),
    val cols: Int = 80,
    val rows: Int = 24,
    val xpixel: Int = 0,
    val ypixel: Int = 0,
    val writeTimeoutMs: Int = DEFAULT_WRITE_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_WRITE_TIMEOUT_MS: Int = 5_000
    }
}

/**
 * Platform abstraction over an interactive pseudo-terminal child process.
 */
interface PtyProcess {
    val pid: Int

    /**
     * Reads available bytes into [buffer], waiting up to [timeoutMs] milliseconds.
     *
     * @return number of bytes read (>0), 0 on timeout/would-block, or -1 on EOF/error.
     */
    suspend fun readOutput(
        buffer: ByteArray,
        timeoutMs: Int = 200,
    ): Int

    /**
     * Reads immediately available bytes without blocking into [buffer] starting at [offset],
     * up to [maxLength] bytes.
     *
     * @return number of bytes read (>0), 0 if none immediately available, or -1 on EOF/error.
     */
    suspend fun readAvailable(
        buffer: ByteArray,
        offset: Int = 0,
        maxLength: Int = buffer.size - offset,
    ): Int = 0

    /**
     * Writes all bytes in [data] to the PTY master file descriptor.
     */
    suspend fun writeInput(data: ByteArray): Boolean

    /**
     * Updates the PTY window size and delivers SIGWINCH to the foreground process group.
     */
    fun resize(
        cols: Int,
        rows: Int,
        xpixel: Int = 0,
        ypixel: Int = 0,
    ): Boolean

    /**
     * Non-blocking check whether the child has exited.
     *
     * @return exit code if terminated, or null if still running.
     */
    fun pollExitCode(): Int?

    /**
     * Reads the child's current working directory (e.g. via `/proc/<pid>/cwd`), or null if unavailable.
     */
    fun readCurrentWorkingDirectory(): String?

    /**
     * Polls until the process reports an exit code or [timeoutMs] elapses.
     */
    suspend fun awaitExitCode(timeoutMs: Long = 1_000L): Int? {
        val pollIntervalMs = 10L
        var elapsed = 0L
        while (elapsed <= timeoutMs) {
            pollExitCode()?.let { return it }
            if (elapsed >= timeoutMs) break
            delay(pollIntervalMs)
            elapsed += pollIntervalMs
        }
        return pollExitCode()
    }

    /**
     * Gracefully terminates the process group (SIGTERM -> wait [graceMs] -> SIGKILL) and closes resources.
     */
    suspend fun terminate(graceMs: Long = 2_000L): Int?

    /**
     * Closes the PTY master descriptor and releases resources.
     */
    fun close()
}
