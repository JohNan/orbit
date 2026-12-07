package com.johnan.orbit.server.http

import com.johnan.orbit.server.ServerConfig
import com.johnan.orbit.server.protocol.TtyProtocol
import com.johnan.orbit.server.pty.PtyProcess
import com.johnan.orbit.server.pty.PtySpawnSpec
import com.johnan.orbit.server.session.SessionRegistry
import com.johnan.orbit.server.workspace.AgyProjectConfig
import com.johnan.orbit.server.workspace.WorkspaceResolver
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.testing.testApplication
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketDeflateExtension
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets

private class HttpTestPtyProcess(
    override val pid: Int,
) : PtyProcess {
    private val outputChannel = Channel<ByteArray>(Channel.UNLIMITED)

    override suspend fun readOutput(
        buffer: ByteArray,
        timeoutMs: Int,
    ): Int {
        val chunk =
            withTimeoutOrNull(timeoutMs.toLong()) {
                outputChannel.receiveCatching().getOrNull()
            }
        if (chunk == null) {
            return if (outputChannel.isClosedForReceive) -1 else 0
        }
        val n = minOf(chunk.size, buffer.size)
        chunk.copyInto(buffer, 0, 0, n)
        return n
    }

    override suspend fun writeInput(data: ByteArray): Boolean {
        val text = data.decodeToString()
        if (text.contains("ping")) {
            val repeatSuffix = if (text.contains("large")) "A".repeat(512) else ""
            outputChannel.trySend("\u001B]2;⚙ working | demo\u0007pong:$text$repeatSuffix".encodeToByteArray())
        }
        return true
    }

    fun emitExternalOutput(text: String) {
        outputChannel.trySend(text.encodeToByteArray())
    }

    override fun resize(
        cols: Int,
        rows: Int,
        xpixel: Int,
        ypixel: Int,
    ): Boolean = true

    override fun pollExitCode(): Int? = null

    override fun readCurrentWorkingDirectory(): String? = null

    override suspend fun terminate(graceMs: Long): Int {
        outputChannel.close()
        return 0
    }

    override fun close() {
        outputChannel.close()
    }
}

class OrbitHttpServerTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun primaryModuleServesRestWebSocketTtyAndLogSizeLimits() {
        val tempRoot = Files.createTempDirectory("orbit-http-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        val personaDir = File(tempRoot, "persona").apply { mkdirs() }
        File(workspaceDir, "alpha").mkdirs()
        File(workspaceDir, "beta").mkdirs()
        File(workspaceDir, ".hidden").mkdirs()

        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                geminiApiKey = "test-api-key",
                addDirs = listOf(personaDir.absolutePath),
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        var nextPid = 1000
        val spawnedSpecs = Collections.synchronizedList(mutableListOf<PtySpawnSpec>())
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { spec ->
                    spawnedSpecs.add(spec)
                    HttpTestPtyProcess(nextPid++)
                },
            )
        val loggedMessages = mutableListOf<String>()

