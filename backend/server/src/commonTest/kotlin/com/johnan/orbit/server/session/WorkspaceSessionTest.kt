package com.johnan.orbit.server.session

import com.johnan.orbit.server.ServerConfig
import com.johnan.orbit.server.protocol.ClientFrame
import com.johnan.orbit.server.protocol.TtyProtocol
import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class FakePtyProcess(
    override val pid: Int,
) : PtyProcess {
    private val outputChannel = Channel<ByteArray>(Channel.UNLIMITED)
    private var leftover: ByteArray? = null
    private var leftoverOffset: Int = 0
    val writtenInputs = mutableListOf<ByteArray>()
    val resizeHistory = mutableListOf<Pair<Int, Int>>()
    var terminated = false
    var closed = false
    private var exitCode: Int? = null

    fun emitOutput(text: String) {
        outputChannel.trySend(text.encodeToByteArray())
    }

    fun finishWithExitCode(code: Int) {
        exitCode = code
        outputChannel.close()
    }

    override suspend fun readOutput(
        buffer: ByteArray,
        timeoutMs: Int,
    ): Int {
        leftover?.let { pending ->
            return consumeLeftover(pending, buffer, offset = 0, maxLength = buffer.size)
        }
        val next =
            withTimeoutOrNull(timeoutMs.toLong()) {
                outputChannel.receiveCatching().getOrNull()
            }
        if (next == null) {
            return if (outputChannel.isClosedForReceive) -1 else 0
        }
        return copyChunk(next, buffer, offset = 0, maxLength = buffer.size)
    }

    override suspend fun readAvailable(
        buffer: ByteArray,
        offset: Int,
        maxLength: Int,
    ): Int {
        if (offset < 0 || maxLength <= 0 || offset + maxLength > buffer.size) return 0
        leftover?.let { pending ->
            return consumeLeftover(pending, buffer, offset = offset, maxLength = maxLength)
        }
        val next = outputChannel.tryReceive().getOrNull()
        if (next == null) {
            return if (outputChannel.isClosedForReceive) -1 else 0
        }
        return copyChunk(next, buffer, offset = offset, maxLength = maxLength)
    }

    private fun consumeLeftover(
        pending: ByteArray,
        buffer: ByteArray,
        offset: Int,
        maxLength: Int,
    ): Int {
        val available = pending.size - leftoverOffset
        val count = minOf(available, maxLength)
        pending.copyInto(buffer, offset, leftoverOffset, leftoverOffset + count)
        leftoverOffset += count
        if (leftoverOffset >= pending.size) {
            leftover = null
            leftoverOffset = 0
        }
        return count
    }

    private fun copyChunk(
        chunk: ByteArray,
        buffer: ByteArray,
        offset: Int,
        maxLength: Int,
    ): Int {
        val count = minOf(chunk.size, maxLength)
        chunk.copyInto(buffer, offset, 0, count)
        if (count < chunk.size) {
            leftover = chunk
            leftoverOffset = count
        }
        return count
    }

    override suspend fun writeInput(data: ByteArray): Boolean {
        writtenInputs.add(data)
        return true
    }

    override fun resize(
        cols: Int,
        rows: Int,
        xpixel: Int,
        ypixel: Int,
    ): Boolean {
        resizeHistory.add(cols to rows)
        return true
    }

    override fun pollExitCode(): Int? = exitCode

    override fun readCurrentWorkingDirectory(): String = "/workspace/demo"

    override suspend fun terminate(graceMs: Long): Int? {
        terminated = true
        if (exitCode == null) {
            exitCode = 0
        }
        outputChannel.close()
        return exitCode
    }

    override fun close() {
        closed = true
        outputChannel.close()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceSessionTest {
    private fun defaultConfig(): ServerConfig =
        ServerConfig(
            agyBinary = "/opt/bin/agy",
            personaDir = "/opt/persona",
        )

    @Test
    fun spawnsWithProjectAndContinueAndDoesNotRetryOnNonZeroExit() =
        runTest {
            val spawnedSpecs = mutableListOf<PtySpawnSpec>()
            val processes = mutableListOf<FakePtyProcess>()
            var nextPid = 100

            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = mapOf("CLI_GRAPHICS" to "kitty"),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        spawnedSpecs.add(spec)
                        FakePtyProcess(nextPid++).also { processes.add(it) }
                    },
                    projectIdProvider = { "proj-demo-1" },
                    dirExists = { it == "/opt/persona" },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            assertEquals(1, spawnedSpecs.size)
            assertEquals(
                listOf("--project", "proj-demo-1", "--add-dir", "/opt/persona", "--continue"),
                spawnedSpecs[0].args,
            )

            processes[0].finishWithExitCode(1)
            runCurrent()

            assertEquals(1, spawnedSpecs.size)
            assertFalse(session.isRunning())
            assertEquals(1, session.snapshotStatus().exitCode)

            session.close()
        }

    @Test
    fun restartReinvokesProjectIdProviderAndOmitsContinueWhenRequested() =
        runTest {
            val spawnedSpecs = mutableListOf<PtySpawnSpec>()
            val processes = mutableListOf<FakePtyProcess>()
            var nextPid = 100
            var projectCounter = 0

            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = mapOf("CLI_GRAPHICS" to "kitty"),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        spawnedSpecs.add(spec)
                        FakePtyProcess(nextPid++).also { processes.add(it) }
                    },
                    projectIdProvider = { "proj-demo-${++projectCounter}" },
                    dirExists = { it == "/opt/persona" },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            assertEquals(1, spawnedSpecs.size)
            assertEquals(
                listOf("--project", "proj-demo-1", "--add-dir", "/opt/persona", "--continue"),
                spawnedSpecs[0].args,
            )

            session.restart(continueSession = false)
            runCurrent()

            assertTrue(processes[0].terminated)
            assertEquals(2, spawnedSpecs.size)
            assertEquals(
                listOf("--project", "proj-demo-2", "--add-dir", "/opt/persona"),
                spawnedSpecs[1].args,
            )
            assertTrue(session.isRunning())

            session.close()
            assertTrue(processes[1].terminated)
        }

    @Test
    fun projectIdProviderFailureEmitsErrorNoticeAndSkipsPtySpawn() =
        runTest {
            val spawnedSpecs = mutableListOf<PtySpawnSpec>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        spawnedSpecs.add(spec)
                        FakePtyProcess(100)
                    },
                    projectIdProvider = { throw IllegalStateException("project creation failed") },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val client = session.attachClient()
            drainText(client)

            session.ensureStarted()
            runCurrent()

            assertEquals(0, spawnedSpecs.size)
            assertFalse(session.isRunning())
            val status = session.snapshotStatus()
            assertFalse(status.running)
            assertEquals(127, status.exitCode)
            val output = drainText(client)
            assertTrue(output.contains("Failed to prepare workspace project: project creation failed"))

            session.close()
        }

    @Test
    fun zeroClientTerminalResponsePassthroughForwardsQueryReplyToPty() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(200).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            // With 0 clients connected, PTY emits DSR cursor position query -> emulator replies to PTY
            processes[0].emitOutput("\u001B[6n")
            runCurrent()

            val combinedWritten = processes[0].writtenInputs.joinToString("") { it.decodeToString() }
            assertEquals("\u001B[1;1R", combinedWritten)

            session.close()
        }

    @Test
    fun activeInputResizeOwnershipIgnoresSecondaryHandshakeOverwrite() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(300).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            val clientA = session.attachClient()
            session.handleClientFrame(clientA, ClientFrame.Handshake(140, 45))
            assertEquals(140 to 45, processes[0].resizeHistory.last())

            // Secondary client sends default 80x24 handshake & initial 80x24 resize -> must NOT overwrite 140x45
            val clientB = session.attachClient()
            session.handleClientFrame(clientB, ClientFrame.Handshake(80, 24))
            session.handleClientFrame(clientB, ClientFrame.Resize(80, 24))
            assertEquals(140 to 45, session.snapshotStatus().let { it.cols to it.rows })

            // Secondary client sends passive resize without input -> still ignored
            session.handleClientFrame(clientB, ClientFrame.Resize(100, 32))
            assertEquals(140 to 45, session.snapshotStatus().let { it.cols to it.rows })

            // Client B types actual input -> acquires ownership and applies its stored 100x32 dimensions
            session.handleClientFrame(clientB, ClientFrame.Input("ls\r".encodeToByteArray()))
            assertEquals(100 to 32, session.snapshotStatus().let { it.cols to it.rows })
            assertEquals(100 to 32, processes[0].resizeHistory.last())

            // When owner Client B pauses, resize ownership yields to unpaused Client A
            session.handleClientFrame(clientB, ClientFrame.Pause)
            session.handleClientFrame(clientA, ClientFrame.Resize(120, 38))
            assertEquals(120 to 38, session.snapshotStatus().let { it.cols to it.rows })
            assertEquals(120 to 38, processes[0].resizeHistory.last())

            session.close()
        }

    @Test
    fun pauseAndResumeRehydratesAtomicallyAndSlowClientTriggersResync() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(400).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            val fastClient = session.attachClient()
            val slowClient = session.attachClient()
            drainText(fastClient)
            drainText(slowClient)

            // Pause fastClient, emit output, verify nothing sent while paused, then Resume re-hydrates
            session.handleClientFrame(fastClient, ClientFrame.Pause)
            processes[0].emitOutput("hello-during-pause\r\n")
            runCurrent()

            assertTrue(fastClient.outbound.isEmpty)
            session.handleClientFrame(fastClient, ClientFrame.Resume())
            val resumedText = drainText(fastClient)
            assertTrue(resumedText.contains("hello-during-pause"))

            // Flood > 300 chunks without draining slowClient -> slowClient flags needsResync while fastClient gets updates
            for (i in 1..300) {
                processes[0].emitOutput("line-$i\r\n")
                runCurrent()
            }
            assertTrue(slowClient.needsResync)

            // Fast client receives frames without blocking
            var fastReceived = 0
            while (fastClient.outbound.tryReceive().isSuccess) {
                fastReceived++
            }
            assertTrue(fastReceived > 0)

            // Drain slowClient and invoke resyncIfNeeded -> needsResync clears and atomic snapshot arrives
            while (slowClient.outbound.tryReceive().isSuccess) {
                // empty slow queue
            }
            session.resyncIfNeeded(slowClient)
            assertFalse(slowClient.needsResync)
            val resyncedText = drainText(slowClient)
            assertTrue(resyncedText.contains("line-300"))

            session.close()
        }

    @Test
    fun restartAndStatusReflectTitleAgentStateAndProcessLifecycle() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            var nextPid = 500
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(nextPid++).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            processes[0].emitOutput("\u001B]2;⏳ waiting | demo\u0007\u0007")
            runCurrent()

            val status = session.snapshotStatus()
            assertEquals("demo", status.id)
            assertTrue(status.running)
            assertEquals(500, status.pid)
            assertEquals("waiting", status.agentState)
            assertTrue(status.waitingConfirmation)
            assertTrue(status.unreadAttention)
            assertTrue(status.lastActivityEpochMs > 0)

            session.restart(continueSession = false)
            runCurrent()

            assertTrue(processes[0].terminated)
            assertEquals(2, processes.size)
            val postRestart = session.snapshotStatus()
            assertEquals(501, postRestart.pid)
            assertEquals(null, postRestart.agentState)
            assertFalse(postRestart.waitingConfirmation)
            assertFalse(postRestart.unreadAttention)

            session.close()
        }

    @Test
    fun restartReEvaluatesEnvProviderForUpdatedTokens() =
        runTest {
            val spawnedSpecs = mutableListOf<PtySpawnSpec>()
            val processes = mutableListOf<FakePtyProcess>()
            var nextPid = 600
            var currentEnv =
                mapOf(
                    "GH_TOKEN" to "personal-token",
                    "GITHUB_TOKEN" to "personal-token",
                )

            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        spawnedSpecs.add(spec)
                        FakePtyProcess(nextPid++).also { processes.add(it) }
                    },
                    projectIdProvider = { "proj-demo-1" },
                    envProvider = { currentEnv },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            assertEquals(1, spawnedSpecs.size)
            assertEquals("personal-token", spawnedSpecs[0].env["GH_TOKEN"])
            assertEquals("personal-token", spawnedSpecs[0].env["GITHUB_TOKEN"])

            currentEnv =
                mapOf(
                    "GH_TOKEN" to "org-token",
                    "GITHUB_TOKEN" to "org-token",
                )

            session.restart()
            runCurrent()

            assertTrue(processes[0].terminated)
            assertEquals(2, spawnedSpecs.size)
            assertEquals("org-token", spawnedSpecs[1].env["GH_TOKEN"])
            assertEquals("org-token", spawnedSpecs[1].env["GITHUB_TOKEN"])

            session.close()
        }

    @Test
    fun detachClientTransfersAndAppliesResizeToRemainingClient() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(700).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            val desktopClient = session.attachClient()
            session.handleClientFrame(desktopClient, ClientFrame.Handshake(140, 45))
            assertEquals(140 to 45, processes[0].resizeHistory.last())

            val mobileClient = session.attachClient()
            session.handleClientFrame(mobileClient, ClientFrame.Handshake(48, 36))
            session.handleClientFrame(mobileClient, ClientFrame.Input("ls\r".encodeToByteArray()))
            assertEquals(48 to 36, processes[0].resizeHistory.last())
            assertEquals(48 to 36, session.snapshotStatus().let { it.cols to it.rows })

            session.detachClient(mobileClient)
            assertEquals(140 to 45, processes[0].resizeHistory.last())
            assertEquals(140 to 45, session.snapshotStatus().let { it.cols to it.rows })

            // Detaching active owner when remaining client is paused must NOT apply paused dimensions
            val pausedClient = session.attachClient()
            session.handleClientFrame(pausedClient, ClientFrame.Handshake(60, 20))
            session.handleClientFrame(pausedClient, ClientFrame.Pause)
            session.detachClient(desktopClient)
            assertEquals(140 to 45, processes[0].resizeHistory.last())
            assertEquals(140 to 45, session.snapshotStatus().let { it.cols to it.rows })

            session.close()
        }

    @Test
    fun resyncIfNeededDrainsStaleBacklogBeforeSendingSnapshot() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(701).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            val slowClient = session.attachClient()
            drainText(slowClient)

            for (i in 1..300) {
                processes[0].emitOutput("line-$i\r\n")
                runCurrent()
            }
            assertTrue(slowClient.needsResync)

            // Invoke resyncIfNeeded directly while outbound is still full of stale frames
            session.resyncIfNeeded(slowClient)
            assertFalse(slowClient.needsResync)

            var frameCount = 0
            val sb = StringBuilder()
            while (true) {
                val frame = slowClient.outbound.tryReceive().getOrNull() ?: break
                frameCount++
                if (frame.isNotEmpty() && frame[0] == TtyProtocol.SERVER_OUTPUT) {
                    sb.append(frame.decodeToString(1, frame.size))
                }
            }
            assertTrue(frameCount <= 2, "Expected stale backlog drained before snapshot, got $frameCount frames")
            assertTrue(sb.toString().contains("line-300"))

            session.close()
        }

    @Test
    fun attachClientChunksLargeSnapshotsWithoutOverflowingOutbound() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(702).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            // Populate scrollback with alternating RGB cells so serialized snapshot exceeds 64 KiB
            val styledLine =
                buildString {
                    for (col in 0 until 80) {
                        val r = (col * 3) and 0xFF
                        val g = (col * 5) and 0xFF
                        val b = (col * 7) and 0xFF
                        append("\u001B[38;2;")
                            .append(r)
                            .append(';')
                            .append(g)
                            .append(';')
                            .append(b)
                            .append('m')
                        append(('A'.code + (col % 26)).toChar())
                    }
                    append("\u001B[0m\r\n")
                }
            for (line in 0 until 200) {
                processes[0].emitOutput(styledLine)
                runCurrent()
            }

            val client = session.attachClient()
            assertFalse(client.needsResync)

            var outputFrameCount = 0
            val totalPayload = StringBuilder()
            while (true) {
                val frame = client.outbound.tryReceive().getOrNull() ?: break
                if (frame.isNotEmpty() && frame[0] == TtyProtocol.SERVER_OUTPUT) {
                    outputFrameCount++
                    totalPayload.append(frame.decodeToString(1, frame.size))
                }
            }

            val snapshotText = totalPayload.toString()
            assertTrue(outputFrameCount >= 2, "Expected chunked snapshot (>=2 frames), got $outputFrameCount")
            assertTrue(snapshotText.startsWith("\u001B[?2026h"))
            assertTrue(snapshotText.endsWith("\u001B[?2026l"))

            session.close()
        }

    @Test
    fun coalescesMultipleReadAvailableChunksIntoSingleBroadcast() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(703).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            val client = session.attachClient()
            drainText(client)

            processes[0].emitOutput("first-")
            processes[0].emitOutput("second-")
            processes[0].emitOutput("third")
            runCurrent()

            val frames = mutableListOf<String>()
            while (true) {
                val frame = client.outbound.tryReceive().getOrNull() ?: break
                if (frame.isNotEmpty() && frame[0] == TtyProtocol.SERVER_OUTPUT) {
                    frames.add(frame.decodeToString(1, frame.size))
                }
            }

            assertEquals(listOf("first-second-third"), frames)

            session.close()
        }

    @Test
    fun propagatesScrollbackAndImageMemoryBoundsToEmulatorConfig() =
        runTest {
            val defaultSession =
                WorkspaceSession(
                    workspaceId = "demo-default",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(704) },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, defaultSession.emulator.config.maxScrollback)
            assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, defaultSession.emulator.config.maxImageMemoryBytes)
            assertEquals(16 * 1024 * 1024, defaultSession.emulator.config.maxImageMemoryBytes)
            defaultSession.close()

            val customConfig =
                defaultConfig().copy(
                    maxScrollback = 2_500,
                    maxImageMemoryBytes = 8 * 1024 * 1024,
                )
            val customSession =
                WorkspaceSession(
                    workspaceId = "demo-custom",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = customConfig,
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(705) },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(2_500, customSession.emulator.config.maxScrollback)
            assertEquals(8 * 1024 * 1024, customSession.emulator.config.maxImageMemoryBytes)
            customSession.close()
        }

    @Test
    fun deferredSyncHandshakeReplaysDeltaOrFallsBackToSnapshot() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            var clockMs = 1_000L
            val session =
                WorkspaceSession(
                    workspaceId = "demo-sync",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig().copy(deltaRingBufferBytes = 128),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(800).also { processes.add(it) } },
                    nowMs = { clockMs },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            // Output while zero clients attached still increments sequence and populates ring buffer
            processes[0].emitOutput("boot-line-1\r\n")
            runCurrent()
            val seqAfterBoot = session.currentSequence()
            val epoch1 = session.currentSessionEpoch()
            assertEquals(1L, seqAfterBoot)

            // Deferred client receives nothing until Handshake; also ignored by live broadcasts while awaiting
            val deferredClient = session.attachClient(deferInitialSync = true)
            assertTrue(deferredClient.awaitingInitialSync)
            assertTrue(deferredClient.syncEnabled)
            processes[0].emitOutput("delta-a-")
            runCurrent()
            processes[0].emitOutput("delta-b")
            runCurrent()
            assertTrue(deferredClient.outbound.isEmpty)

            // Handshake with seqAfterBoot replays delta-a- and delta-b coalesced + SyncMeta(mode="delta")
            session.handleClientFrame(
                deferredClient,
                ClientFrame.Handshake(
                    cols = TtyProtocol.DEFAULT_COLS,
                    rows = TtyProtocol.DEFAULT_ROWS,
                    lastSeq = seqAfterBoot,
                    sessionEpoch = epoch1,
                    sync = true,
                ),
            )
            assertFalse(deferredClient.awaitingInitialSync)
            val replayFrames = drainAllFrames(deferredClient)
            val seqChunks = replayFrames.mapNotNull { TtyProtocol.decodeSequencedOutput(it) }
            val replayedText = seqChunks.joinToString("") { it.second.decodeToString() }
            assertEquals("delta-a-delta-b", replayedText)
            assertEquals(1, seqChunks.size)
            assertEquals(session.currentSequence(), seqChunks[0].first)
            val deltaMeta = replayFrames.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single()
            assertEquals("delta", deltaMeta.mode)
            assertEquals(epoch1, deltaMeta.epoch)
            assertEquals(session.currentSequence(), deltaMeta.seq)

            // Up-to-date reconnect receives only SyncMeta(mode="delta")
            val upToDateClient = session.attachClient(deferInitialSync = true)
            session.handleClientFrame(
                upToDateClient,
                ClientFrame.Handshake(
                    cols = TtyProtocol.DEFAULT_COLS,
                    rows = TtyProtocol.DEFAULT_ROWS,
                    lastSeq = session.currentSequence(),
                    sessionEpoch = epoch1,
                    sync = true,
                ),
            )
            val upToDateFrames = drainAllFrames(upToDateClient)
            assertEquals(1, upToDateFrames.size)
            val upToDateMeta = TtyProtocol.decodeSyncMeta(upToDateFrames[0])
            assertNotNull(upToDateMeta)
            assertEquals("delta", upToDateMeta.mode)

            // Exceed 128-byte ring buffer -> reconnect with stale seq falls back to snapshot
            val staleSeq = session.currentSequence()
            processes[0].emitOutput("X".repeat(200))
            runCurrent()
            val evictedClient = session.attachClient(deferInitialSync = true)
            session.handleClientFrame(
                evictedClient,
                ClientFrame.Handshake(
                    cols = TtyProtocol.DEFAULT_COLS,
                    rows = TtyProtocol.DEFAULT_ROWS,
                    lastSeq = staleSeq,
                    sessionEpoch = epoch1,
                    sync = true,
                ),
            )
            val snapshotFrames = drainAllFrames(evictedClient)
            assertTrue(snapshotFrames.any { it.isNotEmpty() && it[0] == TtyProtocol.SERVER_OUTPUT })
            val snapMeta = snapshotFrames.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single()
            assertEquals("snapshot", snapMeta.mode)
            assertEquals(session.currentSequence(), snapMeta.seq)

            // completeDeferredSyncIfNeeded flushes snapshot if Handshake was never sent
            val noHandshakeClient = session.attachClient(deferInitialSync = true)
            session.completeDeferredSyncIfNeeded(noHandshakeClient)
            assertFalse(noHandshakeClient.awaitingInitialSync)
            val fallbackFrames = drainAllFrames(noHandshakeClient)
            assertEquals("snapshot", fallbackFrames.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single().mode)

            session.close()
        }

    @Test
    fun resumeWithSyncAndRestartEpochRotationWorkCorrectly() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            var clockMs = 5_000L
            val session =
                WorkspaceSession(
                    workspaceId = "demo-resume",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig(),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(801).also { processes.add(it) } },
                    nowMs = { clockMs },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            val legacyClient = session.attachClient()
            val syncClient = session.attachClient(deferInitialSync = true)
            session.handleClientFrame(
                syncClient,
                ClientFrame.Handshake(TtyProtocol.DEFAULT_COLS, TtyProtocol.DEFAULT_ROWS, sync = true),
            )
            drainAllFrames(legacyClient)
            drainAllFrames(syncClient)

            // Live broadcasts use SERVER_OUTPUT for legacyClient and SERVER_OUTPUT_SEQ for syncClient
            processes[0].emitOutput("live-1")
            runCurrent()
            val legacyLive = drainAllFrames(legacyClient).single()
            assertEquals(TtyProtocol.SERVER_OUTPUT, legacyLive[0])
            val syncLive = drainAllFrames(syncClient).single()
            assertEquals(TtyProtocol.SERVER_OUTPUT_SEQ, syncLive[0])
            val seqAtPause = TtyProtocol.decodeSequencedOutput(syncLive)!!.first
            val epochBeforeRestart = session.currentSessionEpoch()

            // Pause syncClient, emit output, then resume with lastSeq & epoch -> delta replay
            session.handleClientFrame(syncClient, ClientFrame.Pause)
            processes[0].emitOutput("while-paused")
            runCurrent()
            assertTrue(syncClient.outbound.isEmpty)

            session.handleClientFrame(
                syncClient,
                ClientFrame.Resume(lastSeq = seqAtPause, sessionEpoch = epochBeforeRestart),
            )
            val resumedFrames = drainAllFrames(syncClient)
            val deltaPayloads = resumedFrames.mapNotNull { TtyProtocol.decodeSequencedOutput(it) }
            assertEquals("while-paused", deltaPayloads.joinToString("") { it.second.decodeToString() })
            assertEquals("delta", resumedFrames.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single().mode)

            // Pause another sync client across restart() -> epoch rotates and old epoch falls back to snapshot
            val pausedAcrossRestart = session.attachClient(deferInitialSync = true)
            session.handleClientFrame(
                pausedAcrossRestart,
                ClientFrame.Handshake(TtyProtocol.DEFAULT_COLS, TtyProtocol.DEFAULT_ROWS, sync = true),
            )
            drainAllFrames(pausedAcrossRestart)
            val seqBeforeRestart = session.currentSequence()
            session.handleClientFrame(pausedAcrossRestart, ClientFrame.Pause)

            clockMs += 1_000L
            session.restart(continueSession = false)
            runCurrent()

            val newEpoch = session.currentSessionEpoch()
            assertTrue(newEpoch != epochBeforeRestart)

            val activePostRestart = drainAllFrames(syncClient)
            val resetMeta = activePostRestart.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single()
            assertEquals("reset", resetMeta.mode)
            assertEquals(newEpoch, resetMeta.epoch)

            // Paused client resumes with old epoch -> gets snapshot with new epoch
            session.handleClientFrame(
                pausedAcrossRestart,
                ClientFrame.Resume(lastSeq = seqBeforeRestart, sessionEpoch = epochBeforeRestart),
            )
            val postRestartSnap = drainAllFrames(pausedAcrossRestart)
            val snapMeta = postRestartSnap.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single()
            assertEquals("snapshot", snapMeta.mode)
            assertEquals(newEpoch, snapMeta.epoch)

            session.close()
        }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun kittyDigestDeduplicationAndApcBoundarySplittingOnSnapshot() =
        runTest {
            val processes = mutableListOf<FakePtyProcess>()
            val session =
                WorkspaceSession(
                    workspaceId = "demo-kitty",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = defaultConfig().copy(deltaRingBufferBytes = 16),
                    scope = backgroundScope,
                    ptySpawner = { FakePtyProcess(802).also { processes.add(it) } },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            // Emit a > 64 KiB valid stored PNG via chunked Kitty APC so snapshot upload exceeds 64 KiB
            val rawBytes = createStoredRgbaPng(width = 128, height = 128)
            val b64 = Base64.encode(rawBytes)
            assertTrue(b64.length > 64 * 1024)
            var offset = 0
            var first = true
            while (offset < b64.length) {
                val end = minOf(offset + 4096, b64.length)
                val more = if (end < b64.length) 1 else 0
                val hdr = if (first) "a=T,f=100,i=5,U=1,c=2,r=1,m=$more".also { first = false } else "m=$more"
                processes[0].emitOutput("\u001B_G$hdr;${b64.substring(offset, end)}\u001B\\")
                offset = end
            }
            runCurrent()

            val client1 = session.attachClient(deferInitialSync = true)
            session.handleClientFrame(
                client1,
                ClientFrame.Handshake(TtyProtocol.DEFAULT_COLS, TtyProtocol.DEFAULT_ROWS, sync = true),
            )
            val client1Frames = drainAllFrames(client1)
            val client1OutFrames = client1Frames.filter { it.isNotEmpty() && it[0] == TtyProtocol.SERVER_OUTPUT }
            for (frame in client1OutFrames) {
                assertTrue(frame.size <= 64 * 1024, "Expected frame <= 64 KiB, got ${frame.size}")
            }
            val kittyUploadFrames =
                client1OutFrames.filter { frame ->
                    frame.size >= 4 &&
                        frame[1] == 0x1B.toByte() &&
                        frame[2] == '_'.code.toByte() &&
                        frame[3] == 'G'.code.toByte()
                }
            assertTrue(kittyUploadFrames.size >= 2, "Expected Kitty upload split across >=2 APC-aligned frames")

            val meta1 = client1Frames.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single()
            assertEquals("snapshot", meta1.mode)
            assertTrue(meta1.images.containsKey(5))
            assertTrue(meta1.skippedImages.isEmpty())

            // Second client reconnects with cached digest -> image 5 skipped, no APC upload emitted
            val client2 = session.attachClient(deferInitialSync = true)
            session.handleClientFrame(
                client2,
                ClientFrame.Handshake(
                    cols = TtyProtocol.DEFAULT_COLS,
                    rows = TtyProtocol.DEFAULT_ROWS,
                    lastSeq = 0L,
                    sessionEpoch = session.currentSessionEpoch(),
                    cachedImages = meta1.images,
                    sync = true,
                ),
            )
            val client2Frames = drainAllFrames(client2)
            val meta2 = client2Frames.mapNotNull { TtyProtocol.decodeSyncMeta(it) }.single()
            assertEquals("snapshot", meta2.mode)
            assertEquals(listOf(5), meta2.skippedImages)
            assertEquals(meta1.images, meta2.images)
            val client2Payload =
                client2Frames
                    .filter { it.isNotEmpty() && it[0] == TtyProtocol.SERVER_OUTPUT }
                    .joinToString("") { it.decodeToString(1, it.size) }
            assertFalse(client2Payload.contains("a=t,f=100,i=5"))
            assertTrue(client2Payload.contains("\u001B_Ga=d,d=a;\u001B\\"))

            session.close()
        }

    @Test
    fun spawnsMultipleExistingAddDirsInConfiguredOrder() =
        runTest {
            val spawnedSpecs = mutableListOf<PtySpawnSpec>()
            val config =
                defaultConfig().copy(
                    addDirs = listOf("/opt/orbit/addons", "/opt/persona", "/custom/skills"),
                )
            val session =
                WorkspaceSession(
                    workspaceId = "demo-multi",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = config,
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        spawnedSpecs.add(spec)
                        FakePtyProcess(900)
                    },
                    projectIdProvider = { "proj-multi" },
                    dirExists = { true },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            assertEquals(1, spawnedSpecs.size)
            assertEquals(
                listOf(
                    "--project",
                    "proj-multi",
                    "--add-dir",
                    "/opt/orbit/addons",
                    "--add-dir",
                    "/opt/persona",
                    "--add-dir",
                    "/custom/skills",
                    "--continue",
                ),
                spawnedSpecs[0].args,
            )

            session.close()
        }

    @Test
    fun omitsNonExistentAddDirsWhenSpawning() =
        runTest {
            val spawnedSpecs = mutableListOf<PtySpawnSpec>()
            val config =
                defaultConfig().copy(
                    addDirs = listOf("/missing/one", "/opt/persona", "/missing/two"),
                )
            val session =
                WorkspaceSession(
                    workspaceId = "demo-filter",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = config,
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        spawnedSpecs.add(spec)
                        FakePtyProcess(901)
                    },
                    projectIdProvider = { "proj-filter" },
                    dirExists = { it == "/opt/persona" },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            assertEquals(1, spawnedSpecs.size)
            assertEquals(
                listOf("--project", "proj-filter", "--add-dir", "/opt/persona", "--continue"),
                spawnedSpecs[0].args,
            )

            session.close()
        }

    @Test
    fun emitsZeroAddDirFlagsWhenAddDirsIsEmpty() =
        runTest {
            val spawnedSpecs = mutableListOf<PtySpawnSpec>()
            val config = defaultConfig().copy(addDirs = emptyList())
            val session =
                WorkspaceSession(
                    workspaceId = "demo-slim",
                    targetDir = "/workspace/demo",
                    env = emptyMap(),
                    config = config,
                    scope = backgroundScope,
                    ptySpawner = { spec ->
                        spawnedSpecs.add(spec)
                        FakePtyProcess(902)
                    },
                    projectIdProvider = { "proj-slim" },
                    dirExists = { true },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            session.ensureStarted()
            runCurrent()

            assertEquals(1, spawnedSpecs.size)
            assertEquals(
                listOf("--project", "proj-slim", "--continue"),
                spawnedSpecs[0].args,
            )

            session.close()
        }

    private fun drainAllFrames(handle: ClientHandle): List<ByteArray> {
        val frames = mutableListOf<ByteArray>()
        while (true) {
            val frame = handle.outbound.tryReceive().getOrNull() ?: break
            frames.add(frame)
        }
        return frames
    }

    private fun drainText(handle: ClientHandle): String {
        val sb = StringBuilder()
        while (true) {
            val frame = handle.outbound.tryReceive().getOrNull() ?: break
            if (frame.isNotEmpty() && frame[0] == TtyProtocol.SERVER_OUTPUT) {
                sb.append(frame.decodeToString(1, frame.size))
            }
        }
        return sb.toString()
    }

    private fun createStoredRgbaPng(
        width: Int,
        height: Int,
    ): ByteArray {
        val raw = ByteArray(height * (1 + width * 4))
        for (y in 0 until height) {
            val rowOff = y * (1 + width * 4)
            raw[rowOff] = 0
            for (x in 0 until width) {
                val p = rowOff + 1 + x * 4
                raw[p] = ((x + y) and 0xFF).toByte()
                raw[p + 1] = 0x40
                raw[p + 2] = 0x80.toByte()
                raw[p + 3] = 0xFF.toByte()
            }
        }
        val blockCount = ((raw.size + 65534) / 65535).coerceAtLeast(1)
        val zlib = ByteArray(2 + blockCount * 5 + raw.size + 4)
        zlib[0] = 0x78
        zlib[1] = 0x01
        var outPos = 2
        var inPos = 0
        for (b in 0 until blockCount) {
            val len = minOf(65535, raw.size - inPos)
            zlib[outPos++] = if (inPos + len >= raw.size) 0x01 else 0x00
            zlib[outPos++] = (len and 0xFF).toByte()
            zlib[outPos++] = ((len ushr 8) and 0xFF).toByte()
            val nlen = len xor 0xFFFF
            zlib[outPos++] = (nlen and 0xFF).toByte()
            zlib[outPos++] = ((nlen ushr 8) and 0xFF).toByte()
            raw.copyInto(zlib, outPos, inPos, inPos + len)
            outPos += len
            inPos += len
        }
        var s1 = 1L
        var s2 = 0L
        for (byte in raw) {
            s1 = (s1 + (byte.toInt() and 0xFF)) % 65521L
            s2 = (s2 + s1) % 65521L
        }
        writeInt32Be(zlib, outPos, ((s2 shl 16) or s1).toInt())
        val ihdr = ByteArray(13)
        writeInt32Be(ihdr, 0, width)
        writeInt32Be(ihdr, 4, height)
        ihdr[8] = 8
        ihdr[9] = 6
        val ihdrChunk = pngChunk("IHDR", ihdr)
        val idatChunk = pngChunk("IDAT", zlib)
        val iendChunk = pngChunk("IEND", ByteArray(0))
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        return sig + ihdrChunk + idatChunk + iendChunk
    }

    private fun pngChunk(
        type: String,
        data: ByteArray,
    ): ByteArray {
        val out = ByteArray(12 + data.size)
        writeInt32Be(out, 0, data.size)
        for (i in 0 until 4) {
            out[4 + i] = type[i].code.toByte()
        }
        data.copyInto(out, 8)
        return out
    }

    private fun writeInt32Be(
        dst: ByteArray,
        offset: Int,
        value: Int,
    ) {
        dst[offset] = ((value ushr 24) and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 3] = (value and 0xFF).toByte()
    }
}
