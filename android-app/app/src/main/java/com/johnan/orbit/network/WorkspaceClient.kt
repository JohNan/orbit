package com.johnan.orbit.network

import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Commands received from the server.
 */
object ServerCommand {
    const val OUTPUT: Byte = 0 // Also ASCII '0' (48)
    const val SET_WINDOW_TITLE: Byte = 1 // Also ASCII '1' (49)
    const val SET_PREFERENCES: Byte = 2 // Also ASCII '2' (50)
    const val SYNC_META: Byte = 3 // Also ASCII '3' (51)
    const val OUTPUT_SEQ: Byte = 4 // Also ASCII '4' (52)
}

/**
 * Commands sent by the client.
 */
object ClientCommand {
    const val INPUT = "0"
    const val RESIZE_TERMINAL = "1"
    const val PAUSE = "2"
    const val RESUME = "3"
}

/**
 * Connection states for [WorkspaceClient].
 */
sealed interface ConnectionState {
    data object Disconnected : ConnectionState

    data object Connecting : ConnectionState

    data object Reconnecting : ConnectionState

    data object Connected : ConnectionState

    data class Error(
        val throwable: Throwable,
        val message: String = throwable.message ?: "Unknown error",
    ) : ConnectionState
}

/**
 * Parsed endpoint information extracted from proxy URL and credentials.
 */
data class ParsedEndpoint(
    val fullWebSocketUrl: String,
    val user: String? = null,
    val pass: String? = null,
)

/**
 * Parsed REST API endpoint information extracted from proxy URL and credentials.
 */
data class ParsedApiEndpoint(
    val fullApiUrl: String,
    val user: String? = null,
    val pass: String? = null,
)

/**
 * Remote session status reported by `/api/workspaces` for detached or active server sessions.
 */
data class RemoteSessionStatus(
    val id: String,
    val running: Boolean,
    val agentState: String? = null,
    val waitingConfirmation: Boolean = false,
    val unreadAttention: Boolean = false,
    val attachedClients: Int = 0,
    val lastActivityEpochMs: Long = 0L,
)

/**
 * Combined discovery payload containing available workspaces and remote session statuses.
 */
data class WorkspaceDiscoveryResult(
    val workspaces: List<String>,
    val sessions: Map<String, RemoteSessionStatus> = emptyMap(),
)

/**
 * Ktor WebSocket client for connecting to an agy workspace proxy.
 *
 * Connects to `wss://<proxy-host>/ws?arg=<workspace>&arg=agy`.
 * Supports HTTP Basic Auth credentials embedded in URL or provided explicitly.
 * Implements a 30-second ping/heartbeat loop and parses binary messages
 * (0 = OUTPUT, 1 = SET_WINDOW_TITLE).
 *
 * @param workspaceId The target workspace ID.
 * @param proxyHostUrl The base URL or host of the proxy server.
 * @param basicUser Optional HTTP Basic Auth username.
 * @param basicPass Optional HTTP Basic Auth password.
 * @param client Optional pre-configured [HttpClient] with OkHttp engine and WebSockets plugin.
 * @param coroutineScope Coroutine scope for connection and heartbeat tasks.
 */