        try {
            testApplication {
                application {
                    configureOrbitModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                        onLog = { loggedMessages.add(it) },
                    )
                }

                val client =
                    createClient {
                        install(ClientWebSockets)
                    }

                val preflight = client.options("/api/workspaces")
                assertEquals(HttpStatusCode.NoContent, preflight.status)
                assertEquals("*", preflight.headers[HttpHeaders.AccessControlAllowOrigin])

                val health = client.get("/healthz")
                assertEquals(HttpStatusCode.OK, health.status)
                val initialHealth = json.decodeFromString<HealthResponse>(health.bodyAsText())
                assertTrue(initialHealth.ok)
                assertEquals(0, initialHealth.sessions)

                val agentStatus = client.get("/api/agent-status")
                assertEquals(HttpStatusCode.OK, agentStatus.status)
                assertTrue(json.decodeFromString<AgentStatusResponse>(agentStatus.bodyAsText()).agyAuth)

                val wsResp = client.get("/api/workspaces")
                assertEquals(HttpStatusCode.OK, wsResp.status)
                val wsPayload = json.decodeFromString<WorkspacesResponse>(wsResp.bodyAsText())
                assertEquals(listOf("alpha", "beta"), wsPayload.workspaces)

                val smallLog = client.post("/api/log") { setBody("client-log-entry") }
                assertEquals(HttpStatusCode.OK, smallLog.status)
                assertEquals(listOf("client-log-entry"), loggedMessages)

                val oversizedPayload = "x".repeat(config.maxLogPayloadBytes + 1)
                val tooLargeLog = client.post("/api/log") { setBody(oversizedPayload) }
                assertEquals(HttpStatusCode.PayloadTooLarge, tooLargeLog.status)

                val missingRestart = client.post("/api/sessions/nonexistent/restart")
                assertEquals(HttpStatusCode.NotFound, missingRestart.status)

                val missingDelete = client.delete("/api/sessions/nonexistent")
                assertEquals(HttpStatusCode.NotFound, missingDelete.status)

                // WebSocket with tty subprotocol
                client.webSocket(
                    urlString = "/ws?arg=alpha&arg=agy",
                    request = {
                        header(HttpHeaders.SecWebSocketProtocol, "tty")
                    },
                ) {
                    send(Frame.Binary(true, """{"columns":100,"rows":32}""".encodeToByteArray()))
                    send(Frame.Binary(true, """1{"columns":110,"rows":36}""".encodeToByteArray()))
                    send(Frame.Binary(true, "0ping".encodeToByteArray()))

                    var sawPong = false
                    var sawTitle = false
                    withTimeout(5_000L) {
                        while (!sawPong || !sawTitle) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    if (bytes.decodeToString(1, bytes.size).contains("pong:ping")) {
                                        sawPong = true
                                    }
                                } else if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_SET_WINDOW_TITLE) {
                                    if (bytes.decodeToString(1, bytes.size).contains("working")) {
                                        sawTitle = true
                                    }
                                }
                            }
                        }
                    }
                    assertTrue(sawPong)
                    assertTrue(sawTitle)
                }

                val healthAfterWs = json.decodeFromString<HealthResponse>(client.get("/healthz").bodyAsText())
                assertTrue(healthAfterWs.ok)
                assertEquals(1, healthAfterWs.sessions)

                val projectFiles =
                    File(homeDir, ".gemini/config/projects")
                        .listFiles()
                        ?.filter { it.isFile && it.name.endsWith(".json") }
                        .orEmpty()
                assertEquals(1, projectFiles.size)
                val project = json.decodeFromString<AgyProjectConfig>(projectFiles.single().readText())
                assertTrue(project.id.isNotBlank())
                assertEquals("${project.id}.json", projectFiles.single().name)
                assertEquals("alpha", project.name)
                assertEquals(
                    listOf("file://${File(workspaceDir, "alpha").absolutePath}"),
                    project.projectResources.resources.map { it.folderUri },
                )
                assertEquals(
                    listOf("--project", project.id, "--add-dir", personaDir.absolutePath, "--continue"),
                    spawnedSpecs.first().args,
                )

                // Session listing, discovery array parity, restart, and delete
                val sessions = json.decodeFromString<SessionsResponse>(client.get("/api/sessions").bodyAsText())
                assertEquals(1, sessions.sessions.size)
                assertEquals("alpha", sessions.sessions[0].id)

                val discoveryAfterWs =
                    json.decodeFromString<WorkspacesResponse>(client.get("/api/workspaces").bodyAsText())
                val alphaSession = discoveryAfterWs.sessions.firstOrNull { it.id == "alpha" }
                assertTrue(alphaSession != null)
                assertTrue(alphaSession.running)
                assertEquals("working", alphaSession.agentState)
                assertTrue(alphaSession.lastActivityEpochMs > 0)

                val restartResp = client.post("/api/sessions/alpha/restart")
                assertEquals(HttpStatusCode.OK, restartResp.status)

                val deleteResp = client.delete("/api/sessions/alpha")
                assertEquals(HttpStatusCode.OK, deleteResp.status)

                val healthAfterDelete = json.decodeFromString<HealthResponse>(client.get("/healthz").bodyAsText())
                assertTrue(healthAfterDelete.ok)
                assertEquals(0, healthAfterDelete.sessions)

                // Fallback WebSocket route without Sec-WebSocket-Protocol header
                client.webSocket(urlString = "/ws?arg=beta") {
                    send(Frame.Binary(true, """{"columns":90,"rows":28}""".encodeToByteArray()))
                    send(Frame.Binary(true, "0ping".encodeToByteArray()))
                    var sawPong = false
                    withTimeout(5_000L) {
                        while (!sawPong) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    if (bytes.decodeToString(1, bytes.size).contains("pong:ping")) {
                                        sawPong = true
                                    }
                                }
                            }
                        }
                    }
                    assertTrue(sawPong)
                }
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun compatModuleMirrorsLegacyEndpoints() {
        val tempRoot = Files.createTempDirectory("orbit-compat-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        File(workspaceDir, "gamma").mkdirs()

        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { HttpTestPtyProcess(2000) },
            )

        try {
            testApplication {
                application {
                    configureCompatApiModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }
                val client = createClient { }

                val rootResp = json.decodeFromString<WorkspacesResponse>(client.get("/").bodyAsText())
                assertEquals(listOf("gamma"), rootResp.workspaces)

                val wsResp = json.decodeFromString<WorkspacesResponse>(client.get("/workspaces").bodyAsText())
                assertEquals(listOf("gamma"), wsResp.workspaces)

                assertEquals(HttpStatusCode.OK, client.get("/sessions").status)
                assertEquals(HttpStatusCode.OK, client.get("/agent-status").status)
                assertEquals(HttpStatusCode.OK, client.get("/healthz").status)
                assertEquals(HttpStatusCode.OK, client.post("/log") { setBody("ok") }.status)
                assertEquals(HttpStatusCode.NotFound, client.post("/sessions/missing/restart").status)

                kotlinx.coroutines.runBlocking {
                    registry.getOrCreate("gamma")
                }
                assertEquals(HttpStatusCode.OK, client.post("/sessions/gamma/restart").status)
                assertEquals(HttpStatusCode.OK, client.delete("/sessions/gamma").status)
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun rejectsOversizedWebSocketFramesAndParsesMaxWsFrameEnv() {
        assertEquals(ServerConfig.DEFAULT_MAX_WS_FRAME_BYTES, ServerConfig.fromEnv { null }.maxWsFrameBytes)
        assertEquals(
            1_048_576L,
            ServerConfig.fromEnv { key -> if (key == "ORBIT_MAX_WS_FRAME_BYTES") "1048576" else null }.maxWsFrameBytes,
        )
        assertEquals(
            ServerConfig.DEFAULT_MAX_WS_FRAME_BYTES,
            ServerConfig.fromEnv { key -> if (key == "ORBIT_MAX_WS_FRAME_BYTES") "1024" else null }.maxWsFrameBytes,
        )

        val tempRoot = Files.createTempDirectory("orbit-maxframe-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        File(workspaceDir, "alpha").mkdirs()

        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                maxWsFrameBytes = ServerConfig.MIN_WS_FRAME_BYTES,
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { HttpTestPtyProcess(3000) },
            )

        try {
            testApplication {
                application {
                    configureOrbitModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }
                val client =
                    createClient {
                        install(ClientWebSockets)
                    }

                client.webSocket(urlString = "/ws?arg=alpha") {
                    val oversized = ByteArray(ServerConfig.MIN_WS_FRAME_BYTES.toInt() + 1024) { 'a'.code.toByte() }
                    oversized[0] = TtyProtocol.CLIENT_INPUT
                    send(Frame.Binary(true, oversized))

                    val reason =
                        withTimeout(5_000L) {
                            closeReason.await()
                        }
                    assertEquals(CloseReason.Codes.TOO_BIG.code, reason?.code)
                }

                // Server remains healthy for subsequent normal connections
                client.webSocket(urlString = "/ws?arg=alpha") {
                    send(Frame.Binary(true, "0ping".encodeToByteArray()))
                    var sawPong = false
                    withTimeout(5_000L) {
                        while (!sawPong) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    if (bytes.decodeToString(1, bytes.size).contains("pong:ping")) {
                                        sawPong = true
                                    }
                                }
                            }
                        }
                    }
                    assertTrue(sawPong)
                }
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun constantTimeEqualsAndHeaderAuthValidationHandleBearerBasicAndMalformed() {
        assertTrue(constantTimeEquals("secret-token", "secret-token"))
        assertFalse(constantTimeEquals("secret-token", "secret-tokem"))
        assertFalse(constantTimeEquals("short", "much-longer-token"))

        assertTrue(isAuthorizedHeader("Bearer secret-token", "secret-token"))
        assertTrue(isAuthorizedHeader("bearer   secret-token  ", "secret-token"))
        assertFalse(isAuthorizedHeader("Bearer wrong-token", "secret-token"))
        assertFalse(isAuthorizedHeader("Bearer   ", "secret-token"))

        val userPass = Base64.encode("orbit:secret-token".encodeToByteArray())
        val emptyUserPass = Base64.encode(":secret-token".encodeToByteArray())
        val wrongPass = Base64.encode("orbit:wrong".encodeToByteArray())
        val noColon = Base64.encode("secret-token".encodeToByteArray())

        assertTrue(isAuthorizedHeader("Basic $userPass", "secret-token"))
        assertTrue(isAuthorizedHeader("basic $emptyUserPass", "secret-token"))
        assertFalse(isAuthorizedHeader("Basic $wrongPass", "secret-token"))
        assertFalse(isAuthorizedHeader("Basic $noColon", "secret-token"))
        assertFalse(isAuthorizedHeader("Basic !!!not-base64!!!", "secret-token"))
        assertFalse(isAuthorizedHeader("Basic ", "secret-token"))
        assertFalse(isAuthorizedHeader(null, "secret-token"))
        assertFalse(isAuthorizedHeader("Digest something", "secret-token"))
    }

    @Test
    fun corsPolicyFailsClosedOnMalformedNonBlankAllowlist() {
        val spaceSeparated = CorsPolicy.parse("https://a.example.com https://b.example.com")
        assertFalse(spaceSeparated.allowAll)
        assertFalse(spaceSeparated.isAllowed("https://a.example.com"))

        val commasOnly = CorsPolicy.parse(",")
        assertFalse(commasOnly.allowAll)
        assertFalse(commasOnly.isAllowed("https://a.example.com"))

        val wildcard = CorsPolicy.parse("*")
        assertTrue(wildcard.allowAll)
        assertTrue(wildcard.isAllowed("https://a.example.com"))

        val blank = CorsPolicy.parse("   ")
        assertTrue(blank.allowAll)
        assertTrue(blank.isAllowed("https://a.example.com"))

        val wildcardMixed = CorsPolicy.parse("https://a.example.com, *")
        assertTrue(wildcardMixed.allowAll)
        assertTrue(wildcardMixed.isAllowed("https://anything.example.com"))
    }

    @Test
    fun primaryModuleEnforcesAuthTokenWhileExemptingHealthzAndPreflight() {
        val tempRoot = Files.createTempDirectory("orbit-auth-primary-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        File(workspaceDir, "alpha").mkdirs()

        val secret = "orbit-secret-123"
        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                authToken = secret,
                corsOrigin = "https://orbit.example.com",
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { HttpTestPtyProcess(4000) },
            )

        try {
            testApplication {
                application {
                    configureOrbitModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }
                val client =
                    createClient {
                        install(ClientWebSockets)
                    }

                // Health and OPTIONS preflight remain unauthenticated
                assertEquals(HttpStatusCode.OK, client.get("/healthz").status)
                val preflight =
                    client.options("/api/workspaces") {
                        header(HttpHeaders.Origin, "https://orbit.example.com")
                    }
                assertEquals(HttpStatusCode.NoContent, preflight.status)
                assertEquals(
                    "https://orbit.example.com",
                    preflight.headers[HttpHeaders.AccessControlAllowOrigin],
                )

                // Missing / invalid credentials return 401 + WWW-Authenticate + CORS headers on allowed origin
                val unauthWorkspaces =
                    client.get("/api/workspaces") {
                        header(HttpHeaders.Origin, "https://orbit.example.com")
                    }
                assertEquals(HttpStatusCode.Unauthorized, unauthWorkspaces.status)
                assertEquals("""Bearer realm="orbit"""", unauthWorkspaces.headers[HttpHeaders.WWWAuthenticate])
                assertEquals(
                    "https://orbit.example.com",
                    unauthWorkspaces.headers[HttpHeaders.AccessControlAllowOrigin],
                )

                assertEquals(HttpStatusCode.Unauthorized, client.get("/api/sessions").status)
                assertEquals(HttpStatusCode.Unauthorized, client.get("/api/agent-status").status)
                assertEquals(HttpStatusCode.Unauthorized, client.post("/api/log") { setBody("x") }.status)
                assertEquals(
                    HttpStatusCode.Unauthorized,
                    client
                        .get("/api/workspaces") {
                            header(HttpHeaders.Authorization, "Bearer wrong")
                        }.status,
                )
                assertEquals(
                    HttpStatusCode.Unauthorized,
                    client
                        .get("/api/workspaces") {
                            header(HttpHeaders.Authorization, "Basic !!!bad!!!")
                        }.status,
                )

                // Unauthenticated WebSocket and ?token= query param without header are rejected and do not spawn sessions
                val unauthWsGet = client.get("/ws?arg=alpha")
                assertEquals(HttpStatusCode.Unauthorized, unauthWsGet.status)

                val unauthWsAttempt =
                    runCatching {
                        client.webSocket(urlString = "/ws?arg=alpha") { }
                    }
                assertTrue(unauthWsAttempt.isFailure)

                val queryTokenWsAttempt =
                    runCatching {
                        client.webSocket(urlString = "/ws?arg=alpha&token=$secret") { }
                    }
                assertTrue(queryTokenWsAttempt.isFailure)

                val healthBeforeAuthWs = json.decodeFromString<HealthResponse>(client.get("/healthz").bodyAsText())
                assertEquals(0, healthBeforeAuthWs.sessions)

                // Valid Bearer succeeds on REST and /ws
                val bearerResp =
                    client.get("/api/workspaces") {
                        header(HttpHeaders.Authorization, "Bearer $secret")
                    }
                assertEquals(HttpStatusCode.OK, bearerResp.status)

                client.webSocket(
                    urlString = "/ws?arg=alpha",
                    request = {
                        header(HttpHeaders.Authorization, "Bearer $secret")
                    },
                ) {
                    send(Frame.Binary(true, "0ping".encodeToByteArray()))
                    var sawPong = false
                    withTimeout(5_000L) {
                        while (!sawPong) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    if (bytes.decodeToString(1, bytes.size).contains("pong:ping")) {
                                        sawPong = true
                                    }
                                }
                            }
                        }
                    }
                    assertTrue(sawPong)
                }

                // Valid Basic auth succeeds on REST and /ws
                val basicHeader = "Basic ${Base64.encode("orbit:$secret".encodeToByteArray())}"
                val basicSessionsResp =
                    client.get("/api/sessions") {
                        header(HttpHeaders.Authorization, basicHeader)
                    }
                assertEquals(HttpStatusCode.OK, basicSessionsResp.status)

                val basicEmptyUserHeader = "Basic ${Base64.encode(":$secret".encodeToByteArray())}"
                client.webSocket(
                    urlString = "/ws?arg=alpha",
                    request = {
                        header(HttpHeaders.Authorization, basicEmptyUserHeader)
                    },
                ) {
                    send(Frame.Binary(true, "0ping".encodeToByteArray()))
                }
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun compatModuleEnforcesAuthTokenAndCorsAllowlist() {
        val tempRoot = Files.createTempDirectory("orbit-auth-compat-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        File(workspaceDir, "gamma").mkdirs()

        val secret = "compat-secret"
        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                authToken = secret,
                corsOrigin = "https://orbit.example.com, https://staging.example.com/",
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { HttpTestPtyProcess(5000) },
            )

        try {
            testApplication {
                application {
                    configureCompatApiModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }
                val client = createClient { }

                assertEquals(HttpStatusCode.OK, client.get("/healthz").status)
                assertEquals(HttpStatusCode.NoContent, client.options("/workspaces").status)
                assertEquals(HttpStatusCode.Unauthorized, client.get("/workspaces").status)
                assertEquals(HttpStatusCode.Unauthorized, client.get("/sessions").status)

                val allowedResp =
                    client.get("/workspaces") {
                        header(HttpHeaders.Authorization, "Bearer $secret")
                        header(HttpHeaders.Origin, "https://staging.example.com")
                    }
                assertEquals(HttpStatusCode.OK, allowedResp.status)
                assertEquals(
                    "https://staging.example.com",
                    allowedResp.headers[HttpHeaders.AccessControlAllowOrigin],
                )
                assertEquals(HttpHeaders.Origin, allowedResp.headers[HttpHeaders.Vary])

                val disallowedResp =
                    client.get("/sessions") {
                        header(HttpHeaders.Authorization, "Bearer $secret")
                        header(HttpHeaders.Origin, "https://evil.example.com")
                    }
                assertEquals(HttpStatusCode.OK, disallowedResp.status)
                assertNull(disallowedResp.headers[HttpHeaders.AccessControlAllowOrigin])
                assertEquals(HttpHeaders.Origin, disallowedResp.headers[HttpHeaders.Vary])
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun primaryModuleEnforcesCorsOriginAllowlistOnHttpAndWebSocket() {
        val tempRoot = Files.createTempDirectory("orbit-cors-ws-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        File(workspaceDir, "alpha").mkdirs()

        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                corsOrigin = "https://orbit.example.com, https://staging.example.com/",
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { HttpTestPtyProcess(6000) },
            )

        try {
            testApplication {
                application {
                    configureOrbitModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }
                val client =
                    createClient {
                        install(ClientWebSockets)
                    }

                // Case-insensitive & trailing-slash normalized match reflects origin and sets Vary: Origin
                val allowedHttp =
                    client.get("/api/workspaces") {
                        header(HttpHeaders.Origin, "https://ORBIT.example.com")
                    }
                assertEquals(HttpStatusCode.OK, allowedHttp.status)
                assertEquals(
                    "https://ORBIT.example.com",
                    allowedHttp.headers[HttpHeaders.AccessControlAllowOrigin],
                )
                assertEquals(HttpHeaders.Origin, allowedHttp.headers[HttpHeaders.Vary])

                // Disallowed origin omits Access-Control-Allow-Origin while setting Vary: Origin
                val disallowedHttp =
                    client.get("/api/workspaces") {
                        header(HttpHeaders.Origin, "https://evil.example.com")
                    }
                assertEquals(HttpStatusCode.OK, disallowedHttp.status)
                assertNull(disallowedHttp.headers[HttpHeaders.AccessControlAllowOrigin])
                assertEquals(HttpHeaders.Origin, disallowedHttp.headers[HttpHeaders.Vary])

                // WebSocket upgrade from disallowed origin is rejected and does not spawn a session
                val disallowedWsAttempt =
                    runCatching {
                        client.webSocket(
                            urlString = "/ws?arg=alpha",
                            request = {
                                header(HttpHeaders.Origin, "https://evil.example.com")
                            },
                        ) { }
                    }
                assertTrue(disallowedWsAttempt.isFailure)
                val healthAfterEvil = json.decodeFromString<HealthResponse>(client.get("/healthz").bodyAsText())
                assertEquals(0, healthAfterEvil.sessions)

                // WebSocket upgrade with allowed origin succeeds
                client.webSocket(
                    urlString = "/ws?arg=alpha",
                    request = {
                        header(HttpHeaders.Origin, "https://staging.example.com")
                    },
                ) {
                    send(Frame.Binary(true, "0ping".encodeToByteArray()))
                    var sawPong = false
                    withTimeout(5_000L) {
                        while (!sawPong) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    if (bytes.decodeToString(1, bytes.size).contains("pong:ping")) {
                                        sawPong = true
                                    }
                                }
                            }
                        }
                    }
                    assertTrue(sawPong)
                }

                // Native WebSocket client without Origin header also succeeds
                client.webSocket(urlString = "/ws?arg=alpha") {
                    send(Frame.Binary(true, "0ping".encodeToByteArray()))
                }
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun primaryModuleInteroperatesWithKtorClientWebSocketDeflateExtension() {
        val tempRoot = Files.createTempDirectory("orbit-deflate-ws-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        File(workspaceDir, "alpha").mkdirs()

        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
                wsCompressionEnabled = true,
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { HttpTestPtyProcess(7000) },
            )

        try {
            testApplication {
                application {
                    configureOrbitModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }
                val client =
                    createClient {
                        install(ClientWebSockets) {
                            extensions {
                                install(WebSocketDeflateExtension) {
                                    compressIfBiggerThan(64)
                                }
                            }
                        }
                    }

                client.webSocket(urlString = "/ws?arg=alpha") {
                    val longPing = "ping-large-" + "x".repeat(256)
                    send(Frame.Binary(true, "0$longPing".encodeToByteArray()))
                    var sawLargePong = false
                    withTimeout(5_000L) {
                        while (!sawLargePong) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    val text = bytes.decodeToString(1, bytes.size)
                                    if (text.contains("pong:$longPing") && text.contains("A".repeat(128))) {
                                        sawLargePong = true
                                    }
                                }
                            }
                        }
                    }
                    assertTrue(sawLargePong)
                }
            }

            // Direct bidirectional RFC 7692 interop between Ktor WebSocketDeflateExtension and PermessageDeflateExtension
            val clientExt =
                WebSocketDeflateExtension.install {
                    compressIfBiggerThan(64)
                }
            val serverExt =
                PermessageDeflateExtension.install {
                    minCompressBytes = 64
                }
            val negotiated = serverExt.serverNegotiation(clientExt.protocols)
            assertEquals(1, negotiated.size)
            assertEquals("permessage-deflate", negotiated[0].name)
            assertTrue(clientExt.clientNegotiation(negotiated))

            val ansiPayload = ("0" + "\u001B[32mhello orbit terminal\u001B[0m\r\n".repeat(40)).encodeToByteArray()
            val serverOut = serverExt.processOutgoingFrame(Frame.Binary(true, ansiPayload))
            assertTrue(serverOut.rsv1)
            assertTrue(serverOut.data.size < ansiPayload.size / 3)
            val clientIn = clientExt.processIncomingFrame(serverOut)
            assertFalse(clientIn.rsv1)
            assertTrue(clientIn.data.contentEquals(ansiPayload))

            val clientPayload = ("0" + "client-input-repeat-".repeat(20)).encodeToByteArray()
            val clientOut = clientExt.processOutgoingFrame(Frame.Binary(true, clientPayload))
            assertTrue(clientOut.rsv1)
            val serverIn = serverExt.processIncomingFrame(clientOut)
            assertFalse(serverIn.rsv1)
            assertTrue(serverIn.data.contentEquals(clientPayload))

            // Real loopback CIO HTTP/1.1 Upgrade handshake verifying Sec-WebSocket-Extensions negotiation
            val freePort = ServerSocket(0).use { it.localPort }
            val cioServer =
                embeddedServer(CIO, port = freePort, host = "127.0.0.1") {
                    configureOrbitModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }.start(wait = false)
            try {
                Socket("127.0.0.1", freePort).use { socket ->
                    socket.soTimeout = 3_000
                    val upgradeRequest =
                        "GET /ws?arg=alpha HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$freePort\r\n" +
                            "Upgrade: websocket\r\n" +
                            "Connection: Upgrade\r\n" +
                            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
                            "Sec-WebSocket-Version: 13\r\n" +
                            "Sec-WebSocket-Protocol: tty\r\n" +
                            "Sec-WebSocket-Extensions: permessage-deflate; client_max_window_bits\r\n" +
                            "\r\n"
                    socket.getOutputStream().write(upgradeRequest.encodeToByteArray())
                    socket.getOutputStream().flush()

                    val reader = socket.getInputStream().bufferedReader()
                    val responseHeaders = mutableListOf<String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        responseHeaders.add(line)
                    }
                    assertTrue(responseHeaders.isNotEmpty(), "Expected HTTP upgrade response")
                    assertTrue(
                        responseHeaders[0].contains("101"),
                        "Expected HTTP 101 Switching Protocols, got: ${responseHeaders[0]}",
                    )
                    val extHeader =
                        responseHeaders.firstOrNull {
                            it.startsWith("Sec-WebSocket-Extensions:", ignoreCase = true)
                        }
                    assertTrue(extHeader != null, "Expected Sec-WebSocket-Extensions response header: $responseHeaders")
                    val lowerExt = extHeader.lowercase()
                    assertTrue(lowerExt.contains("permessage-deflate"))
                    assertTrue(lowerExt.contains("server_no_context_takeover"))
                    assertTrue(lowerExt.contains("client_no_context_takeover"))
                }
            } finally {
                cioServer.stop(100, 300)
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun primaryModuleSupportsDeferredSyncDeltaReplayAndStaleEpochFallback() {
        val tempRoot = Files.createTempDirectory("orbit-sync-ws-test").toFile()
        val workspaceDir = File(tempRoot, "workspace").apply { mkdirs() }
        val homeDir = File(tempRoot, "home").apply { mkdirs() }
        File(workspaceDir, "alpha").mkdirs()

        val config =
            ServerConfig(
                workspaceRoot = workspaceDir.absolutePath,
                homeDir = homeDir.absolutePath,
            )
        val resolver = WorkspaceResolver(config)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        var activeProcess: HttpTestPtyProcess? = null
        val registry =
            SessionRegistry(
                config = config,
                resolver = resolver,
                scope = scope,
                ptySpawner = { HttpTestPtyProcess(8000).also { activeProcess = it } },
            )

        try {
            testApplication {
                application {
                    configureOrbitModule(
                        config = config,
                        resolver = resolver,
                        registry = registry,
                    )
                }
                val client =
                    createClient {
                        install(ClientWebSockets)
                    }

                var savedEpoch = ""
                var lastSeenSeq = 0L

                client.webSocket(urlString = "/ws?arg=alpha&sync=1") {
                    send(Frame.Binary(true, """{"columns":90,"rows":30,"sync":true}""".encodeToByteArray()))
                    var metaMode: String? = null
                    withTimeout(5_000L) {
                        while (metaMode == null) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_SYNC_META) {
                                    val meta = TtyProtocol.decodeSyncMeta(bytes)
                                    if (meta != null) {
                                        metaMode = meta.mode
                                        savedEpoch = meta.epoch
                                        lastSeenSeq = meta.seq
                                    }
                                }
                            }
                        }
                    }
                    assertEquals("snapshot", metaMode)
                    assertTrue(savedEpoch.isNotBlank())

                    send(Frame.Binary(true, "0ping-one".encodeToByteArray()))
                    var sawSequencedPong = false
                    withTimeout(5_000L) {
                        while (!sawSequencedPong) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT_SEQ) {
                                    val decoded = TtyProtocol.decodeSequencedOutput(bytes)
                                    if (decoded != null) {
                                        lastSeenSeq = decoded.first
                                        if (decoded.second.decodeToString().contains("pong:ping-one")) {
                                            sawSequencedPong = true
                                        }
                                    }
                                }
                            }
                        }
                    }
                    assertTrue(sawSequencedPong)
                }

                // Emit output while zero WebSocket clients are attached
                activeProcess!!.emitExternalOutput("missed-while-away\r\n")
                kotlinx.coroutines.delay(150L)

                // Reconnect with lastSeq + matching epoch -> seamless delta replay without \x1bc reset
                client.webSocket(urlString = "/ws?arg=alpha&sync=1") {
                    val handshake =
                        """{"columns":90,"rows":30,"sync":true,"lastSeq":$lastSeenSeq,"sessionEpoch":"$savedEpoch"}"""
                    send(Frame.Binary(true, handshake.encodeToByteArray()))
                    var deltaMode: String? = null
                    var sawDeltaOutput = false
                    var sawReset = false
                    withTimeout(5_000L) {
                        while (deltaMode == null || !sawDeltaOutput) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_SYNC_META) {
                                    deltaMode = TtyProtocol.decodeSyncMeta(bytes)?.mode
                                } else if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT_SEQ) {
                                    val decoded = TtyProtocol.decodeSequencedOutput(bytes)
                                    val text = decoded?.second?.decodeToString().orEmpty()
                                    if (text.contains("\u001Bc")) sawReset = true
                                    if (text.contains("missed-while-away")) sawDeltaOutput = true
                                } else if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    if (bytes.decodeToString(1, bytes.size).contains("\u001Bc")) sawReset = true
                                }
                            }
                        }
                    }
                    assertEquals("delta", deltaMode)
                    assertTrue(sawDeltaOutput)
                    assertFalse(sawReset)
                }

                // Reconnect with stale epoch -> automatic full snapshot fallback
                client.webSocket(urlString = "/ws?arg=alpha&sync=1") {
                    val staleHandshake =
                        """{"columns":90,"rows":30,"sync":true,"lastSeq":$lastSeenSeq,"sessionEpoch":"stale-epoch"}"""
                    send(Frame.Binary(true, staleHandshake.encodeToByteArray()))
                    var fallbackMode: String? = null
                    var sawReset = false
                    withTimeout(5_000L) {
                        while (fallbackMode == null || !sawReset) {
                            val frame = incoming.receive()
                            if (frame is Frame.Binary) {
                                val bytes = frame.readBytes()
                                if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_OUTPUT) {
                                    if (bytes.decodeToString(1, bytes.size).contains("\u001Bc")) sawReset = true
                                } else if (bytes.isNotEmpty() && bytes[0] == TtyProtocol.SERVER_SYNC_META) {
                                    fallbackMode = TtyProtocol.decodeSyncMeta(bytes)?.mode
                                }
                            }
                        }
                    }
                    assertEquals("snapshot", fallbackMode)
                    assertTrue(sawReset)
                }
            }
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }
}
