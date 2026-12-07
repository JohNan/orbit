package com.johnan.orbit.server.http

import com.johnan.orbit.server.ServerConfig
import com.johnan.orbit.server.fileExists
import com.johnan.orbit.server.protocol.TtyProtocol
import com.johnan.orbit.server.session.SessionRegistry
import com.johnan.orbit.server.session.WorkspaceSession
import com.johnan.orbit.server.workspace.WorkspaceResolver
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.options
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.readAvailable
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds

private val json =
    Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

internal class CorsPolicy private constructor(
    val allowAll: Boolean,
    private val allowedOrigins: Set<String>,
) {
    fun isAllowed(origin: String): Boolean {
        if (allowAll) return true
        if (origin.any { it == '\r' || it == '\n' }) return false
        return normalizeOrigin(origin) in allowedOrigins
    }

    companion object {
        fun parse(raw: String): CorsPolicy {
            if (raw.isBlank()) {
                return CorsPolicy(allowAll = true, allowedOrigins = emptySet())
            }
            val tokens =
                raw
                    .split(',')
                    .mapNotNull { token -> normalizeOrigin(token).takeIf { it.isNotEmpty() } }
            if ("*" in tokens) {
                return CorsPolicy(allowAll = true, allowedOrigins = emptySet())
            }
            return CorsPolicy(allowAll = false, allowedOrigins = tokens.toSet())
        }

        private fun normalizeOrigin(token: String): String {
            val trimmed = token.trim().trimEnd('/').lowercase()
            if (trimmed.any { it == '\r' || it == '\n' || it.isWhitespace() }) {
                return ""
            }
            return trimmed
        }
    }
}

internal fun constantTimeEquals(
    a: String,
    b: String,
): Boolean {
    val aBytes = a.encodeToByteArray()
    val bBytes = b.encodeToByteArray()
    val maxLen = maxOf(aBytes.size, bBytes.size)
    var diff = aBytes.size xor bBytes.size
    for (i in 0 until maxLen) {
        val ab = if (i < aBytes.size) aBytes[i].toInt() else 0
        val bb = if (i < bBytes.size) bBytes[i].toInt() else 0
        diff = diff or (ab xor bb)
    }
    return diff == 0
}

internal fun isAuthorizedHeader(
    authHeader: String?,
    expectedToken: String,
): Boolean {
    val header = authHeader?.trim() ?: return false
    if (header.startsWith("Bearer ", ignoreCase = true)) {
        val candidate = header.substring(7).trim()
        return candidate.isNotEmpty() && constantTimeEquals(candidate, expectedToken)
    }
    if (header.startsWith("Basic ", ignoreCase = true)) {
        val encoded = header.substring(6).trim()
        if (encoded.isEmpty()) return false
        val decoded =
            try {
                Base64.decode(encoded).decodeToString()
            } catch (_: IllegalArgumentException) {
                return false
            }
        val colonIndex = decoded.indexOf(':')
        if (colonIndex < 0) return false
        val password = decoded.substring(colonIndex + 1)
        return password.isNotEmpty() && constantTimeEquals(password, expectedToken)
    }
    return false
}

private fun Application.installOrbitCors(corsOrigin: String) {
    val policy = CorsPolicy.parse(corsOrigin)
    intercept(ApplicationCallPipeline.Plugins) {
        val rawOrigin = call.request.headers[HttpHeaders.Origin]?.trim()
        val isUpgrade = call.request.headers.contains(HttpHeaders.Upgrade)
        if (isUpgrade) {
            if (!policy.allowAll && !rawOrigin.isNullOrEmpty() && !policy.isAllowed(rawOrigin)) {
                call.respondJson(ErrorResponse("Origin not allowed"), HttpStatusCode.Forbidden)
                finish()
                return@intercept
            }
            return@intercept
        }
        if (policy.allowAll) {
            call.response.header(HttpHeaders.AccessControlAllowOrigin, "*")
        } else {
            call.response.header(HttpHeaders.Vary, HttpHeaders.Origin)
            if (!rawOrigin.isNullOrEmpty() && policy.isAllowed(rawOrigin)) {
                call.response.header(HttpHeaders.AccessControlAllowOrigin, rawOrigin)
            }
        }
        call.response.header(HttpHeaders.AccessControlAllowMethods, "GET, POST, DELETE, OPTIONS")
        call.response.header(HttpHeaders.AccessControlAllowHeaders, "Content-Type, Authorization")
    }
}