class WorkspaceClient(
    val workspaceId: String,
    var proxyHostUrl: String,
    var basicUser: String? = null,
    var basicPass: String? = null,
    private val client: HttpClient = createDefaultHttpClient(),
    private val coroutineScope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val sessionOpener: (suspend (url: String) -> DefaultClientWebSocketSession)? = null,
    private val backoffJitterProvider: () -> Double = {
        Random.nextDouble(-BACKOFF_JITTER_FRACTION, BACKOFF_JITTER_FRACTION)
    },
    private val cachedImagesProvider: (() -> Map<Int, String>)? = null,
) {
    companion object {
        const val HEARTBEAT_INTERVAL_MS: Long = 30_000L // 30 seconds
        const val INITIAL_BACKOFF_MS: Long = 1_000L // 1 second
        const val MAX_BACKOFF_MS: Long = 15_000L // 15 seconds
        const val BACKOFF_MULTIPLIER: Double = 2.0
        const val CONNECT_TIMEOUT_MS: Long = 10_000L
        const val READ_TIMEOUT_MS: Long = 15_000L
        const val MIN_WS_COMPRESS_BYTES: Long = 128L
        const val BACKOFF_JITTER_FRACTION: Double = 0.25
        const val DEFAULT_COLS: Int = 80
        const val DEFAULT_ROWS: Int = 24
        const val MAX_CACHED_IMAGES: Int = 256

        private val protocolJson =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
            }

        /**
         * Creates a default Ktor [HttpClient] using the OkHttp engine and WebSockets plugin.
         */
        fun createDefaultHttpClient(): HttpClient =
            HttpClient(OkHttp) {
                engine {
                    config {
                        connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        pingInterval(HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS)
                        minWebSocketMessageToCompress(MIN_WS_COMPRESS_BYTES)
                    }
                }
                install(WebSockets) {
                    pingIntervalMillis = HEARTBEAT_INTERVAL_MS
                }
            }

        /**
         * Parses the proxy host URL and extracts any embedded basic auth credentials.
         */
        fun parseEndpoint(
            proxyHostUrl: String,
            workspaceId: String,
            cliType: String = "agy",
            enableSync: Boolean = false,
        ): ParsedEndpoint {
            val trimmed = proxyHostUrl.trim()
            var user: String? = null
            var pass: String? = null

            val (scheme, afterScheme) =
                when {
                    trimmed.startsWith("wss://", ignoreCase = true) -> "wss://" to trimmed.substring(6)
                    trimmed.startsWith("ws://", ignoreCase = true) -> "ws://" to trimmed.substring(5)
                    trimmed.startsWith("https://", ignoreCase = true) -> "wss://" to trimmed.substring(8)
                    trimmed.startsWith("http://", ignoreCase = true) -> "ws://" to trimmed.substring(7)
                    else -> "wss://" to trimmed
                }

            var hostAndPath = afterScheme
            if (hostAndPath.contains("@")) {
                val userInfo = hostAndPath.substringBeforeLast("@")
                hostAndPath = hostAndPath.substringAfterLast("@")
                if (userInfo.contains(":")) {
                    val rawUser = userInfo.substringBefore(":")
                    val rawPass = userInfo.substringAfter(":")
                    user =
                        try {
                            java.net.URLDecoder.decode(rawUser, StandardCharsets.UTF_8.name())
                        } catch (_: Exception) {
                            rawUser
                        }
                    pass =
                        try {
                            java.net.URLDecoder.decode(rawPass, StandardCharsets.UTF_8.name())
                        } catch (_: Exception) {
                            rawPass
                        }
                } else {
                    user =
                        try {
                            java.net.URLDecoder.decode(userInfo, StandardCharsets.UTF_8.name())
                        } catch (_: Exception) {
                            userInfo
                        }
                    pass = ""
                }
            }

            val cleanRest = hostAndPath.trimEnd('/')
            val pathWithoutQuery = if (cleanRest.contains("?")) cleanRest.substringBefore("?") else cleanRest
            val fullPath =
                if (pathWithoutQuery.contains("/")) {
                    pathWithoutQuery
                } else {
                    "$pathWithoutQuery/ws"
                }

            val encodedWorkspace = URLEncoder.encode(workspaceId, StandardCharsets.UTF_8.name())
            val encodedCli = URLEncoder.encode(cliType, StandardCharsets.UTF_8.name())
            val syncSuffix = if (enableSync) "&sync=1" else ""
            val fullUrl = "$scheme$fullPath?arg=$encodedWorkspace&arg=$encodedCli$syncSuffix"

            return ParsedEndpoint(
                fullWebSocketUrl = fullUrl,
                user = user,
                pass = pass,
            )
        }

        /**
         * Constructs the full WebSocket URL targeting the workspace proxy.
         * Format: `wss://<proxy-host>/ws?arg=<workspace>&arg=agy`
         */
        fun buildWebSocketUrl(
            proxyHostUrl: String,
            workspaceId: String,
            cliType: String = "agy",
            enableSync: Boolean = false,
        ): String = parseEndpoint(proxyHostUrl, workspaceId, cliType, enableSync).fullWebSocketUrl

        /**
         * Parses the base URL / proxy host URL and extracts any embedded basic auth credentials,
         * normalizing the REST discovery endpoint (`/api/workspaces`).
         */
        fun parseApiEndpoint(
            baseUrl: String,
            user: String? = null,
            pass: String? = null,
        ): ParsedApiEndpoint = parseApiEndpointInternal(baseUrl, "/api/workspaces", user, pass)

        /**
         * Parses the base URL / proxy host URL and constructs the REST session restart endpoint
         * (`/api/sessions/<urlEncodedWorkspaceId>/restart`).
         */
        fun parseSessionRestartEndpoint(
            baseUrl: String,
            workspaceId: String,
            user: String? = null,
            pass: String? = null,
        ): ParsedApiEndpoint {
            val encodedWorkspace =
                URLEncoder.encode(workspaceId, StandardCharsets.UTF_8.name()).replace("+", "%20")
            return parseApiEndpointInternal(baseUrl, "/api/sessions/$encodedWorkspace/restart", user, pass)
        }

        private fun parseApiEndpointInternal(
            baseUrl: String,
            apiPathSuffix: String,
            user: String? = null,
            pass: String? = null,
        ): ParsedApiEndpoint {
            val trimmed = baseUrl.trim()
            var extractedUser: String? = null
            var extractedPass: String? = null

            val (scheme, afterScheme) =
                when {
                    trimmed.startsWith("wss://", ignoreCase = true) -> "https://" to trimmed.substring(6)
                    trimmed.startsWith("ws://", ignoreCase = true) -> "http://" to trimmed.substring(5)
                    trimmed.startsWith("https://", ignoreCase = true) -> "https://" to trimmed.substring(8)
                    trimmed.startsWith("http://", ignoreCase = true) -> "http://" to trimmed.substring(7)
                    else -> "http://" to trimmed
                }

            var hostAndPath = afterScheme
            if (hostAndPath.contains("@")) {
                val userInfo = hostAndPath.substringBeforeLast("@")
                hostAndPath = hostAndPath.substringAfterLast("@")
                if (userInfo.contains(":")) {
                    val rawUser = userInfo.substringBefore(":")
                    val rawPass = userInfo.substringAfter(":")
                    extractedUser =
                        try {
                            java.net.URLDecoder.decode(rawUser, StandardCharsets.UTF_8.name())
                        } catch (_: Exception) {
                            rawUser
                        }
                    extractedPass =
                        try {
                            java.net.URLDecoder.decode(rawPass, StandardCharsets.UTF_8.name())
                        } catch (_: Exception) {
                            rawPass
                        }
                } else {
                    extractedUser =
                        try {
                            java.net.URLDecoder.decode(userInfo, StandardCharsets.UTF_8.name())
                        } catch (_: Exception) {
                            userInfo
                        }
                    extractedPass = ""
                }
            }

            val cleanRest = hostAndPath.trimEnd('/')
            val pathWithoutQuery = if (cleanRest.contains("?")) cleanRest.substringBefore("?") else cleanRest

            val rootPath =
                when {
                    pathWithoutQuery.endsWith("/api/workspaces", ignoreCase = true) ->
                        pathWithoutQuery.substring(0, pathWithoutQuery.length - "/api/workspaces".length).trimEnd('/')
                    pathWithoutQuery.endsWith("/ws", ignoreCase = true) ->
                        pathWithoutQuery.substring(0, pathWithoutQuery.length - "/ws".length).trimEnd('/')
                    else -> pathWithoutQuery
                }

            val finalUser = user?.takeIf { it.isNotBlank() } ?: extractedUser
            val finalPass = pass ?: extractedPass

            return ParsedApiEndpoint(
                fullApiUrl = "$scheme$rootPath$apiPathSuffix",
                user = finalUser,
                pass = finalPass,
            )
        }

        private fun buildBasicAuthHeader(
            user: String?,
            pass: String?,
        ): String? {
            if (user.isNullOrBlank()) return null
            val credentials = "$user:${pass ?: ""}"
            val encoded =
                java.util.Base64.getEncoder().encodeToString(
                    credentials.toByteArray(StandardCharsets.UTF_8),
                )
            return "Basic $encoded"
        }

        /**
         * Parses JSON discovery responses from `/api/workspaces`, including optional `sessions` metadata.
         */
        fun parseWorkspaceDiscoveryJson(jsonStr: String): WorkspaceDiscoveryResult {
            val trimmed = jsonStr.trim()
            if (trimmed.isEmpty()) return WorkspaceDiscoveryResult(emptyList())

            return try {
                val element = protocolJson.parseToJsonElement(trimmed)
                WorkspaceDiscoveryResult(
                    workspaces = extractWorkspacesFromElement(element),
                    sessions = extractSessionsFromElement(element),
                )
            } catch (_: Throwable) {
                WorkspaceDiscoveryResult(emptyList())
            }
        }

        /**
         * Parses JSON responses from `/api/workspaces`.
         * Supports:
         * - List of strings: `["dir1", "dir2"]`
         * - List of objects: `[{"name": "dir1"}, {"id": "dir2"}]`
         * - Object with array: `{"workspaces": ["dir1", "dir2"]}` or `{"workspaces": [{"name": "dir1"}]}`
         */
        fun parseWorkspacesJson(jsonStr: String): List<String> = parseWorkspaceDiscoveryJson(jsonStr).workspaces

        private fun extractWorkspacesFromElement(element: JsonElement): List<String> =
            when (element) {
                is JsonArray -> {
                    element.mapNotNull { extractStringOrName(it) }
                }
                is JsonObject -> {
                    val list =
                        element["workspaces"]
                            ?: element["directories"]
                            ?: element["dirs"]
                            ?: element["data"]
                    if (list is JsonArray) {
                        list.mapNotNull { extractStringOrName(it) }
                    } else {
                        emptyList()
                    }
                }
                else -> emptyList()
            }

        private fun extractSessionsFromElement(element: JsonElement): Map<String, RemoteSessionStatus> {
            val obj = element as? JsonObject ?: return emptyMap()
            val sessionsArray = obj["sessions"] as? JsonArray ?: return emptyMap()
            val result = LinkedHashMap<String, RemoteSessionStatus>()
            for (item in sessionsArray) {
                val sessionObj = item as? JsonObject ?: continue
                val id = sessionObj["id"]?.let { getPrimitiveString(it) } ?: continue
                val status =
                    RemoteSessionStatus(
                        id = id,
                        running = sessionObj["running"]?.let { getPrimitiveBoolean(it) } ?: false,
                        agentState = sessionObj["agentState"]?.let { getPrimitiveString(it) },
                        waitingConfirmation =
                            sessionObj["waitingConfirmation"]?.let { getPrimitiveBoolean(it) } ?: false,
                        unreadAttention =
                            sessionObj["unreadAttention"]?.let { getPrimitiveBoolean(it) } ?: false,
                        attachedClients =
                            sessionObj["attachedClients"]?.let { getPrimitiveInt(it) } ?: 0,
                        lastActivityEpochMs =
                            sessionObj["lastActivityEpochMs"]?.let { getPrimitiveLong(it) } ?: 0L,
                    )
                result[id] = status
            }
            return result
        }

        private fun extractStringOrName(element: JsonElement): String? =
            when (element) {
                is JsonObject -> {
                    element["name"]?.let { getPrimitiveString(it) }
                        ?: element["id"]?.let { getPrimitiveString(it) }
                        ?: element["path"]?.let { getPrimitiveString(it) }
                        ?: element["workspace"]?.let { getPrimitiveString(it) }
                }
                else -> getPrimitiveString(element)
            }

        private fun getPrimitiveString(element: JsonElement): String? =
            try {
                element.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }

        private fun getPrimitiveBoolean(element: JsonElement): Boolean? =
            try {
                element.jsonPrimitive.booleanOrNull
            } catch (_: Exception) {
                null
            }

        private fun getPrimitiveInt(element: JsonElement): Int? =
            try {
                element.jsonPrimitive.intOrNull
            } catch (_: Exception) {
                null
            }

        private fun getPrimitiveLong(element: JsonElement): Long? =
            try {
                element.jsonPrimitive.longOrNull
            } catch (_: Exception) {
                null
            }

        /**
         * Fetches available workspaces and remote session statuses from `/api/workspaces`.
         */
        suspend fun fetchWorkspaceDiscovery(
            baseUrl: String,
            user: String? = null,
            pass: String? = null,
            client: HttpClient = createDefaultHttpClient(),
        ): WorkspaceDiscoveryResult {
            val endpoint = parseApiEndpoint(baseUrl, user, pass)
            Log.d("WorkspaceClient", "Fetching workspace discovery from: ${endpoint.fullApiUrl}")

            return try {
                val response: HttpResponse =
                    client.get(endpoint.fullApiUrl) {
                        buildBasicAuthHeader(endpoint.user, endpoint.pass)?.let { authHeader ->
                            header("Authorization", authHeader)
                        }
                    }

                if (response.status.value in 200..299) {
                    parseWorkspaceDiscoveryJson(response.bodyAsText())
                } else {
                    Log.w("WorkspaceClient", "Failed to fetch workspaces, HTTP status: ${response.status}")
                    WorkspaceDiscoveryResult(emptyList())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("WorkspaceClient", "Error fetching workspaces: ${e.message}", e)
                WorkspaceDiscoveryResult(emptyList())
            }
        }

        /**
         * Fetches available workspaces from the proxy REST endpoint `/api/workspaces`.
         *
         * @param baseUrl The base URL or host of the proxy server.
         * @param user Optional HTTP Basic Auth username.
         * @param pass Optional HTTP Basic Auth password.
         * @param client Pre-configured [HttpClient].
         * @return List of workspace directory names / identifiers.
         */
        suspend fun fetchAvailableWorkspaces(
            baseUrl: String,
            user: String? = null,
            pass: String? = null,
            client: HttpClient = createDefaultHttpClient(),
        ): List<String> = fetchWorkspaceDiscovery(baseUrl, user, pass, client).workspaces

        /**
         * Sends an HTTP POST to `/api/sessions/<workspaceId>/restart` to restart the detached agent session.
         */
        suspend fun restartSession(
            baseUrl: String,
            workspaceId: String,
            user: String? = null,
            pass: String? = null,
            client: HttpClient = createDefaultHttpClient(),
        ): Boolean {
            val endpoint = parseSessionRestartEndpoint(baseUrl, workspaceId, user, pass)
            Log.d("WorkspaceClient", "Restarting remote session via: ${endpoint.fullApiUrl}")

            return try {
                val response: HttpResponse =
                    client.post(endpoint.fullApiUrl) {
                        buildBasicAuthHeader(endpoint.user, endpoint.pass)?.let { authHeader ->
                            header("Authorization", authHeader)
                        }
                    }
                if (response.status.value in 200..299) {
                    true
                } else {
                    Log.w("WorkspaceClient", "Failed to restart session '$workspaceId', HTTP status: ${response.status}")
                    false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("WorkspaceClient", "Error restarting session '$workspaceId': ${e.message}", e)
                false
            }
        }
    }

    private var session: DefaultClientWebSocketSession? = null
    private var connectionJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile
    private var isExplicitlyDisconnected = false

    @Volatile
    private var lastCols = DEFAULT_COLS

    @Volatile
    private var lastRows = DEFAULT_ROWS

    @Volatile
    private var desiredPaused = false

    @Volatile
    private var lastSeq: Long? = null

    @Volatile
    private var sessionEpoch: String? = null

    private val syncedImages = ConcurrentHashMap<Int, String>()

    private val _reconnectAttempts = MutableStateFlow(0)
    val reconnectAttempts: StateFlow<Int> = _reconnectAttempts.asStateFlow()

    var currentBackoffMs: Long = INITIAL_BACKOFF_MS
        private set

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _outputFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val outputFlow: SharedFlow<ByteArray> = _outputFlow.asSharedFlow()

    private val _titleFlow = MutableStateFlow<String?>(null)
    val titleFlow: StateFlow<String?> = _titleFlow.asStateFlow()

    internal fun emitOutputForTest(bytes: ByteArray): Boolean = _outputFlow.tryEmit(bytes)

    /**
     * Updates the desired terminal dimensions sent on future handshakes.
     */
    fun updateDesiredDimensions(
        cols: Int,
        rows: Int,
    ) {
        lastCols = cols.coerceAtLeast(10)
        lastRows = rows.coerceAtLeast(5)
    }

    /**
     * Updates the desired pause state applied on future connects/heartbeats.
     */
    fun setDesiredPaused(paused: Boolean) {
        desiredPaused = paused
    }

    /**
     * Clears incremental sync state (sequence number, epoch, and cached image digests).
     */
    fun resetSyncState() {
        lastSeq = null
        sessionEpoch = null
        syncedImages.clear()
    }

    /**
     * Triggers an immediate reconnect attempt when network connectivity is restored or switched.
     */
    fun onNetworkAvailable() {
        if (isExplicitlyDisconnected) return
        val state = _connectionState.value
        if (state is ConnectionState.Error ||
            state is ConnectionState.Disconnected ||
            state is ConnectionState.Reconnecting
        ) {
            currentBackoffMs = INITIAL_BACKOFF_MS
            _reconnectAttempts.value = 0
            startConnectionLoop()
        }
    }

    /**
     * Connects to the workspace WebSocket server.
     * Resets backoff delay and auto-reconnect flag.
     */
    fun connect() {
        isExplicitlyDisconnected = false
        currentBackoffMs = INITIAL_BACKOFF_MS
        _reconnectAttempts.value = 0

        val st = _connectionState.value
        if (st == ConnectionState.Connecting || st == ConnectionState.Connected) {
            return
        }

        startConnectionLoop()
    }

    private fun startConnectionLoop() {
        connectionJob?.cancel()
        connectionJob =
            coroutineScope.launch {
                while (isActive && !isExplicitlyDisconnected) {
                    _connectionState.value =
                        if (_reconnectAttempts.value == 0) {
                            ConnectionState.Connecting
                        } else {
                            ConnectionState.Reconnecting
                        }
                    val parsed = parseEndpoint(proxyHostUrl, workspaceId, enableSync = true)
                    val finalUser = basicUser?.takeIf { it.isNotBlank() } ?: parsed.user
                    val finalPass = basicPass ?: parsed.pass
                    val fullUrl = parsed.fullWebSocketUrl

                    Log.d("WorkspaceClient", "Attempting connection to: $fullUrl (attempt=${_reconnectAttempts.value})")

                    var connectionDroppedUnexpectedly = false
                    var errorThrowable: Throwable? = null
                    var errorMessage: String? = null

                    try {
                        val wsSession =
                            sessionOpener?.invoke(fullUrl) ?: client.webSocketSession {
                                url(fullUrl)
                                header("Sec-WebSocket-Protocol", "tty")
                                if (!finalUser.isNullOrBlank()) {
                                    val credentials = "$finalUser:${finalPass ?: ""}"
                                    val encoded =
                                        java.util.Base64.getEncoder().encodeToString(
                                            credentials.toByteArray(StandardCharsets.UTF_8),
                                        )
                                    header("Authorization", "Basic $encoded")
                                }
                            }
                        session = wsSession
                        _connectionState.value = ConnectionState.Connected
                        currentBackoffMs = INITIAL_BACKOFF_MS
                        _reconnectAttempts.value = 0
                        Log.d("WorkspaceClient", "Connected successfully to: $fullUrl")

                        // Send single initial ttyd handshake JSON (dimensions + sync resume metadata)
                        try {
                            val initPayload = buildHandshakeJson().toByteArray(StandardCharsets.UTF_8)
                            wsSession.send(Frame.Binary(true, initPayload))
                            if (desiredPaused) {
                                wsSession.send(Frame.Binary(true, ClientCommand.PAUSE.toByteArray(StandardCharsets.UTF_8)))
                            }
                        } catch (e: Exception) {
                            Log.w("WorkspaceClient", "Failed to send initial handshake: ${e.message}")
                        }

                        // Start 30-second heartbeat loop
                        startHeartbeatLoop(wsSession)

                        // Message processing loop
                        try {
                            for (frame in wsSession.incoming) {
                                handleIncomingFrame(frame)
                            }
                            if (!isExplicitlyDisconnected) {
                                Log.d("WorkspaceClient", "WebSocket closed unexpectedly by server")
                                connectionDroppedUnexpectedly = true
                                errorMessage = "WebSocket closed by server"
                            }
                        } catch (e: ClosedReceiveChannelException) {
                            if (!isExplicitlyDisconnected) {
                                Log.d("WorkspaceClient", "WebSocket closed unexpectedly: ${e.message}")
                                connectionDroppedUnexpectedly = true
                                errorThrowable = e
                                errorMessage = "WebSocket closed: ${e.message}"
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            if (!isExplicitlyDisconnected) {
                                Log.e("WorkspaceClient", "Receive error: ${e.message}", e)
                                connectionDroppedUnexpectedly = true
                                errorThrowable = e
                                errorMessage = "Receive error: ${e.message}"
                            }
                        } finally {
                            stopHeartbeatLoop()
                            session = null
                            try {
                                wsSession.close()
                            } catch (_: Exception) {
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (!isExplicitlyDisconnected) {
                            Log.e("WorkspaceClient", "Connection failed: ${e.message}", e)
                            connectionDroppedUnexpectedly = true
                            errorThrowable = e
                            errorMessage = "Connection failed: ${e.message}"
                        }
                    }

                    if (isExplicitlyDisconnected || !isActive) {
                        break
                    }

                    if (connectionDroppedUnexpectedly) {
                        val error =
                            errorThrowable?.let {
                                ConnectionState.Error(it, errorMessage ?: (it.message ?: "Unknown error"))
                            } ?: ConnectionState.Error(
                                IllegalStateException(errorMessage ?: "Connection dropped unexpectedly"),
                                errorMessage ?: "Connection dropped unexpectedly",
                            )
                        _connectionState.value = error
                        _reconnectAttempts.value += 1

                        val baseDelay = currentBackoffMs
                        currentBackoffMs = (currentBackoffMs * BACKOFF_MULTIPLIER).toLong().coerceAtMost(MAX_BACKOFF_MS)
                        val jitter = backoffJitterProvider().coerceIn(-BACKOFF_JITTER_FRACTION, BACKOFF_JITTER_FRACTION)
                        val delayMs = (baseDelay * (1.0 + jitter)).toLong().coerceAtLeast(100L)

                        Log.d(
                            "WorkspaceClient",
                            "Reconnecting in ${delayMs}ms (attempt ${_reconnectAttempts.value})...",
                        )
                        try {
                            delay(delayMs)
                        } catch (e: CancellationException) {
                            break
                        }
                    } else {
                        break
                    }
                }

                if (isExplicitlyDisconnected && _connectionState.value !is ConnectionState.Disconnected) {
                    _connectionState.value = ConnectionState.Disconnected
                }
            }
    }

    /**
     * Disconnects the WebSocket session gracefully.
     * Prevents automatic reconnection.
     */
    fun disconnect() {
        isExplicitlyDisconnected = true
        stopHeartbeatLoop()
        connectionJob?.cancel()
        connectionJob = null

        val oldSession = session
        session = null
        _connectionState.value = ConnectionState.Disconnected
        _reconnectAttempts.value = 0
        currentBackoffMs = INITIAL_BACKOFF_MS

        if (oldSession != null) {
            coroutineScope.launch {
                try {
                    oldSession.close(CloseReason(CloseReason.Codes.NORMAL, "User disconnected"))
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Parses incoming WebSocket frames (binary and text).
     */
    private suspend fun handleIncomingFrame(frame: Frame) {
        when (frame) {
            is Frame.Binary -> {
                val bytes = frame.readBytes()
                if (bytes.isEmpty()) return

                val commandByte = bytes[0]

                when (commandByte) {
                    ServerCommand.OUTPUT, '0'.code.toByte() -> {
                        _outputFlow.emit(if (bytes.size > 1) bytes.copyOfRange(1, bytes.size) else ByteArray(0))
                    }
                    ServerCommand.SET_WINDOW_TITLE, '1'.code.toByte() -> {
                        val title = if (bytes.size > 1) bytes.decodeToString(1, bytes.size) else ""
                        _titleFlow.value = title
                    }
                    ServerCommand.SET_PREFERENCES, '2'.code.toByte() -> {
                        // Optional preferences JSON from server
                    }
                    ServerCommand.SYNC_META, '3'.code.toByte() -> {
                        if (bytes.size > 1) {
                            handleSyncMetaJson(bytes.decodeToString(1, bytes.size))
                        }
                    }
                    ServerCommand.OUTPUT_SEQ, '4'.code.toByte() -> {
                        if (bytes.size >= 9) {
                            var seq = 0L
                            for (i in 1..8) {
                                seq = (seq shl 8) or (bytes[i].toLong() and 0xFFL)
                            }
                            lastSeq = seq
                            _outputFlow.emit(bytes.copyOfRange(9, bytes.size))
                        }
                    }
                }
            }
            is Frame.Text -> {
                val text = frame.readText()
                if (text.isEmpty()) return

                val commandChar = text[0]
                val payload = if (text.length > 1) text.substring(1) else ""

                when (commandChar) {
                    '0' -> {
                        _outputFlow.emit(payload.toByteArray(StandardCharsets.UTF_8))
                    }
                    '1' -> {
                        _titleFlow.value = payload
                    }
                    '3' -> {
                        handleSyncMetaJson(payload)
                    }
                }
            }
            else -> {
                // Ping/Pong/Close frames handled by Ktor
            }
        }
    }

    private fun resolveCachedImages(): Map<Int, String> {
        val source = cachedImagesProvider?.invoke() ?: syncedImages
        if (source.isEmpty()) return emptyMap()
        val capped = LinkedHashMap<Int, String>(minOf(source.size, MAX_CACHED_IMAGES))
        for ((id, digest) in source) {
            if (capped.size >= MAX_CACHED_IMAGES) break
            if (id <= 0) continue
            val trimmed = digest.trim()
            if (trimmed.isNotEmpty()) {
                capped[id] = trimmed
            }
        }
        return capped
    }

    private fun JsonObjectBuilder.putSyncMetadata(
        seq: Long?,
        epoch: String?,
        images: Map<Int, String>,
    ) {
        if (seq != null) {
            put("lastSeq", seq)
        }
        if (epoch != null) {
            put("sessionEpoch", epoch)
        }
        if (images.isNotEmpty()) {
            put(
                "cachedImages",
                buildJsonObject {
                    for ((id, digest) in images) {
                        put(id.toString(), digest)
                    }
                },
            )
        }
    }

    private fun buildHandshakeJson(): String {
        val seq = lastSeq
        val epoch = sessionEpoch?.takeIf { it.isNotBlank() }
        val images = resolveCachedImages()
        return buildJsonObject {
            put("columns", lastCols)
            put("rows", lastRows)
            put("sync", true)
            putSyncMetadata(seq, epoch, images)
        }.toString()
    }

    private fun buildResumePayloadJson(): String? {
        val seq = lastSeq
        val epoch = sessionEpoch?.takeIf { it.isNotBlank() }
        val images = resolveCachedImages()
        if (seq == null && epoch == null && images.isEmpty()) return null
        return buildJsonObject {
            putSyncMetadata(seq, epoch, images)
        }.toString()
    }

    private fun handleSyncMetaJson(rawJson: String) {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return
        try {
            val obj = protocolJson.parseToJsonElement(trimmed) as? JsonObject ?: return
            obj["epoch"]?.let { getPrimitiveString(it) }?.let { epoch ->
                sessionEpoch = epoch
            }
            obj["seq"]?.let { getPrimitiveLong(it) }?.let { seq ->
                lastSeq = seq
            }
            val mode = obj["mode"]?.let { getPrimitiveString(it) }
            if (mode == "snapshot") {
                syncedImages.clear()
            }
            val imagesObj = obj["images"] as? JsonObject
            if (imagesObj != null && (mode == "snapshot" || mode == "delta" || mode == null)) {
                for ((key, value) in imagesObj) {
                    val id = key.toIntOrNull()?.takeIf { it > 0 } ?: continue
                    val digest = getPrimitiveString(value) ?: continue
                    syncedImages[id] = digest
                }
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Starts the 30-second ping/heartbeat loop.
     */
    private fun startHeartbeatLoop(wsSession: DefaultClientWebSocketSession) {
        stopHeartbeatLoop()
        heartbeatJob =
            coroutineScope.launch {
                while (isActive && _connectionState.value == ConnectionState.Connected) {
                    delay(HEARTBEAT_INTERVAL_MS)
                    if (desiredPaused) continue
                    try {
                        // Send ClientCommand.INPUT with empty payload to act as keepalive
                        wsSession.send(Frame.Binary(true, ClientCommand.INPUT.toByteArray(StandardCharsets.UTF_8)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (isActive && !isExplicitlyDisconnected) {
                            Log.e("WorkspaceClient", "Heartbeat failed: ${e.message}", e)
                            try {
                                wsSession.close(CloseReason(CloseReason.Codes.PROTOCOL_ERROR, "Heartbeat failed"))
                            } catch (_: Exception) {
                            }
                        }
                        break
                    }
                }
            }
    }

    /**
     * Stops the heartbeat loop.
     */
    private fun stopHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    /**
     * Sends keyboard input string to the terminal.
     */
    suspend fun sendInput(data: String) {
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            val payload = (ClientCommand.INPUT + data).toByteArray(StandardCharsets.UTF_8)
            wsSession.send(Frame.Binary(true, payload))
        } catch (_: Exception) {
        }
    }

    /**
     * Sends raw keyboard input bytes to the terminal.
     */
    suspend fun sendInput(bytes: ByteArray) {
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            val payload = ByteArray(1 + bytes.size)
            payload[0] = '0'.code.toByte()
            System.arraycopy(bytes, 0, payload, 1, bytes.size)
            wsSession.send(Frame.Binary(true, payload))
        } catch (_: Exception) {
        }
    }

    /**
     * Sends terminal resize command to synchronise columns and rows with the backend PTY.
     */
    suspend fun sendResize(
        cols: Int,
        rows: Int,
    ) {
        val clampedCols = cols.coerceAtLeast(10)
        val clampedRows = rows.coerceAtLeast(5)
        lastCols = clampedCols
        lastRows = clampedRows
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            val json = """{"columns":$clampedCols,"rows":$clampedRows}"""
            val payload = (ClientCommand.RESIZE_TERMINAL + json).toByteArray(StandardCharsets.UTF_8)
            wsSession.send(Frame.Binary(true, payload))
        } catch (_: Exception) {
        }
    }

    /**
     * Pauses output from the terminal PTY (flow control).
     */
    suspend fun sendPause() {
        desiredPaused = true
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            wsSession.send(Frame.Binary(true, ClientCommand.PAUSE.toByteArray(StandardCharsets.UTF_8)))
        } catch (_: Exception) {
        }
    }

    /**
     * Resumes output from the terminal PTY (flow control).
     */
    suspend fun sendResume() {
        desiredPaused = false
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            val resumeJson = buildResumePayloadJson()
            val textPayload =
                if (resumeJson != null) {
                    ClientCommand.RESUME + resumeJson
                } else {
                    ClientCommand.RESUME
                }
            wsSession.send(Frame.Binary(true, textPayload.toByteArray(StandardCharsets.UTF_8)))
        } catch (_: Exception) {
        }
    }

    /**
     * Fetches available workspaces using this client's configured proxyHostUrl and credentials.
     */
    suspend fun fetchAvailableWorkspaces(): List<String> = fetchAvailableWorkspaces(proxyHostUrl, basicUser, basicPass, client)

    /**
     * Fetches available workspaces and remote session statuses using this client's configured host and credentials.
     */
    suspend fun fetchWorkspaceDiscovery(): WorkspaceDiscoveryResult = fetchWorkspaceDiscovery(proxyHostUrl, basicUser, basicPass, client)

    /**
     * Restarts the remote agent session for [workspaceId] (defaults to this client's workspace).
     */
    suspend fun restartSession(workspaceId: String = this.workspaceId): Boolean =
        restartSession(proxyHostUrl, workspaceId, basicUser, basicPass, client)
}
