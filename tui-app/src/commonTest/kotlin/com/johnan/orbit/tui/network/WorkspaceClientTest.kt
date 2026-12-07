package com.johnan.orbit.tui.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceClientTest {
    @Test
    fun testBackoffConstants() {
        assertEquals(1_000L, WorkspaceClient.INITIAL_BACKOFF_MS)
        assertEquals(15_000L, WorkspaceClient.MAX_BACKOFF_MS)
        assertEquals(2.0, WorkspaceClient.BACKOFF_MULTIPLIER, 0.001)
    }

    @Test
    fun testAutoReconnectProgressionAndMaxBackoff() =
        runTest {
            val client =
                WorkspaceClient(
                    workspaceId = "test-ws",
                    proxyHostUrl = "ws://localhost:9999",
                    coroutineScope = backgroundScope,
                    sessionOpener = { throw Exception("Connection refused") },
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
                    sessionOpener = { throw Exception("Connection refused") },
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
                    sessionOpener = { throw Exception("Connection refused") },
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
    fun testParseEndpointDefaultAndCliType() {
        val endpointDefault = WorkspaceClient.parseEndpoint("http://localhost:7681", "my-repo")
        assertEquals("ws://localhost:7681/ws?arg=my-repo&arg=agy", endpointDefault.fullWebSocketUrl)

        val endpointAgy = WorkspaceClient.parseEndpoint("https://orbit.dev:8443", "project-x", "agy")
        assertEquals("wss://orbit.dev:8443/ws?arg=project-x&arg=agy", endpointAgy.fullWebSocketUrl)
    }

    @Test
    fun testParseEndpointWithAuth() {
        val endpoint = WorkspaceClient.parseEndpoint("ws://alice:secret123@192.168.1.50:7681/path", "ws-1")
        assertEquals("ws://192.168.1.50:7681/path?arg=ws-1&arg=agy", endpoint.fullWebSocketUrl)
        assertEquals("alice", endpoint.user)
        assertEquals("secret123", endpoint.pass)
    }

    @Test
    fun testParseApiEndpoint() {
        val api1 = WorkspaceClient.parseApiEndpoint("ws://localhost:7681/ws")
        assertEquals("http://localhost:7681/api/workspaces", api1.fullApiUrl)

        val api2 = WorkspaceClient.parseApiEndpoint("wss://admin:pass@example.com:443")
        assertEquals("https://example.com:443/api/workspaces", api2.fullApiUrl)
        assertEquals("admin", api2.user)
        assertEquals("pass", api2.pass)
    }

    @Test
    fun testParseWorkspacesJsonFormats() {
        val jsonArray = """["repo1", "repo2", "repo3"]"""
        assertEquals(listOf("repo1", "repo2", "repo3"), WorkspaceClient.parseWorkspacesJson(jsonArray))

        val jsonObjectArray = """[{"name": "w1"}, {"name": "w2"}]"""
        assertEquals(listOf("w1", "w2"), WorkspaceClient.parseWorkspacesJson(jsonObjectArray))

        val jsonWrapped = """{"workspaces": ["alpha", "beta"]}"""
        assertEquals(listOf("alpha", "beta"), WorkspaceClient.parseWorkspacesJson(jsonWrapped))
    }

    @Test
    fun testUrlEncodeAndDecode() {
        val original = "user@domain.com/path?arg=1&test=true"
        val encoded = urlEncode(original)
        val decoded = urlDecode(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun testParseWorkspaceDiscoveryJsonWithSessions() {
        val payload =
            """
            {
              "workspaces": ["repo1", "repo2"],
              "sessions": [
                {
                  "id": "repo1",
                  "running": true,
                  "agentState": "waiting",
                  "waitingConfirmation": true,
                  "unreadAttention": true,
                  "attachedClients": 0,
                  "lastActivityEpochMs": 1700000000123
                },
                {
                  "id": "repo2",
                  "running": false,
                  "agentState": null
                }
              ]
            }
            """.trimIndent()

        val result = WorkspaceClient.parseWorkspaceDiscoveryJson(payload)
        assertEquals(listOf("repo1", "repo2"), result.workspaces)
        assertEquals(2, result.sessions.size)
        assertEquals(
            RemoteSessionStatus(
                id = "repo1",
                running = true,
                agentState = "waiting",
                waitingConfirmation = true,
                unreadAttention = true,
                attachedClients = 0,
                lastActivityEpochMs = 1700000000123L,
            ),
            result.sessions["repo1"],
        )
        val repo2 = result.sessions["repo2"]
        assertEquals(false, repo2?.running)
        assertNull(repo2?.agentState)
        assertEquals(listOf("repo1", "repo2"), WorkspaceClient.parseWorkspacesJson(payload))
    }

    @Test
    fun testParseSessionRestartEndpoint() {
        val e1 = WorkspaceClient.parseSessionRestartEndpoint("ws://localhost:7681/ws", "my-ws")
        assertEquals("http://localhost:7681/api/sessions/my-ws/restart", e1.fullApiUrl)
        assertNull(e1.user)

        val e2 = WorkspaceClient.parseSessionRestartEndpoint("wss://alice:pass@orbit.dev/proxy", "ws 1")
        assertEquals("https://orbit.dev/proxy/api/sessions/ws%201/restart", e2.fullApiUrl)
        assertEquals("alice", e2.user)
        assertEquals("pass", e2.pass)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun testFetchWorkspaceDiscoveryAndRestartSessionWithMockEngine() =
        runTest {
            var capturedMethod: HttpMethod? = null
            var capturedUrl: String? = null
            var capturedAuth: String? = null

            val mockEngine =
                MockEngine { request ->
                    capturedMethod = request.method
                    capturedUrl = request.url.toString()
                    capturedAuth = request.headers["Authorization"]
                    if (request.url.encodedPath.endsWith("/restart")) {
                        respond(
                            content = """{"restarted": true}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        respond(
                            content =
                                """{"workspaces": ["ws-1"], "sessions": [{"id": "ws-1", "running": true, "agentState": "working"}]}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }

            val client = HttpClient(mockEngine)
            val discovery =
                WorkspaceClient.fetchWorkspaceDiscovery(
                    baseUrl = "http://localhost:7681",
                    user = "alice",
                    pass = "secret",
                    client = client,
                )
            assertEquals(listOf("ws-1"), discovery.workspaces)
            assertEquals("working", discovery.sessions["ws-1"]?.agentState)

            val restarted =
                WorkspaceClient.restartSession(
                    baseUrl = "http://localhost:7681",
                    workspaceId = "ws-1",
                    user = "alice",
                    pass = "secret",
                    client = client,
                )
            assertTrue(restarted)
            assertEquals(HttpMethod.Post, capturedMethod)
            assertEquals("http://localhost:7681/api/sessions/ws-1/restart", capturedUrl)
            assertEquals("Basic " + Base64.encode("alice:secret".encodeToByteArray()), capturedAuth)

            val failEngine = MockEngine { respond(content = "Err", status = HttpStatusCode.InternalServerError) }
            assertFalse(WorkspaceClient.restartSession("http://localhost:7681", "ws-1", client = HttpClient(failEngine)))
        }
}
