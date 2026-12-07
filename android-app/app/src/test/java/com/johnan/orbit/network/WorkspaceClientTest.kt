package com.johnan.orbit.network

import io.ktor.client.HttpClient
import io.ktor.client.call.HttpClientCall
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.websocket.CloseReason
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceClientTest {
    private class FakeDefaultWebSocketSession(
        override val coroutineContext: CoroutineContext,
    ) : DefaultWebSocketSession {
        val incomingChannel = Channel<Frame>(Channel.UNLIMITED)
        val outgoingChannel = Channel<Frame>(Channel.UNLIMITED)
        val sentFrames = mutableListOf<Frame>()

        override var pingIntervalMillis: Long = 0L
        override var timeoutMillis: Long = 0L
        override val closeReason: Deferred<CloseReason> =
            CompletableDeferred(CloseReason(CloseReason.Codes.NORMAL, "closed"))
        override var masking: Boolean = false
        override var maxFrameSize: Long = Long.MAX_VALUE
        override val incoming: ReceiveChannel<Frame> get() = incomingChannel
        override val outgoing: SendChannel<Frame> get() = outgoingChannel
        override val extensions: List<WebSocketExtension<*>> = emptyList()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override fun start(negotiatedExtensions: List<WebSocketExtension<*>>) = Unit

        override suspend fun send(frame: Frame) {
            sentFrames.add(frame)
            outgoingChannel.send(frame)
        }

        override suspend fun flush() = Unit

        @Suppress("OVERRIDE_DEPRECATION")
        override fun terminate() {
            incomingChannel.close()
            outgoingChannel.close()
        }
    }

    private fun createFakeSession(scope: CoroutineScope): Pair<DefaultClientWebSocketSession, FakeDefaultWebSocketSession> {
        val httpClient = HttpClient(MockEngine { respond("") })
        val call = HttpClientCall(httpClient)
        val fake = FakeDefaultWebSocketSession(scope.coroutineContext)
        return DefaultClientWebSocketSession(call, fake) to fake
    }

    @Test
    fun testBackoffConstants() {
        assertEquals(1_000L, WorkspaceClient.INITIAL_BACKOFF_MS)
        assertEquals(15_000L, WorkspaceClient.MAX_BACKOFF_MS)
        assertEquals(2.0, WorkspaceClient.BACKOFF_MULTIPLIER, 0.001)
        assertEquals(0.25, WorkspaceClient.BACKOFF_JITTER_FRACTION, 0.001)
    }

    @Test
    fun testAutoReconnectProgressionAndMaxBackoff() =
        runTest {
            val client =
                WorkspaceClient(
                    workspaceId = "test-ws",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = { throw IOException("Connection refused") },
                    backoffJitterProvider = { 0.0 },
                )

            assertEquals(ConnectionState.Disconnected, client.connectionState.value)
            assertEquals(0, client.reconnectAttempts.value)
            assertEquals(1_000L, client.currentBackoffMs)

            // Start connection (fails immediately with sessionOpener throwing)
            client.connect()
            runCurrent()

            // After first failure: attempt 1, backoff advanced to 2s
            assertTrue(client.connectionState.value is ConnectionState.Error)
            assertEquals(1, client.reconnectAttempts.value)
            assertEquals(2_000L, client.currentBackoffMs)

            // Advance time through first delay (1000ms)
            advanceTimeBy(1_000L)
            runCurrent()

            // Second failure: attempt 2, backoff advanced to 4s
            assertTrue(client.connectionState.value is ConnectionState.Error)
            assertEquals(2, client.reconnectAttempts.value)
            assertEquals(4_000L, client.currentBackoffMs)

            // Advance through second delay (2000ms)
            advanceTimeBy(2_000L)
            runCurrent()

            // Third failure: attempt 3, backoff advanced to 8s
            assertTrue(client.connectionState.value is ConnectionState.Error)
            assertEquals(3, client.reconnectAttempts.value)
            assertEquals(8_000L, client.currentBackoffMs)

            // Advance through third delay (4000ms)
            advanceTimeBy(4_000L)
            runCurrent()

            // Fourth failure: attempt 4, backoff capped at 15s (MAX_BACKOFF_MS)
            assertTrue(client.connectionState.value is ConnectionState.Error)
            assertEquals(4, client.reconnectAttempts.value)
            assertEquals(15_000L, client.currentBackoffMs)

            // Advance through fourth delay (8000ms)
            advanceTimeBy(8_000L)
            runCurrent()

            // Fifth failure: attempt 5, backoff remains capped at 15s
            assertTrue(client.connectionState.value is ConnectionState.Error)
            assertEquals(5, client.reconnectAttempts.value)
            assertEquals(15_000L, client.currentBackoffMs)

            client.disconnect()
            runCurrent()
        }

    @Test
    fun testExplicitDisconnectCancelsAutoReconnect() =
        runTest {
            val client =
                WorkspaceClient(
                    workspaceId = "test-ws",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = { throw IOException("Connection refused") },
                    backoffJitterProvider = { 0.0 },
                )

            client.connect()
            runCurrent()

            assertTrue(client.connectionState.value is ConnectionState.Error)
            assertEquals(1, client.reconnectAttempts.value)

            // Explicit user disconnect
            client.disconnect()
            runCurrent()

            assertEquals(ConnectionState.Disconnected, client.connectionState.value)
            assertEquals(0, client.reconnectAttempts.value)
            assertEquals(1_000L, client.currentBackoffMs)

            // Advancing time should NOT trigger any new reconnect attempts
            advanceTimeBy(60_000L)
            runCurrent()

            assertEquals(ConnectionState.Disconnected, client.connectionState.value)
            assertEquals(0, client.reconnectAttempts.value)
        }

    @Test
    fun testManualConnectResetsBackoffAndAttempts() =
        runTest {
            val client =
                WorkspaceClient(
                    workspaceId = "test-ws",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = { throw IOException("Connection refused") },
                    backoffJitterProvider = { 0.0 },
                )

            client.connect()
            runCurrent()

            // Advance through two retry cycles
            advanceTimeBy(1_000L)
            runCurrent()
            advanceTimeBy(2_000L)
            runCurrent()

            assertEquals(3, client.reconnectAttempts.value)
            assertEquals(8_000L, client.currentBackoffMs)

            // Trigger manual reconnect
            client.connect()
            runCurrent()

            // Backoff should reset to initial state and count reset to 1 after immediate failure
            assertEquals(1, client.reconnectAttempts.value)
            assertEquals(2_000L, client.currentBackoffMs)

            client.disconnect()
            runCurrent()
        }

    @Test
    fun testBackoffJitterBoundsAndClamping() =
        runTest {
            var attempts = 0
            val negativeJitterClient =
                WorkspaceClient(
                    workspaceId = "test-ws",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = {
                        attempts++
                        throw IOException("fail")
                    },
                    backoffJitterProvider = { -0.9 }, // clamped to -0.25 -> 750ms
                )

            negativeJitterClient.connect()
            runCurrent()
            assertEquals(1, attempts)

            advanceTimeBy(749L)
            runCurrent()
            assertEquals(1, attempts)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(2, attempts)

            negativeJitterClient.disconnect()
            runCurrent()

            var positiveAttempts = 0
            val positiveJitterClient =
                WorkspaceClient(
                    workspaceId = "test-ws",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = {
                        positiveAttempts++
                        throw IOException("fail")
                    },
                    backoffJitterProvider = { 0.9 }, // clamped to +0.25 -> 1250ms
                )

            positiveJitterClient.connect()
            runCurrent()
            assertEquals(1, positiveAttempts)

            advanceTimeBy(1_249L)
            runCurrent()
            assertEquals(1, positiveAttempts)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(2, positiveAttempts)

            positiveJitterClient.disconnect()
            runCurrent()
        }

    @Test
    fun testParseEndpointSyncQueryParameter() {
        val legacy = WorkspaceClient.parseEndpoint("https://example.com", "ws1", "agy")
        assertEquals("wss://example.com/ws?arg=ws1&arg=agy", legacy.fullWebSocketUrl)

        val sync = WorkspaceClient.parseEndpoint("https://example.com", "ws1", "agy", enableSync = true)
        assertEquals("wss://example.com/ws?arg=ws1&arg=agy&sync=1", sync.fullWebSocketUrl)
    }

    @Test
    fun testHandshakeUsesDesiredDimensionsWithoutRedundantResize() =
        runTest {
            val (wsSession, fake) = createFakeSession(backgroundScope)
            var openedUrl: String? = null
            val client =
                WorkspaceClient(
                    workspaceId = "ws1",
                    proxyHostUrl = "wss://example.com",
                    coroutineScope = backgroundScope,
                    sessionOpener = { url ->
                        openedUrl = url
                        wsSession
                    },
                    backoffJitterProvider = { 0.0 },
                )

            client.updateDesiredDimensions(120, 42)
            client.connect()
            runCurrent()

            assertEquals("wss://example.com/ws?arg=ws1&arg=agy&sync=1", openedUrl)
            assertEquals(ConnectionState.Connected, client.connectionState.value)
            assertEquals(1, fake.sentFrames.size)

            val handshakeText = fake.sentFrames[0].readBytes().decodeToString()
            val obj = Json.parseToJsonElement(handshakeText).jsonObject
            assertEquals(120, obj["columns"]?.jsonPrimitive?.intOrNull)
            assertEquals(42, obj["rows"]?.jsonPrimitive?.intOrNull)
            assertEquals(true, obj["sync"]?.jsonPrimitive?.booleanOrNull)

            // Clamping floor check while disconnected
            client.disconnect()
            runCurrent()
            client.sendResize(4, 2)
            val (wsSession2, fake2) = createFakeSession(backgroundScope)
            val client2 =
                WorkspaceClient(
                    workspaceId = "ws1",
                    proxyHostUrl = "wss://example.com",
                    coroutineScope = backgroundScope,
                    sessionOpener = { wsSession2 },
                    backoffJitterProvider = { 0.0 },
                )
            client2.sendResize(4, 2)
            client2.connect()
            runCurrent()
            val obj2 = Json.parseToJsonElement(fake2.sentFrames[0].readBytes().decodeToString()).jsonObject
            assertEquals(10, obj2["columns"]?.jsonPrimitive?.intOrNull)
            assertEquals(5, obj2["rows"]?.jsonPrimitive?.intOrNull)

            client2.disconnect()
            runCurrent()
        }

    @Test
    fun testDesiredPausedSendsPauseOnConnectAndSkipsHeartbeat() =
        runTest {
            val (wsSession, fake) = createFakeSession(backgroundScope)
            val client =
                WorkspaceClient(
                    workspaceId = "ws1",
                    proxyHostUrl = "wss://example.com",
                    coroutineScope = backgroundScope,
                    sessionOpener = { wsSession },
                    backoffJitterProvider = { 0.0 },
                )

            client.setDesiredPaused(true)
            client.connect()
            runCurrent()

            assertEquals(2, fake.sentFrames.size)
            assertEquals(ClientCommand.PAUSE, fake.sentFrames[1].readBytes().decodeToString())

            // Heartbeats should be skipped while paused
            advanceTimeBy(WorkspaceClient.HEARTBEAT_INTERVAL_MS * 2)
            runCurrent()
            assertEquals(2, fake.sentFrames.size)

            // Resuming sends RESUME and re-enables heartbeats
            client.sendResume()
            runCurrent()
            assertEquals(3, fake.sentFrames.size)
            assertEquals(ClientCommand.RESUME, fake.sentFrames[2].readBytes().decodeToString())

            advanceTimeBy(WorkspaceClient.HEARTBEAT_INTERVAL_MS)
            runCurrent()
            assertEquals(4, fake.sentFrames.size)
            assertEquals(ClientCommand.INPUT, fake.sentFrames[3].readBytes().decodeToString())

            client.disconnect()
            runCurrent()
        }

    @Test
    fun testOnNetworkAvailableTriggersImmediateReconnectAndEmitsReconnecting() =
        runTest {
            val states = mutableListOf<ConnectionState>()
            var attempts = 0
            val pendingAttempt = CompletableDeferred<DefaultClientWebSocketSession>()
            val client =
                WorkspaceClient(
                    workspaceId = "ws1",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = {
                        attempts++
                        if (attempts == 1) {
                            throw IOException("Network down")
                        }
                        pendingAttempt.await()
                    },
                    backoffJitterProvider = { 0.0 },
                )
            val collectorJob =
                backgroundScope.launch {
                    client.connectionState.collect { states.add(it) }
                }
            runCurrent()

            client.connect()
            runCurrent()

            assertEquals(1, attempts)
            assertTrue(client.connectionState.value is ConnectionState.Error)
            assertEquals(2_000L, client.currentBackoffMs)

            // Network recovery triggers immediate reconnect without waiting for backoff delay
            client.onNetworkAvailable()
            runCurrent()

            assertEquals(2, attempts)
            assertEquals(ConnectionState.Connecting, client.connectionState.value)

            val (wsSession, _) = createFakeSession(backgroundScope)
            pendingAttempt.complete(wsSession)
            runCurrent()
            assertEquals(ConnectionState.Connected, client.connectionState.value)

            // Explicit disconnect blocks subsequent onNetworkAvailable
            client.disconnect()
            runCurrent()
            client.onNetworkAvailable()
            runCurrent()
            assertEquals(2, attempts)
            assertEquals(ConnectionState.Disconnected, client.connectionState.value)
            assertTrue(states.contains(ConnectionState.Connecting))
            assertTrue(states.any { it is ConnectionState.Error })
            assertTrue(states.contains(ConnectionState.Connected))

            collectorJob.cancel()
        }

    @Test
    fun testReconnectingStateEmittedOnRetryAttempt() =
        runTest {
            var attempts = 0
            val pendingRetry = CompletableDeferred<DefaultClientWebSocketSession>()
            val client =
                WorkspaceClient(
                    workspaceId = "ws1",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = {
                        attempts++
                        if (attempts == 1) {
                            throw IOException("Initial failure")
                        }
                        pendingRetry.await()
                    },
                    backoffJitterProvider = { 0.0 },
                )

            client.connect()
            runCurrent()
            assertTrue(client.connectionState.value is ConnectionState.Error)

            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(2, attempts)
            assertEquals(ConnectionState.Reconnecting, client.connectionState.value)

            val (wsSession, _) = createFakeSession(backgroundScope)
            pendingRetry.complete(wsSession)
            runCurrent()
            assertEquals(ConnectionState.Connected, client.connectionState.value)

            client.disconnect()
            runCurrent()
        }

    @Test
    fun testWireProtocolOutputSeqSyncMetaResumeAndCachedImages() =
        runTest {
            val (s1, f1) = createFakeSession(backgroundScope)
            val (s2, f2) = createFakeSession(backgroundScope)

            var connectCount = 0
            // Use null provider first to test syncedImages tracking across reconnects
            val syncedClient =
                WorkspaceClient(
                    workspaceId = "ws1",
                    proxyHostUrl = "wss://example.com",
                    coroutineScope = backgroundScope,
                    sessionOpener = {
                        if (connectCount++ == 0) s1 else s2
                    },
                    backoffJitterProvider = { 0.0 },
                )

            val emittedOutputs = mutableListOf<String>()
            val outputJob =
                backgroundScope.launch {
                    syncedClient.outputFlow.collect { bytes ->
                        emittedOutputs.add(bytes.decodeToString())
                    }
                }
            runCurrent()

            syncedClient.connect()
            runCurrent()

            // Send SERVER_OUTPUT_SEQ ('4' + 8-byte big-endian seq=42 + "hello")
            val seqPayload = "hello".toByteArray(StandardCharsets.UTF_8)
            val seqFrame = ByteArray(9 + seqPayload.size)
            seqFrame[0] = '4'.code.toByte()
            val seqValue = 42L
            for (i in 0 until 8) {
                seqFrame[1 + i] = ((seqValue ushr ((7 - i) * 8)) and 0xFFL).toByte()
            }
            System.arraycopy(seqPayload, 0, seqFrame, 9, seqPayload.size)
            f1.incomingChannel.send(Frame.Binary(true, seqFrame))
            runCurrent()
            assertEquals(listOf("hello"), emittedOutputs)

            // Send SERVER_SYNC_META snapshot then delta
            val metaSnapshot = """3{"epoch":"ep-1","seq":55,"mode":"snapshot","images":{"7":"deadbeef"}}"""
            f1.incomingChannel.send(Frame.Text(metaSnapshot))
            val metaDelta = """3{"epoch":"ep-1","seq":60,"mode":"delta","images":{"8":"cafebabe"}}"""
            f1.incomingChannel.send(Frame.Binary(true, metaDelta.toByteArray(StandardCharsets.UTF_8)))
            runCurrent()

            // sendResume includes lastSeq, sessionEpoch, cachedImages
            syncedClient.sendPause()
            syncedClient.sendResume()
            runCurrent()
            val resumeFrame =
                f1.sentFrames
                    .last()
                    .readBytes()
                    .decodeToString()
            assertTrue(resumeFrame.startsWith(ClientCommand.RESUME))
            val resumeObj = Json.parseToJsonElement(resumeFrame.substring(1)).jsonObject
            assertEquals(60L, resumeObj["lastSeq"]?.jsonPrimitive?.longOrNull)
            assertEquals("ep-1", resumeObj["sessionEpoch"]?.jsonPrimitive?.content)
            val resumeImages = resumeObj["cachedImages"]?.jsonObject
            assertEquals("deadbeef", resumeImages?.get("7")?.jsonPrimitive?.content)
            assertEquals("cafebabe", resumeImages?.get("8")?.jsonPrimitive?.content)

            // Drop first session -> reconnect handshake includes sync metadata
            f1.incomingChannel.close()
            runCurrent()
            advanceTimeBy(1_000L)
            runCurrent()

            val reconnectHandshake = f2.sentFrames[0].readBytes().decodeToString()
            val handshakeObj = Json.parseToJsonElement(reconnectHandshake).jsonObject
            assertEquals(60L, handshakeObj["lastSeq"]?.jsonPrimitive?.longOrNull)
            assertEquals("ep-1", handshakeObj["sessionEpoch"]?.jsonPrimitive?.content)
            val cachedObj = handshakeObj["cachedImages"]?.jsonObject
            assertEquals("deadbeef", cachedObj?.get("7")?.jsonPrimitive?.content)
            assertEquals("cafebabe", cachedObj?.get("8")?.jsonPrimitive?.content)

            // resetSyncState clears seq, epoch, and images
            syncedClient.resetSyncState()
            syncedClient.sendResume()
            runCurrent()
            assertEquals(
                ClientCommand.RESUME,
                f2.sentFrames
                    .last()
                    .readBytes()
                    .decodeToString(),
            )

            // Verify cachedImagesProvider overrides syncedImages when supplied
            val (s3, f3) = createFakeSession(backgroundScope)
            val customCachedImages = mapOf(99 to "0123456789abcdef")
            val providerClient =
                WorkspaceClient(
                    workspaceId = "ws1",
                    proxyHostUrl = "wss://example.com",
                    coroutineScope = backgroundScope,
                    sessionOpener = { s3 },
                    backoffJitterProvider = { 0.0 },
                    cachedImagesProvider = { customCachedImages },
                )
            providerClient.connect()
            runCurrent()
            val providerObj = Json.parseToJsonElement(f3.sentFrames[0].readBytes().decodeToString()).jsonObject
            assertEquals(
                "0123456789abcdef",
                providerObj["cachedImages"]
                    ?.jsonObject
                    ?.get("99")
                    ?.jsonPrimitive
                    ?.content,
            )
            assertNull(providerObj["lastSeq"])

            providerClient.disconnect()
            syncedClient.disconnect()
            outputJob.cancel()
            runCurrent()
        }

    @Test
    fun testCreateDefaultHttpClientSendsPerMessageDeflateHeader() =
        runBlocking {
            val capturedHeaders = mutableListOf<String>()
            val serverReady = CompletableDeferred<Int>()
            val serverDone = CompletableDeferred<Unit>()

            val serverThread =
                thread(isDaemon = true) {
                    try {
                        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { serverSocket ->
                            serverSocket.soTimeout = 5_000
                            serverReady.complete(serverSocket.localPort)
                            serverSocket.accept().use { socket ->
                                socket.soTimeout = 5_000
                                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                                var wsKey: String? = null
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    capturedHeaders.add(line)
                                    if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) {
                                        wsKey = line.substringAfter(":").trim()
                                    }
                                }
                                if (wsKey != null) {
                                    val acceptSeed = wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
                                    val sha1 =
                                        MessageDigest
                                            .getInstance("SHA-1")
                                            .digest(acceptSeed.toByteArray(StandardCharsets.UTF_8))
                                    val accept = Base64.getEncoder().encodeToString(sha1)
                                    val response =
                                        "HTTP/1.1 101 Switching Protocols\r\n" +
                                            "Upgrade: websocket\r\n" +
                                            "Connection: Upgrade\r\n" +
                                            "Sec-WebSocket-Accept: $accept\r\n" +
                                            "\r\n"
                                    val out = socket.getOutputStream()
                                    out.write(response.toByteArray(StandardCharsets.US_ASCII))
                                    out.flush()
                                }
                            }
                        }
                        serverDone.complete(Unit)
                    } catch (t: Throwable) {
                        serverReady.completeExceptionally(t)
                        serverDone.completeExceptionally(t)
                    }
                }

            val port = serverReady.await()
            val httpClient = WorkspaceClient.createDefaultHttpClient()
            try {
                try {
                    val session =
                        httpClient.webSocketSession("ws://127.0.0.1:$port/ws?arg=test&arg=agy&sync=1") {
                            header("Sec-WebSocket-Protocol", "tty")
                        }
                    session.close()
                } catch (_: Throwable) {
                    // Socket closes immediately after 101 handshake
                }
                serverDone.await()
            } finally {
                httpClient.close()
                serverThread.join(2_000)
            }

            assertFalse("Expected HTTP request headers from OkHttp", capturedHeaders.isEmpty())
            val extensionHeader =
                capturedHeaders.firstOrNull {
                    it.startsWith("Sec-WebSocket-Extensions:", ignoreCase = true)
                }
            assertNotNull("Expected Sec-WebSocket-Extensions header", extensionHeader)
            assertTrue(
                "Expected permessage-deflate in '$extensionHeader'",
                extensionHeader!!.contains("permessage-deflate", ignoreCase = true),
            )
        }
}