private fun Application.installOrbitAuth(authToken: String?) {
    val expectedToken = authToken?.trim()?.takeIf { it.isNotEmpty() } ?: return
    intercept(ApplicationCallPipeline.Plugins) {
        if (call.request.httpMethod == HttpMethod.Options || call.request.path() == "/healthz") {
            return@intercept
        }
        if (!isAuthorizedHeader(call.request.headers[HttpHeaders.Authorization], expectedToken)) {
            call.response.header(HttpHeaders.WWWAuthenticate, """Bearer realm="orbit"""")
            call.respondJson(ErrorResponse("Unauthorized"), HttpStatusCode.Unauthorized)
            finish()
        }
    }
}

/**
 * Configures the primary Orbit HTTP & WebSocket server module (default port 7681).
 */
fun Application.configureOrbitModule(
    config: ServerConfig,
    resolver: WorkspaceResolver,
    registry: SessionRegistry,
    authChecker: () -> Boolean = { defaultAgentAuthCheck(config) },
    onLog: (String) -> Unit = ::println,
) {
    installOrbitCors(config.corsOrigin)
    installOrbitAuth(config.authToken)
    install(WebSockets) {
        pingPeriod = 30.seconds
        timeout = 60.seconds
        maxFrameSize = config.maxWsFrameBytes.coerceAtLeast(ServerConfig.MIN_WS_FRAME_BYTES)
        masking = false
        if (config.wsCompressionEnabled) {
            extensions {
                install(PermessageDeflateExtension) {
                    maxInflatedBytes =
                        config.maxWsFrameBytes
                            .coerceAtLeast(ServerConfig.MIN_WS_FRAME_BYTES)
                            .coerceAtMost(Int.MAX_VALUE.toLong())
                            .toInt()
                }
            }
        }
    }

    routing {
        registerCorsPreflight()

        webSocket("/ws", protocol = TtyProtocol.SUBPROTOCOL) {
            handleTerminalWebSocket(registry)
        }
        webSocket("/ws") {
            handleTerminalWebSocket(registry)
        }

        get("/api/workspaces") {
            respondWorkspaces(resolver, registry, call)
        }
        get("/api/sessions") {
            respondSessions(registry, call)
        }
        post("/api/sessions/{id}/restart") {
            handleSessionRestart(resolver, registry, call)
        }
        delete("/api/sessions/{id}") {
            handleSessionDelete(resolver, registry, call)
        }
        get("/api/agent-status") {
            val agyAuth = withContext(Dispatchers.IO) { authChecker() }
            call.respondJson(AgentStatusResponse(agyAuth = agyAuth))
        }
        post("/api/log") {
            handleLogPost(config, onLog, call)
        }
        get("/healthz") {
            respondHealth(registry, call)
        }
    }
}

/**
 * Configures the legacy compatibility API listener module (default port 7682).
 */
fun Application.configureCompatApiModule(
    config: ServerConfig,
    resolver: WorkspaceResolver,
    registry: SessionRegistry,
    authChecker: () -> Boolean = { defaultAgentAuthCheck(config) },
    onLog: (String) -> Unit = ::println,
) {
    installOrbitCors(config.corsOrigin)
    installOrbitAuth(config.authToken)

    routing {
        registerCorsPreflight()

        get("/") {
            respondWorkspaces(resolver, registry, call)
        }
        get("/workspaces") {
            respondWorkspaces(resolver, registry, call)
        }
        get("/sessions") {
            respondSessions(registry, call)
        }
        post("/sessions/{id}/restart") {
            handleSessionRestart(resolver, registry, call)
        }
        delete("/sessions/{id}") {
            handleSessionDelete(resolver, registry, call)
        }
        get("/agent-status") {
            val agyAuth = withContext(Dispatchers.IO) { authChecker() }
            call.respondJson(AgentStatusResponse(agyAuth = agyAuth))
        }
        post("/log") {
            handleLogPost(config, onLog, call)
        }
        get("/healthz") {
            respondHealth(registry, call)
        }
    }
}

/**
 * Manages lifecycle of the primary Ktor CIO WebSocket/REST server and optional legacy compat API listener.
 */
class OrbitHttpServer(
    private val config: ServerConfig,
    private val resolver: WorkspaceResolver,
    private val registry: SessionRegistry,
    private val authChecker: () -> Boolean = { defaultAgentAuthCheck(config) },
    private val onLog: (String) -> Unit = ::println,
    private val onStarted: () -> Unit = {},
    private val onStopping: () -> Unit = {},
) {
    private var primaryServer: EmbeddedServer<*, *>? = null
    private var compatServer: EmbeddedServer<*, *>? = null

    fun start(wait: Boolean = false) {
        if (config.compatApiPort > 0 && config.compatApiPort != config.port) {
            compatServer =
                embeddedServer(CIO, port = config.compatApiPort, host = config.host) {
                    monitor.subscribe(ApplicationStarted) { onStarted() }
                    monitor.subscribe(ApplicationStopping) { onStopping() }
                    configureCompatApiModule(config, resolver, registry, authChecker, onLog)
                }.start(wait = false)
        }
        primaryServer =
            embeddedServer(CIO, port = config.port, host = config.host) {
                monitor.subscribe(ApplicationStarted) { onStarted() }
                monitor.subscribe(ApplicationStopping) { onStopping() }
                configureOrbitModule(config, resolver, registry, authChecker, onLog)
            }.start(wait = wait)
    }

    suspend fun stop() {
        registry.shutdownAll()
        val p = primaryServer
        primaryServer = null
        val c = compatServer
        compatServer = null
        if (p == null && c == null) return

        val done = CompletableDeferred<Unit>()
        val stopScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        stopScope.launch {
            try {
                p?.stop(gracePeriodMillis = 200L, timeoutMillis = 500L)
                c?.stop(gracePeriodMillis = 200L, timeoutMillis = 500L)
            } catch (_: Throwable) {
            } finally {
                done.complete(Unit)
                stopScope.cancel()
            }
        }
        withTimeoutOrNull(1_500L) {
            done.await()
        }
    }
}

private fun Routing.registerCorsPreflight() {
    options("{...}") {
        call.respond(HttpStatusCode.NoContent)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun DefaultWebSocketServerSession.handleTerminalWebSocket(registry: SessionRegistry) {
    val args =
        call.request.queryParameters
            .getAll("arg")
            .orEmpty()
    val rawWorkspace = args.firstOrNull() ?: call.request.queryParameters["workspace"] ?: "default"
    val deferSync =
        call.request.queryParameters["sync"] == "1" ||
            call.request.queryParameters["deferSnapshot"] == "1"
    val session: WorkspaceSession = registry.getOrCreate(rawWorkspace)
    val clientHandle = session.attachClient(deferInitialSync = deferSync)
    val deferredSyncJob =
        if (deferSync) {
            launch {
                delay(1_000L)
                session.completeDeferredSyncIfNeeded(clientHandle)
            }
        } else {
            null
        }

    val senderJob =
        launch {
            try {
                for (payload in clientHandle.outbound) {
                    if (clientHandle.needsResync) {
                        session.resyncIfNeeded(clientHandle)
                        continue
                    }
                    send(Frame.Binary(true, payload))
                    if (clientHandle.needsResync && clientHandle.outbound.isEmpty) {
                        session.resyncIfNeeded(clientHandle)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                runCatching {
                    close(CloseReason(CloseReason.Codes.GOING_AWAY, "Send failed"))
                }
                this@handleTerminalWebSocket.cancel(CancellationException("WebSocket send failed", e))
            }
        }

    try {
        for (frame in incoming) {
            val bytes =
                when (frame) {
                    is Frame.Binary -> frame.readBytes()
                    is Frame.Text -> frame.readText().encodeToByteArray()
                    else -> continue
                }
            val parsed = TtyProtocol.decodeClientFrame(bytes) ?: continue
            session.handleClientFrame(clientHandle, parsed)
        }
    } finally {
        deferredSyncJob?.cancel()
        senderJob.cancel()
        withContext(NonCancellable) {
            session.detachClient(clientHandle)
        }
    }
}

private suspend fun respondWorkspaces(
    resolver: WorkspaceResolver,
    registry: SessionRegistry,
    call: ApplicationCall,
) {
    registry.cleanupOrphanedSessions()
    val workspaces = withContext(Dispatchers.IO) { resolver.discoverWorkspaces() }
    val sessions = registry.listStatuses()
    call.respondJson(WorkspacesResponse(workspaces = workspaces, sessions = sessions))
}

private suspend fun respondSessions(
    registry: SessionRegistry,
    call: ApplicationCall,
) {
    val sessions = registry.listStatuses()
    call.respondJson(SessionsResponse(sessions = sessions))
}

private suspend fun handleSessionRestart(
    resolver: WorkspaceResolver,
    registry: SessionRegistry,
    call: ApplicationCall,
) {
    val id = call.parameters["id"].orEmpty()
    val safeId = resolver.sanitizeWorkspaceId(id)
    if (registry.restart(safeId)) {
        call.respondJson(OkResponse(ok = true, id = safeId))
    } else {
        call.respondJson(ErrorResponse("Session not found"), HttpStatusCode.NotFound)
    }
}

private suspend fun handleSessionDelete(
    resolver: WorkspaceResolver,
    registry: SessionRegistry,
    call: ApplicationCall,
) {
    val id = call.parameters["id"].orEmpty()
    val safeId = resolver.sanitizeWorkspaceId(id)
    if (registry.remove(safeId)) {
        call.respondJson(OkResponse(ok = true, id = safeId))
    } else {
        call.respondJson(ErrorResponse("Session not found"), HttpStatusCode.NotFound)
    }
}

private suspend fun respondHealth(
    registry: SessionRegistry,
    call: ApplicationCall,
) {
    val count = registry.sessionCount()
    call.respondJson(HealthResponse(ok = true, sessions = count))
}

private suspend fun handleLogPost(
    config: ServerConfig,
    onLog: (String) -> Unit,
    call: ApplicationCall,
) {
    val maxBytes = config.maxLogPayloadBytes
    val declaredLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (declaredLength != null && declaredLength > maxBytes.toLong()) {
        call.respondJson(ErrorResponse("Payload Too Large"), HttpStatusCode.PayloadTooLarge)
        return
    }

    val channel = call.receiveChannel()
    val chunk = ByteArray(4096)
    var collected = ByteArray(1024)
    var total = 0

    while (true) {
        val read = channel.readAvailable(chunk, 0, chunk.size)
        if (read < 0) break
        if (read == 0) continue
        val nextTotal = total + read
        if (nextTotal > maxBytes) {
            call.respondJson(ErrorResponse("Payload Too Large"), HttpStatusCode.PayloadTooLarge)
            return
        }
        if (nextTotal > collected.size) {
            val newCapacity = maxOf(collected.size * 2, nextTotal).coerceAtMost(maxBytes)
            collected = collected.copyOf(newCapacity)
        }
        chunk.copyInto(collected, destinationOffset = total, startIndex = 0, endIndex = read)
        total = nextTotal
    }

    val text = collected.decodeToString(0, total)
    if (text.isNotEmpty()) {
        onLog(text)
    }
    call.respondJson(OkResponse(ok = true))
}

private fun defaultAgentAuthCheck(config: ServerConfig): Boolean {
    val tokenPath = "${config.homeDir.trimEnd('/')}/.gemini/antigravity-cli/antigravity-oauth-token"
    return fileExists(tokenPath) || !config.geminiApiKey.isNullOrBlank()
}

private suspend inline fun <reified T> ApplicationCall.respondJson(
    payload: T,
    status: HttpStatusCode = HttpStatusCode.OK,
) {
    respondText(
        text = json.encodeToString(payload),
        contentType = ContentType.Application.Json,
        status = status,
    )
}
