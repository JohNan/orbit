package com.johnan.orbit.network

import com.johnan.orbit.ui.AgentState
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class WorkspaceDiscoveryAndRestartTest {
    @Test
    fun testParseWorkspaceDiscoveryJsonWithSessions() {
        val payload =
            """
            {
              "workspaces": ["repo-a", "repo-b"],
              "sessions": [
                {
                  "id": "repo-a",
                  "running": true,
                  "agentState": "waiting",
                  "waitingConfirmation": true,
                  "unreadAttention": true,
                  "attachedClients": 0,
                  "lastActivityEpochMs": 1700000000000
                },
                {
                  "id": "repo-b",
                  "running": false,
                  "agentState": null,
                  "waitingConfirmation": false,
                  "unreadAttention": false,
                  "attachedClients": 1,
                  "lastActivityEpochMs": 1700000000500
                }
              ]
            }
            """.trimIndent()

        val result = WorkspaceClient.parseWorkspaceDiscoveryJson(payload)
        assertEquals(listOf("repo-a", "repo-b"), result.workspaces)
        assertEquals(2, result.sessions.size)

        val repoA = result.sessions["repo-a"]
        assertEquals(
            RemoteSessionStatus(
                id = "repo-a",
                running = true,
                agentState = "waiting",
                waitingConfirmation = true,
                unreadAttention = true,
                attachedClients = 0,
                lastActivityEpochMs = 1700000000000L,
            ),
            repoA,
        )

        val repoB = result.sessions["repo-b"]
        assertEquals(
            RemoteSessionStatus(
                id = "repo-b",
                running = false,
                agentState = null,
                waitingConfirmation = false,
                unreadAttention = false,
                attachedClients = 1,
                lastActivityEpochMs = 1700000000500L,
            ),
            repoB,
        )
    }

    @Test
    fun testParseWorkspaceDiscoveryJsonBackwardCompatibility() {
        val arrayResult = WorkspaceClient.parseWorkspaceDiscoveryJson("""["ws-1", "ws-2"]""")
        assertEquals(listOf("ws-1", "ws-2"), arrayResult.workspaces)
        assertTrue(arrayResult.sessions.isEmpty())

        val dirsResult = WorkspaceClient.parseWorkspaceDiscoveryJson("""{"directories": ["dir-a", "dir-b"]}""")
        assertEquals(listOf("dir-a", "dir-b"), dirsResult.workspaces)
        assertTrue(dirsResult.sessions.isEmpty())

        assertEquals(listOf("ws-1", "ws-2"), WorkspaceClient.parseWorkspacesJson("""["ws-1", "ws-2"]"""))
        assertTrue(WorkspaceClient.parseWorkspaceDiscoveryJson("").workspaces.isEmpty())
        assertTrue(WorkspaceClient.parseWorkspaceDiscoveryJson("invalid").workspaces.isEmpty())
    }

    @Test
    fun testParseSessionRestartEndpoint() {
        val e1 = WorkspaceClient.parseSessionRestartEndpoint("ws://10.0.2.2:7681", "my-ws")
        assertEquals("http://10.0.2.2:7681/api/sessions/my-ws/restart", e1.fullApiUrl)
        assertNull(e1.user)
        assertNull(e1.pass)

        val e2 = WorkspaceClient.parseSessionRestartEndpoint("wss://alice:secret@orbit.example.com/proxy/ws", "my repo")
        assertEquals("https://orbit.example.com/proxy/api/sessions/my%20repo/restart", e2.fullApiUrl)
        assertEquals("alice", e2.user)
        assertEquals("secret", e2.pass)

        val e3 = WorkspaceClient.parseSessionRestartEndpoint("http://localhost:8080/api/workspaces", "ws/sub")
        assertEquals("http://localhost:8080/api/sessions/ws%2Fsub/restart", e3.fullApiUrl)
    }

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
                                """{"workspaces": ["ws-1"], "sessions": [{"id": "ws-1", "running": true, "agentState": "thinking"}]}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }

            val client = HttpClient(mockEngine)
            val discovery =
                WorkspaceClient.fetchWorkspaceDiscovery(
                    baseUrl = "http://10.0.2.2:7681",
                    user = "alice",
                    pass = "pw",
                    client = client,
                )
            assertEquals(listOf("ws-1"), discovery.workspaces)
            assertEquals("thinking", discovery.sessions["ws-1"]?.agentState)
            assertEquals(true, discovery.sessions["ws-1"]?.running)

            val restarted =
                WorkspaceClient.restartSession(
                    baseUrl = "http://10.0.2.2:7681",
                    workspaceId = "ws-1",
                    user = "alice",
                    pass = "pw",
                    client = client,
                )
            assertTrue(restarted)
            assertEquals(HttpMethod.Post, capturedMethod)
            assertEquals("http://10.0.2.2:7681/api/sessions/ws-1/restart", capturedUrl)
            val expectedAuth =
                "Basic " + Base64.getEncoder().encodeToString("alice:pw".toByteArray(StandardCharsets.UTF_8))
            assertEquals(expectedAuth, capturedAuth)
        }

    @Test
    fun testRestartSessionReturnsFalseOnFailure() =
        runTest {
            val mockEngine =
                MockEngine {
                    respond(content = "Error", status = HttpStatusCode.InternalServerError)
                }
            val client = HttpClient(mockEngine)
            val result = WorkspaceClient.restartSession("http://10.0.2.2:7681", "ws-1", client = client)
            assertFalse(result)
        }

    @Test
    fun testAgentStateFromToken() {
        assertEquals(AgentState.IDLE, AgentState.fromToken("idle"))
        assertEquals(AgentState.IDLE, AgentState.fromToken("ready"))
        assertEquals(AgentState.THINKING, AgentState.fromToken("thinking"))
        assertEquals(AgentState.WORKING, AgentState.fromToken("working"))
        assertEquals(AgentState.WORKING, AgentState.fromToken("RUNNING"))
        assertEquals(AgentState.TOOL_USE, AgentState.fromToken("tool_use"))
        assertEquals(AgentState.TOOL_USE, AgentState.fromToken("tool"))
        assertEquals(AgentState.REVIEWING, AgentState.fromToken("reviewing"))
        assertEquals(AgentState.WAITING, AgentState.fromToken("  Waiting  "))
        assertEquals(AgentState.WAITING, AgentState.fromToken("blocked"))
        assertEquals(AgentState.STARTING, AgentState.fromToken("starting"))
        assertEquals(AgentState.STARTING, AgentState.fromToken("initializing"))
        assertEquals(AgentState.STARTING, AgentState.fromToken("authenticating"))
        assertEquals(AgentState.ERROR, AgentState.fromToken("error"))

        assertNull(AgentState.fromToken(null))
        assertNull(AgentState.fromToken(""))
        assertNull(AgentState.fromToken("   "))
        assertNull(AgentState.fromToken("unknown"))
    }
}
