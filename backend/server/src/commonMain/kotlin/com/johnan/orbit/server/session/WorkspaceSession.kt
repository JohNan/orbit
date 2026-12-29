package com.johnan.orbit.server.session

import com.johnan.orbit.server.ServerConfig
import com.johnan.orbit.server.currentTimeMillis
import com.johnan.orbit.server.http.RemoteSessionStatus
import com.johnan.orbit.server.isDirectory
import com.johnan.orbit.server.protocol.ClientFrame
import com.johnan.orbit.server.protocol.SyncMetaPayload
import com.johnan.orbit.server.protocol.TtyProtocol
import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec
import com.johnan.orbit.server.spawnPty
import com.johnan.orbit.server.workspace.AgentState
import com.johnan.orbit.server.workspace.AgentStateParser
import com.johnan.terminal.core.TerminalConfig
import com.johnan.terminal.core.TerminalEmulator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * Per-WebSocket-client outbound queue and flow-control state attached to a [WorkspaceSession].
 */
class ClientHandle internal constructor(
    val id: Long,
    val outbound: Channel<ByteArray> = Channel(capacity = CLIENT_CHANNEL_CAPACITY),
) {
    @Volatile
    var paused: Boolean = false
        internal set

    @Volatile
    var needsResync: Boolean = false
        internal set

    @Volatile
    var syncEnabled: Boolean = false
        internal set

    @Volatile
    var awaitingInitialSync: Boolean = false
        internal set

    internal var cols: Int = TtyProtocol.DEFAULT_COLS
    internal var rows: Int = TtyProtocol.DEFAULT_ROWS
    internal var resizeCountAfterHandshake: Int = 0
    internal var cachedImageDigests: Map<Int, String> = emptyMap()

    companion object {
        const val CLIENT_CHANNEL_CAPACITY = 256
    }
}

/**
 * Owns one persistent PTY child process and one headless [TerminalEmulator] for a workspace,
 * multiplexing WebSocket clients with bounded queues, PAUSE/RESUME atomic re-hydration,
 * active-input resize ownership, and per-workspace `--project` launch.
 */
class WorkspaceSession(
    val workspaceId: String,
    val targetDir: String,
    private val env: Map<String, String>,
    private val config: ServerConfig,
    private val scope: CoroutineScope,
    private val ptySpawner: (PtySpawnSpec) -> PtyProcess = ::spawnPty,
    private val projectIdProvider: () -> String = { workspaceId },
    private val envProvider: () -> Map<String, String> = { env },
    private val dirExists: (String) -> Boolean = ::isDirectory,
    private val spawnSpecFactory: (
        cwd: String,
        env: Map<String, String>,
        cols: Int,
        rows: Int,
        useContinue: Boolean,
        projectId: String,
    ) -> PtySpawnSpec = { cwd, spawnEnv, cols, rows, useContinue, projectId ->
        val args =
            buildList {
                add("--project")
                add(projectId)
                for (dir in config.effectiveAddDirs()) {
                    if (dirExists(dir)) {
                        add("--add-dir")
                        add(dir)
                    }
                }
                if (useContinue) {
                    add("--continue")
                }
            }
        PtySpawnSpec(
            executable = config.agyBinary,
            args = args,
            cwd = cwd,
            env = spawnEnv,
            cols = cols,
            rows = rows,
        )
    },
    private val nowMs: () -> Long = ::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val emulatorMutex = Mutex()
    private val lifecycleMutex = Mutex()
    private val kittyUploadCache = TerminalStateSerializer.KittyUploadCache()

    private val clients = LinkedHashMap<Long, ClientHandle>()
    private var nextClientId = 1L
    private var resizeOwnerClientId: Long? = null

    private var currentCols = TtyProtocol.DEFAULT_COLS
    private var currentRows = TtyProtocol.DEFAULT_ROWS

    private val responseChannel = Channel<ByteArray>(capacity = 64)

    internal val emulator: TerminalEmulator =
        TerminalEmulator(
            config =
                TerminalConfig(
                    initialRows = currentRows,
                    initialCols = currentCols,
                    maxScrollback = config.maxScrollback.coerceAtLeast(0),
                    kittyGraphicsEnabled = true,
                    maxImageMemoryBytes = config.maxImageMemoryBytes.coerceAtLeast(0),
                ),
            onTerminalResponse = { response ->
                // Invoked synchronously inside emulatorMutex from processPtyOutput
                val allClientsPausedOrAbsent = clients.isEmpty() || clients.values.all { it.paused }
                if (allClientsPausedOrAbsent) {
                    responseChannel.trySend(response.encodeToByteArray())
                }
            },
        ).apply {
            headlessMode = true
        }

    @Volatile
    private var currentProcess: PtyProcess? = null

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var stopRequested: Boolean = false

    @Volatile
    private var unreadAttention: Boolean = false

    @Volatile
    private var lastExitCode: Int? = null

    @Volatile
    private var lastActivityEpochMs: Long = nowMs()

    @Volatile
    private var lastClientDetachEpochMs: Long = nowMs()

    @Volatile
    private var lastAgentState: AgentState? = null

    @Volatile
    private var attachedClientCount: Int = 0

    private var lastBellCount: Long = 0L
    private var lastTitle: String? = null
    private var restartGeneration: Long = 1L
    private var sessionEpoch: String = "${nowMs()}-1"
    private var currentSeq: Long = 0L
    private var lastResizeSeq: Long = 0L
    private val deltaRingBuffer = OutputRingBuffer(config.deltaRingBufferBytes)
    private var readerJob: Job? = null
    private var responseJob: Job? = null
    private var attentionJob: Job? = null
    private var startupReady: CompletableDeferred<Unit>? = null

    fun isRunning(): Boolean = running

    fun connectedClientCount(): Int = attachedClientCount

    fun idleSinceEpochMs(): Long = maxOf(lastActivityEpochMs, lastClientDetachEpochMs)

    fun isAgentBusy(): Boolean = running && (lastAgentState?.isActive == true)

    internal fun currentSessionEpoch(): String = sessionEpoch

    internal fun currentSequence(): Long = currentSeq

    /**
     * Ensures the PTY reader, response writer, and attention monitor coroutines are active,
     * suspending until the initial project provisioning and PTY spawn attempt finishes.
     */
    suspend fun ensureStarted() {
        val ready =
            lifecycleMutex.withLock {
                if (running || (readerJob?.isActive == true)) {
                    startupReady
                } else {
                    startLoopsLocked(useContinue = true)
                }
            }
        ready?.await()
    }

    /**
     * Terminates the current PTY, resets emulator state, and spawns a fresh PTY process.
     */
    suspend fun restart(continueSession: Boolean = true) {
        val ready =
            lifecycleMutex.withLock {
                stopLoopsLocked(keepClientsOpen = true)
                emulatorMutex.withLock {
                    emulator.resetSync()
                    emulator.processOutputSync("\u001B]2;\u0007")
                    kittyUploadCache.clear()
                    lastBellCount = emulator.bellCount
                    lastTitle = null
                    lastAgentState = null
                    unreadAttention = false
                    lastExitCode = null
                    lastActivityEpochMs = nowMs()
                    restartGeneration++
                    sessionEpoch = "${nowMs()}-$restartGeneration"
                    deltaRingBuffer.clear(currentSeq)
                    lastResizeSeq = currentSeq
                    for (client in clients.values) {
                        client.cachedImageDigests = emptyMap()
                    }
                    val clearBytes = "\u001Bc\u001B[2J\u001B[H".encodeToByteArray()
                    broadcastOutputLocked(clearBytes)
                    broadcastTitleLocked("")
                    val resetMeta =
                        SyncMetaPayload(
                            epoch = sessionEpoch,
                            seq = currentSeq,
                            mode = "reset",
                        )
                    val resetFrame = TtyProtocol.encodeSyncMeta(resetMeta)
                    for (client in clients.values) {
                        if (client.paused || client.needsResync || client.awaitingInitialSync || !client.syncEnabled) {
                            continue
                        }
                        if (!client.outbound.trySend(resetFrame).isSuccess) {
                            client.needsResync = true
                        }
                    }
                }
                stopRequested = false
                startLoopsLocked(useContinue = continueSession)
            }
        ready.await()
    }

    /**
     * Shuts down this session permanently, terminating the child PTY and closing all attached clients.
     */
    suspend fun close() {
        lifecycleMutex.withLock {
            stopLoopsLocked(keepClientsOpen = false)
            emulatorMutex.withLock {
                kittyUploadCache.clear()
                clients.values.forEach { it.outbound.close() }
                clients.clear()
                attachedClientCount = 0
                resizeOwnerClientId = null
            }
            responseChannel.close()
        }
    }

    /**
     * Registers a new WebSocket client and optionally defers the initial snapshot until the client's
     * handshake frame arrives for delta-vs-snapshot negotiation.
     */
    suspend fun attachClient(deferInitialSync: Boolean = false): ClientHandle =
        emulatorMutex.withLock {
            val handle = ClientHandle(id = nextClientId++)
            clients[handle.id] = handle
            attachedClientCount = clients.size
            unreadAttention = false
            if (deferInitialSync) {
                handle.syncEnabled = true
                handle.awaitingInitialSync = true
            } else {
                enqueueSnapshotLocked(handle)
            }
            handle
        }

    /**
     * Flushes a full snapshot if a deferred-sync client has not yet completed its handshake sync.
     */
    suspend fun completeDeferredSyncIfNeeded(handle: ClientHandle) {
        emulatorMutex.withLock {
            if (handle.id !in clients || !handle.awaitingInitialSync) return
            handle.awaitingInitialSync = false
            enqueueSnapshotLocked(handle, handle.cachedImageDigests)
        }
    }

    /**
     * Unregisters a WebSocket client and reassigns resize ownership if needed.
     */
    suspend fun detachClient(handle: ClientHandle) {
        emulatorMutex.withLock {
            clients.remove(handle.id)
            attachedClientCount = clients.size
            if (clients.isEmpty()) {
                lastClientDetachEpochMs = nowMs()
            }
            handle.outbound.close()
            if (resizeOwnerClientId == handle.id) {
                val nextOwner =
                    clients.values.firstOrNull { !it.paused }
                        ?: clients.values.firstOrNull()
                resizeOwnerClientId = nextOwner?.id
                if (nextOwner != null && !nextOwner.paused && hasExplicitDimensions(nextOwner)) {
                    applyResizeLocked(nextOwner.cols, nextOwner.rows)
                }
            }
        }
    }

    /**
     * Re-hydrates a client whose bounded channel overflowed (`needsResync == true`).
     */
    suspend fun resyncIfNeeded(handle: ClientHandle) {
        emulatorMutex.withLock {
            if (handle.id !in clients || handle.paused || !handle.needsResync || handle.awaitingInitialSync) return
            drainChannel(handle.outbound)
            handle.needsResync = false
            enqueueSnapshotLocked(handle, handle.cachedImageDigests)
        }
    }

    /**
     * Processes a decoded [ClientFrame] from [handle].
     */
    suspend fun handleClientFrame(
        handle: ClientHandle,
        frame: ClientFrame,
    ) {
        when (frame) {
            is ClientFrame.Handshake -> {
                emulatorMutex.withLock {
                    handle.cols = frame.cols
                    handle.rows = frame.rows
                    if (frame.sync || frame.lastSeq != null || frame.cachedImages.isNotEmpty()) {
                        handle.syncEnabled = true
                    }
                    if (frame.cachedImages.isNotEmpty()) {
                        handle.cachedImageDigests = frame.cachedImages
                    }
                    var resized = false
                    if (resizeOwnerClientId == null) {
                        resizeOwnerClientId = handle.id
                        resized = applyResizeLocked(frame.cols, frame.rows)
                    }
                    if (handle.awaitingInitialSync) {
                        handle.awaitingInitialSync = false
                        val geometryChanged = resized || frame.cols != currentCols || frame.rows != currentRows
                        syncClientLocked(
                            handle = handle,
                            lastSeq = frame.lastSeq,
                            clientEpoch = frame.sessionEpoch,
                            cachedImages = frame.cachedImages,
                            geometryChanged = geometryChanged,
                        )
                    }
                }
            }
            is ClientFrame.Resize -> {
                emulatorMutex.withLock {
                    handle.cols = frame.cols
                    handle.rows = frame.rows
                    handle.resizeCountAfterHandshake++
                    val currentOwner = resizeOwnerClientId?.let { clients[it] }
                    if (!handle.paused && (currentOwner == null || currentOwner.paused)) {
                        resizeOwnerClientId = handle.id
                    }
                    if (!handle.paused && resizeOwnerClientId == handle.id) {
                        applyResizeLocked(frame.cols, frame.rows)
                    }
                }
            }
            is ClientFrame.Input -> {
                if (frame.data.isEmpty()) return
                val isQueryResponse = QueryResponseFilter.isTerminalQueryResponse(frame.data)
                var shouldForward = true
                emulatorMutex.withLock {
                    if (isQueryResponse) {
                        val owner = resizeOwnerClientId
                        val ownerActive = owner != null && clients[owner]?.paused != true
                        if (ownerActive && owner != handle.id) {
                            shouldForward = false
                        } else if (!ownerActive) {
                            resizeOwnerClientId = handle.id
                        }
                    } else {
                        unreadAttention = false
                        lastActivityEpochMs = nowMs()
                        val previousOwner = resizeOwnerClientId
                        resizeOwnerClientId = handle.id
                        if (previousOwner != handle.id && !handle.paused && hasExplicitDimensions(handle)) {
                            applyResizeLocked(handle.cols, handle.rows)
                        }
                    }
                }
                if (shouldForward) {
                    currentProcess?.writeInput(frame.data)
                }
            }
            ClientFrame.Pause -> {
                emulatorMutex.withLock {
                    handle.paused = true
                    if (resizeOwnerClientId == handle.id) {
                        val nextOwner = clients.values.firstOrNull { !it.paused }
                        resizeOwnerClientId = nextOwner?.id
                        if (nextOwner != null && hasExplicitDimensions(nextOwner)) {
                            applyResizeLocked(nextOwner.cols, nextOwner.rows)
                        }
                    }
                }
            }
            is ClientFrame.Resume -> {
                emulatorMutex.withLock {
                    handle.paused = false
                    handle.needsResync = false
                    handle.awaitingInitialSync = false
                    unreadAttention = false
                    if (frame.lastSeq != null || frame.cachedImages.isNotEmpty()) {
                        handle.syncEnabled = true
                    }
                    if (frame.cachedImages.isNotEmpty()) {
                        handle.cachedImageDigests = frame.cachedImages
                    }
                    val currentOwner = resizeOwnerClientId?.let { clients[it] }
                    var geometryChanged = false
                    if (currentOwner == null || currentOwner.paused) {
                        resizeOwnerClientId = handle.id
                        if (hasExplicitDimensions(handle)) {
                            geometryChanged = applyResizeLocked(handle.cols, handle.rows)
                        }
                    }
                    drainChannel(handle.outbound)
                    syncClientLocked(
                        handle = handle,
                        lastSeq = frame.lastSeq,
                        clientEpoch = frame.sessionEpoch,
                        cachedImages = handle.cachedImageDigests,
                        geometryChanged = geometryChanged,
                    )
                }
            }
        }
    }

    private fun hasExplicitDimensions(handle: ClientHandle): Boolean =
        handle.resizeCountAfterHandshake > 1 ||
            handle.cols != TtyProtocol.DEFAULT_COLS ||
            handle.rows != TtyProtocol.DEFAULT_ROWS

    /**
     * Returns an immutable status snapshot for REST inspection endpoints.
     */
    suspend fun snapshotStatus(): RemoteSessionStatus =
        emulatorMutex.withLock {
            val title = emulator.windowTitle.value?.takeIf { it.isNotBlank() }
            val parsedAgentState = AgentStateParser.fromWindowTitle(title)
            val proc = currentProcess
            val liveCwd = emulator.currentWorkingDirectory.value ?: proc?.readCurrentWorkingDirectory()
            RemoteSessionStatus(
                id = workspaceId,
                running = running,
                pid = proc?.pid,
                cols = currentCols,
                rows = currentRows,
                attachedClients = clients.size,
                title = title,
                agentState = parsedAgentState?.wireToken,
                waitingConfirmation = parsedAgentState == AgentState.WAITING,
                unreadAttention = unreadAttention,
                lastActivityEpochMs = lastActivityEpochMs,
                cwd = liveCwd,
                exitCode = lastExitCode,
            )
        }

    private fun startLoopsLocked(useContinue: Boolean): CompletableDeferred<Unit> {
        stopRequested = false
        running = true
        lastActivityEpochMs = nowMs()
        if (responseJob == null || responseJob?.isActive != true) {
            responseJob =
                scope.launch {
                    for (respBytes in responseChannel) {
                        currentProcess?.writeInput(respBytes)
                    }
                }
        }
        if (attentionJob == null || attentionJob?.isActive != true) {
            attentionJob =
                scope.launch {
                    emulator.attentionEvents.collect {
                        val noActiveClient =
                            emulatorMutex.withLock {
                                clients.isEmpty() || clients.values.all { it.paused }
                            }
                        if (noActiveClient) {
                            unreadAttention = true
                        }
                    }
                }
        }
        val ready = CompletableDeferred<Unit>()
        startupReady = ready
        val job = scope.launch { runSessionLoop(useContinue, ready) }
        job.invokeOnCompletion { ready.complete(Unit) }
        readerJob = job
        return ready
    }

    private suspend fun stopLoopsLocked(keepClientsOpen: Boolean) {
        stopRequested = true
        running = false
        lastAgentState = null
        val reader = readerJob
        readerJob = null
        startupReady?.complete(Unit)
        startupReady = null
        val proc = currentProcess
        if (proc != null) {
            proc.terminate()
            proc.close()
            currentProcess = null
        }
        reader?.cancel()
        reader?.join()
        if (!keepClientsOpen) {
            attentionJob?.cancel()
            attentionJob = null
            responseJob?.cancel()
            responseJob = null
        }
    }

    private suspend fun runSessionLoop(
        useContinue: Boolean,
        startupReady: CompletableDeferred<Unit>,
    ) {
        val process: PtyProcess
        try {
            if (!scope.isActive || stopRequested) {
                running = false
                lastAgentState = null
                return
            }
            val (cols, rows) = emulatorMutex.withLock { currentCols to currentRows }
            val spec =
                try {
                    val (projectId, spawnEnv) =
                        withContext(ioDispatcher) {
                            val id = projectIdProvider().trim()
                            require(id.isNotEmpty()) { "Workspace project ID must not be blank" }
                            id to envProvider()
                        }
                    spawnSpecFactory(targetDir, spawnEnv, cols, rows, useContinue, projectId)
                } catch (e: CancellationException) {
                    running = false
                    lastAgentState = null
                    throw e
                } catch (e: Throwable) {
                    val errMsg = "\r\n[Failed to prepare workspace project: ${e.message}]\r\n"
                    emitInternalOutput(errMsg.encodeToByteArray())
                    running = false
                    lastAgentState = null
                    lastExitCode = 127
                    return
                }
            process =
                try {
                    ptySpawner(spec)
                } catch (e: CancellationException) {
                    running = false
                    lastAgentState = null
                    throw e
                } catch (e: Throwable) {
                    val errMsg = "\r\n[Failed to spawn PTY (${spec.executable}): ${e.message}]\r\n"
                    emitInternalOutput(errMsg.encodeToByteArray())
                    running = false
                    lastAgentState = null
                    lastExitCode = 127
                    return
                }

            currentProcess = process
            running = true
            lastExitCode = null
        } finally {
            startupReady.complete(Unit)
        }

        val buffer = ByteArray(READ_BUFFER_BYTES)
        try {
            while (scope.isActive && !stopRequested) {
                val firstRead = process.readOutput(buffer, timeoutMs = IDLE_POLL_TIMEOUT_MS)
                if (firstRead > 0) {
                    var totalRead = firstRead
                    var sawEof = false
                    while (totalRead < buffer.size && scope.isActive && !stopRequested) {
                        val more =
                            process.readAvailable(
                                buffer = buffer,
                                offset = totalRead,
                                maxLength = buffer.size - totalRead,
                            )
                        if (more > 0) {
                            totalRead += more
                        } else {
                            if (more < 0) sawEof = true
                            break
                        }
                    }
                    processPtyOutput(buffer, totalRead)
                    if (sawEof) break
                } else if (firstRead < 0) {
                    break
                }
            }
        } catch (e: CancellationException) {
            running = false
            lastAgentState = null
            process.terminate()
            process.close()
            currentProcess = null
            throw e
        }

        val exitCode =
            if (stopRequested) {
                process.terminate()
            } else {
                process.awaitExitCode(2_000L) ?: process.terminate()
            }
        process.close()
        currentProcess = null

        if (stopRequested) {
            running = false
            lastAgentState = null
            lastExitCode = exitCode
            return
        }

        running = false
        lastAgentState = null
        lastExitCode = exitCode
        val exitNotice = "\r\n[Session exited with code ${exitCode ?: -1}]\r\n"
        emitInternalOutput(exitNotice.encodeToByteArray())
    }

    private suspend fun processPtyOutput(
        bytes: ByteArray,
        length: Int = bytes.size,
    ) {
        emulatorMutex.withLock {
            lastActivityEpochMs = nowMs()
            emulator.processOutputSync(bytes, length)
            if (emulator.bellCount > lastBellCount) {
                lastBellCount = emulator.bellCount
                if (clients.isEmpty() || clients.values.all { it.paused }) {
                    unreadAttention = true
                }
            }
            broadcastOutputLocked(bytes, length)
            val newTitle = emulator.windowTitle.value
            if (newTitle != null && newTitle != lastTitle) {
                lastTitle = newTitle
                lastAgentState = AgentStateParser.fromWindowTitle(newTitle)
                broadcastTitleLocked(newTitle)
            }
        }
    }

    private suspend fun emitInternalOutput(bytes: ByteArray) {
        processPtyOutput(bytes)
    }

    private fun syncClientLocked(
        handle: ClientHandle,
        lastSeq: Long?,
        clientEpoch: String?,
        cachedImages: Map<Int, String>,
        geometryChanged: Boolean,
    ) {
        val canDeltaReplay =
            handle.syncEnabled &&
                !geometryChanged &&
                lastSeq != null &&
                clientEpoch == sessionEpoch &&
                lastSeq >= lastResizeSeq

        if (canDeltaReplay) {
            when (val delta = deltaRingBuffer.readAfter(lastSeq, currentSeq)) {
                DeltaReadResult.UpToDate -> {
                    sendSyncMetaLocked(
                        handle = handle,
                        mode = "delta",
                        images = handle.cachedImageDigests,
                        skippedImages = emptyList(),
                    )
                    return
                }
                is DeltaReadResult.Chunks -> {
                    if (enqueueDeltaChunksLocked(handle, delta.chunks)) {
                        emulator.windowTitle.value?.let { title ->
                            if (!handle.outbound.trySend(TtyProtocol.encodeTitle(title)).isSuccess) {
                                handle.needsResync = true
                                return
                            }
                        }
                        sendSyncMetaLocked(
                            handle = handle,
                            mode = "delta",
                            images = handle.cachedImageDigests,
                            skippedImages = emptyList(),
                        )
                        return
                    }
                    drainChannel(handle.outbound)
                    handle.needsResync = false
                }
                DeltaReadResult.Evicted -> Unit
            }
        }

        enqueueSnapshotLocked(handle, cachedImages)
    }

    private fun enqueueDeltaChunksLocked(
        handle: ClientHandle,
        chunks: List<SequencedOutputChunk>,
    ): Boolean {
        val maxPayload = SNAPSHOT_CHUNK_BYTES - 9
        var idx = 0
        while (idx < chunks.size) {
            val first = chunks[idx]
            if (first.bytes.size > maxPayload) {
                var offset = 0
                while (offset < first.bytes.size) {
                    val len = minOf(maxPayload, first.bytes.size - offset)
                    val isFinal = offset + len >= first.bytes.size
                    val sliceSeq = if (isFinal) first.seq else (first.seq - 1).coerceAtLeast(0L)
                    val frame = TtyProtocol.encodeSequencedOutput(sliceSeq, first.bytes, offset, len)
                    if (!handle.outbound.trySend(frame).isSuccess) {
                        return false
                    }
                    offset += len
                }
                idx++
                continue
            }

            var batchBytes = first.bytes.size
            var endIdx = idx + 1
            while (endIdx < chunks.size && batchBytes + chunks[endIdx].bytes.size <= maxPayload) {
                batchBytes += chunks[endIdx].bytes.size
                endIdx++
            }
            val frame =
                if (endIdx == idx + 1) {
                    TtyProtocol.encodeSequencedOutput(first.seq, first.bytes)
                } else {
                    val combined = ByteArray(batchBytes)
                    var writeOffset = 0
                    for (k in idx until endIdx) {
                        val part = chunks[k].bytes
                        part.copyInto(combined, writeOffset)
                        writeOffset += part.size
                    }
                    TtyProtocol.encodeSequencedOutput(chunks[endIdx - 1].seq, combined)
                }
            if (!handle.outbound.trySend(frame).isSuccess) {
                return false
            }
            idx = endIdx
        }
        return true
    }

    private fun enqueueSnapshotLocked(
        handle: ClientHandle,
        cachedImages: Map<Int, String> = handle.cachedImageDigests,
    ) {
        val parts =
            TerminalStateSerializer.serializeParts(
                emulator = emulator,
                kittyCache = kittyUploadCache,
                clientCachedImageDigests = cachedImages,
            )
        if (!enqueueOutputBytesLocked(handle, parts.preamble)) return
        val maxUploadChunk = SNAPSHOT_CHUNK_BYTES - 1
        for (upload in parts.kittyUploads) {
            val uploadChunks = splitKittyUploadAtApcBoundaries(upload, maxUploadChunk)
            for (chunk in uploadChunks) {
                if (!enqueueOutputBytesLocked(handle, chunk)) return
            }
        }
        if (!enqueueOutputBytesLocked(handle, parts.screenBody)) return
        emulator.windowTitle.value?.let { title ->
            if (!handle.outbound.trySend(TtyProtocol.encodeTitle(title)).isSuccess) {
                handle.needsResync = true
                return
            }
        }
        if (handle.syncEnabled) {
            sendSyncMetaLocked(
                handle = handle,
                mode = "snapshot",
                images = parts.imageDigests,
                skippedImages = parts.skippedImageIds.sorted(),
            )
            if (!handle.needsResync) {
                handle.cachedImageDigests = parts.imageDigests
            }
        }
    }

    private fun enqueueOutputBytesLocked(
        handle: ClientHandle,
        bytes: ByteArray,
    ): Boolean {
        if (bytes.isEmpty()) return true
        val maxPayload = SNAPSHOT_CHUNK_BYTES - 1
        val chunkSize = maxOf(maxPayload, (bytes.size + MAX_SNAPSHOT_CHUNKS - 1) / MAX_SNAPSHOT_CHUNKS)
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(chunkSize, bytes.size - offset)
            val res = handle.outbound.trySend(TtyProtocol.encodeOutput(bytes, offset, len))
            if (!res.isSuccess) {
                handle.needsResync = true
                return false
            }
            offset += len
        }
        return true
    }

    private fun splitKittyUploadAtApcBoundaries(
        upload: ByteArray,
        maxChunkBytes: Int,
    ): List<ByteArray> {
        if (upload.size <= maxChunkBytes) return listOf(upload)
        val boundaries = mutableListOf(0)
        var i = 3
        while (i + 2 < upload.size) {
            if (upload[i] == 0x1B.toByte() &&
                upload[i + 1] == '_'.code.toByte() &&
                upload[i + 2] == 'G'.code.toByte()
            ) {
                boundaries.add(i)
                i += 3
            } else {
                i++
            }
        }
        val result = mutableListOf<ByteArray>()
        var batchStart = 0
        for (bIdx in 1 until boundaries.size) {
            val nextBoundary = boundaries[bIdx]
            if (nextBoundary - batchStart > maxChunkBytes) {
                val prevBoundary = boundaries[bIdx - 1]
                if (prevBoundary > batchStart) {
                    result.add(upload.copyOfRange(batchStart, prevBoundary))
                    batchStart = prevBoundary
                }
            }
        }
        if (batchStart < upload.size) {
            result.add(upload.copyOfRange(batchStart, upload.size))
        }
        return result
    }

    private fun sendSyncMetaLocked(
        handle: ClientHandle,
        mode: String,
        images: Map<Int, String>,
        skippedImages: List<Int>,
    ) {
        val meta =
            SyncMetaPayload(
                epoch = sessionEpoch,
                seq = currentSeq,
                mode = mode,
                images = images,
                skippedImages = skippedImages,
            )
        if (!handle.outbound.trySend(TtyProtocol.encodeSyncMeta(meta)).isSuccess) {
            handle.needsResync = true
        }
    }

    private fun broadcastOutputLocked(
        bytes: ByteArray,
        length: Int = bytes.size,
    ) {
        if (length <= 0) return
        val seq = ++currentSeq
        deltaRingBuffer.append(seq, bytes, offset = 0, length = length)

        var legacyFrame: ByteArray? = null
        var seqFrame: ByteArray? = null
        for (client in clients.values) {
            if (client.paused || client.needsResync || client.awaitingInitialSync) continue
            val frame =
                if (client.syncEnabled) {
                    seqFrame ?: TtyProtocol.encodeSequencedOutput(seq, bytes, offset = 0, length = length).also {
                        seqFrame = it
                    }
                } else {
                    legacyFrame ?: TtyProtocol.encodeOutput(bytes, offset = 0, length = length).also {
                        legacyFrame = it
                    }
                }
            val res = client.outbound.trySend(frame)
            if (!res.isSuccess) {
                client.needsResync = true
            }
        }
    }

    private fun broadcastTitleLocked(title: String) {
        val frame = TtyProtocol.encodeTitle(title)
        for (client in clients.values) {
            if (client.paused || client.needsResync || client.awaitingInitialSync) continue
            val res = client.outbound.trySend(frame)
            if (!res.isSuccess) {
                client.needsResync = true
            }
        }
    }

    private fun applyResizeLocked(
        cols: Int,
        rows: Int,
    ): Boolean {
        val clampedCols = TtyProtocol.clampCols(cols)
        val clampedRows = TtyProtocol.clampRows(rows)
        if (clampedCols == currentCols && clampedRows == currentRows) return false
        currentCols = clampedCols
        currentRows = clampedRows
        lastResizeSeq = currentSeq
        emulator.resizeSync(clampedRows, clampedCols)
        currentProcess?.resize(clampedCols, clampedRows)
        return true
    }

    private fun drainChannel(channel: Channel<ByteArray>) {
        while (channel.tryReceive().isSuccess) {
            // Drain stale buffered deltas prior to atomic snapshot re-hydration
        }
    }

    companion object {
        private const val READ_BUFFER_BYTES = 64 * 1024
        private const val IDLE_POLL_TIMEOUT_MS = 5_000
        private const val SNAPSHOT_CHUNK_BYTES = 64 * 1024
        private const val MAX_SNAPSHOT_CHUNKS = 128
    }
}
