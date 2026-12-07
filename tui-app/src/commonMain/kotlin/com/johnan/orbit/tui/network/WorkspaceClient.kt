package com.johnan.orbit.tui.network

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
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
import kotlinx.coroutines.IO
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Commands received from the server.
 */
object ServerCommand {
    const val OUTPUT: Byte = 0 // Also ASCII '0' (48)
    const val SET_WINDOW_TITLE: Byte = 1 // Also ASCII '1' (49)
    const val SET_PREFERENCES: Byte = 2 // Also ASCII '2' (50)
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
 * Pure Kotlin percent-encoding helper for URI components.
 */
internal fun urlEncode(value: String): String {
    val bytes = value.encodeToByteArray()
    val sb = StringBuilder()
    for (b in bytes) {
        val c = b.toInt().toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == '~') {
            sb.append(c)
        } else {
            sb.append('%')
            val hex = (b.toInt() and 0xFF).toString(16).uppercase()
            if (hex.length == 1) sb.append('0')
            sb.append(hex)
        }
    }
    return sb.toString()
}

/**
 * Pure Kotlin percent-decoding helper for URI components.
 */
internal fun urlDecode(value: String): String {
    val bytes = mutableListOf<Byte>()
    var i = 0
    while (i < value.length) {
        when (val c = value[i]) {
            '+' -> {
                bytes.add(' '.code.toByte())
                i++
            }
            '%' -> {
                if (i + 2 < value.length) {
                    val hex = value.substring(i + 1, i + 3)
                    val byteVal = hex.toIntOrNull(16)
                    if (byteVal != null) {
                        bytes.add(byteVal.toByte())
                        i += 3
                    } else {
                        bytes.add('%'.code.toByte())
                        i++
                    }
                } else {
                    bytes.add('%'.code.toByte())
                    i++
                }
            }
            else -> {
                val charBytes = c.toString().encodeToByteArray()
                for (b in charBytes) {
                    bytes.add(b)
                }
                i++
            }
        }
    }
    return bytes.toByteArray().decodeToString()
}

/**
 * Multiplatform WebSocket client for connecting to an Orbit workspace proxy.
 *
 * Connects to `wss://<proxy-host>/ws?arg=<workspace>&arg=<cliType>`.
 * Supports HTTP Basic Auth credentials embedded in URL or provided explicitly.
 * Implements a 30-second ping/heartbeat loop and parses incoming binary and text frames.
 *
 * @param workspaceId The target workspace ID.
 * @param proxyHostUrl The base URL or host of the proxy server.
 * @param basicUser Optional HTTP Basic Auth username.
 * @param basicPass Optional HTTP Basic Auth password.
 * @param cliType The CLI agent type (default: "agy").
 * @param client Optional pre-configured [HttpClient] with CIO engine and WebSockets plugin.
 * @param coroutineScope Coroutine scope for connection and heartbeat tasks.
 * @param sessionOpener Optional session opener hook for unit testing.
 * @param onLog Optional logger callback.
 */
class WorkspaceClient(
    val workspaceId: String,
    var proxyHostUrl: String,
    var basicUser: String? = null,
    var basicPass: String? = null,
    var cliType: String = "agy",
    private val client: HttpClient = createDefaultHttpClient(),
    private val coroutineScope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val sessionOpener: (suspend (url: String) -> DefaultClientWebSocketSession)? = null,
    private val onLog: (String) -> Unit = {},
) {
    companion object {
        const val HEARTBEAT_INTERVAL_MS: Long = 30_000L // 30 seconds
        const val INITIAL_BACKOFF_MS: Long = 1_000L // 1 second
        const val MAX_BACKOFF_MS: Long = 15_000L // 15 seconds
        const val BACKOFF_MULTIPLIER: Double = 2.0

        /**
         * Creates a default Ktor [HttpClient] using the platform-optimal engine and WebSockets plugin.
         */
        fun createDefaultHttpClient(): HttpClient = createPlatformHttpClient(HEARTBEAT_INTERVAL_MS)

        /**
         * Parses the proxy host URL and extracts any embedded basic auth credentials.
         */
        fun parseEndpoint(
            proxyHostUrl: String,
            workspaceId: String,
            cliType: String = "agy",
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
                            urlDecode(rawUser)
                        } catch (_: Exception) {
                            rawUser
                        }
                    pass =
                        try {
                            urlDecode(rawPass)
                        } catch (_: Exception) {
                            rawPass
                        }
                } else {
                    user =
                        try {
                            urlDecode(userInfo)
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

            val encodedWorkspace = urlEncode(workspaceId)
            val encodedCli = urlEncode(cliType)
            val fullUrl = "$scheme$fullPath?arg=$encodedWorkspace&arg=$encodedCli"

            return ParsedEndpoint(
                fullWebSocketUrl = fullUrl,
                user = user,
                pass = pass,
            )
        }

        /**
         * Constructs the full WebSocket URL targeting the workspace proxy.
         */
        fun buildWebSocketUrl(
            proxyHostUrl: String,
            workspaceId: String,
            cliType: String = "agy",
        ): String = parseEndpoint(proxyHostUrl, workspaceId, cliType).fullWebSocketUrl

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
            val encodedWorkspace = urlEncode(workspaceId)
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
                            urlDecode(rawUser)
                        } catch (_: Exception) {
                            rawUser
                        }
                    extractedPass =
                        try {
                            urlDecode(rawPass)
                        } catch (_: Exception) {
                            rawPass
                        }
                } else {
                    extractedUser =
                        try {
                            urlDecode(userInfo)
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

        @OptIn(ExperimentalEncodingApi::class)
        private fun buildBasicAuthHeader(
            user: String?,
            pass: String?,
        ): String? {
            if (user.isNullOrBlank()) return null
            val credentials = "$user:${pass ?: ""}"
            val encoded = Base64.encode(credentials.encodeToByteArray())
            return "Basic $encoded"
        }

        /**
         * Parses JSON discovery responses from `/api/workspaces`, including optional `sessions` metadata.
         */
        fun parseWorkspaceDiscoveryJson(jsonStr: String): WorkspaceDiscoveryResult {
            val trimmed = jsonStr.trim()
            if (trimmed.isEmpty()) return WorkspaceDiscoveryResult(emptyList())

            return try {
                val json =
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                    }
                val element = json.parseToJsonElement(trimmed)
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
            onLog: (String) -> Unit = {},
        ): WorkspaceDiscoveryResult {
            val endpoint = parseApiEndpoint(baseUrl, user, pass)
            onLog("Fetching workspace discovery from: ${endpoint.fullApiUrl}")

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
                    onLog("Failed to fetch workspaces, HTTP status: ${response.status}")
                    WorkspaceDiscoveryResult(emptyList())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onLog("Error fetching workspaces: ${e.message}")
                WorkspaceDiscoveryResult(emptyList())
            }
        }

        /**
         * Fetches available workspaces from the proxy REST endpoint `/api/workspaces`.
         */
        suspend fun fetchAvailableWorkspaces(
            baseUrl: String,
            user: String? = null,
            pass: String? = null,
            client: HttpClient = createDefaultHttpClient(),
            onLog: (String) -> Unit = {},
        ): List<String> = fetchWorkspaceDiscovery(baseUrl, user, pass, client, onLog).workspaces

        /**
         * Sends an HTTP POST to `/api/sessions/<workspaceId>/restart` to restart the detached agent session.
         */
        suspend fun restartSession(
            baseUrl: String,
            workspaceId: String,
            user: String? = null,
            pass: String? = null,
            client: HttpClient = createDefaultHttpClient(),
            onLog: (String) -> Unit = {},
        ): Boolean {
            val endpoint = parseSessionRestartEndpoint(baseUrl, workspaceId, user, pass)
            onLog("Restarting remote session via: ${endpoint.fullApiUrl}")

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
                    onLog("Failed to restart session '$workspaceId', HTTP status: ${response.status}")
                    false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onLog("Error restarting session '$workspaceId': ${e.message}")
                false
            }
        }
    }

    private var session: DefaultClientWebSocketSession? = null
    private var connectionJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile
    private var terminalCols: Int = 80

    @Volatile
    private var terminalRows: Int = 24

    @Volatile
    private var isExplicitlyDisconnected = false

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

        _connectionState.value = ConnectionState.Connecting
        startConnectionLoop()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun startConnectionLoop() {
        connectionJob?.cancel()
        connectionJob =
            coroutineScope.launch {
                while (isActive && !isExplicitlyDisconnected) {
                    _connectionState.value = ConnectionState.Connecting
                    val parsed = parseEndpoint(proxyHostUrl, workspaceId, cliType)
                    val finalUser = basicUser?.takeIf { it.isNotBlank() } ?: parsed.user
                    val finalPass = basicPass ?: parsed.pass
                    val fullUrl = parsed.fullWebSocketUrl

                    onLog("Attempting connection to: $fullUrl (attempt=${_reconnectAttempts.value})")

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
                                    val encoded = Base64.encode(credentials.encodeToByteArray())
                                    header("Authorization", "Basic $encoded")
                                }
                            }
                        session = wsSession
                        _connectionState.value = ConnectionState.Connected
                        currentBackoffMs = INITIAL_BACKOFF_MS
                        _reconnectAttempts.value = 0
                        onLog("Connected successfully to: $fullUrl")

                        // Send initial ttyd handshake JSON and resize payload
                        try {
                            val dimsJson = """{"columns":$terminalCols,"rows":$terminalRows}"""
                            val initPayload = dimsJson.encodeToByteArray()
                            wsSession.send(Frame.Binary(true, initPayload))
                            val resizePayload = (ClientCommand.RESIZE_TERMINAL + dimsJson).encodeToByteArray()
                            wsSession.send(Frame.Binary(true, resizePayload))
                        } catch (e: Exception) {
                            onLog("Failed to send initial handshake/resize: ${e.message}")
                        }

                        // Start 30-second heartbeat loop
                        startHeartbeatLoop(wsSession)

                        // Message processing loop
                        try {
                            for (frame in wsSession.incoming) {
                                handleIncomingFrame(frame)
                            }
                            if (!isExplicitlyDisconnected) {
                                onLog("WebSocket closed unexpectedly by server")
                                connectionDroppedUnexpectedly = true
                                errorMessage = "WebSocket closed by server"
                            }
                        } catch (e: ClosedReceiveChannelException) {
                            if (!isExplicitlyDisconnected) {
                                onLog("WebSocket closed unexpectedly: ${e.message}")
                                connectionDroppedUnexpectedly = true
                                errorThrowable = e
                                errorMessage = "WebSocket closed: ${e.message}"
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            if (!isExplicitlyDisconnected) {
                                onLog("Receive error: ${e.message}")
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
                            onLog("Connection failed: ${e.message}")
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

                        val delayMs = currentBackoffMs
                        currentBackoffMs = (currentBackoffMs * BACKOFF_MULTIPLIER).toLong().coerceAtMost(MAX_BACKOFF_MS)

                        onLog("Reconnecting in ${delayMs}ms (attempt ${_reconnectAttempts.value})...")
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
                val payload = if (bytes.size > 1) bytes.copyOfRange(1, bytes.size) else ByteArray(0)

                when (commandByte) {
                    ServerCommand.OUTPUT, '0'.code.toByte() -> {
                        _outputFlow.emit(payload)
                    }
                    ServerCommand.SET_WINDOW_TITLE, '1'.code.toByte() -> {
                        val title = payload.decodeToString()
                        _titleFlow.value = title
                    }
                    ServerCommand.SET_PREFERENCES, '2'.code.toByte() -> {
                        // Optional preferences JSON from server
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
                        _outputFlow.emit(payload.encodeToByteArray())
                    }
                    '1' -> {
                        _titleFlow.value = payload
                    }
                }
            }
            else -> {
                // Ping/Pong/Close frames handled by Ktor
            }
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
                    try {
                        // Send ClientCommand.INPUT with empty payload to act as keepalive
                        wsSession.send(Frame.Binary(true, ClientCommand.INPUT.encodeToByteArray()))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (isActive && !isExplicitlyDisconnected) {
                            onLog("Heartbeat failed: ${e.message}")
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
            val payload = (ClientCommand.INPUT + data).encodeToByteArray()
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
            bytes.copyInto(payload, destinationOffset = 1)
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
        terminalCols = cols
        terminalRows = rows
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            val json = """{"columns":$cols,"rows":$rows}"""
            val payload = (ClientCommand.RESIZE_TERMINAL + json).encodeToByteArray()
            wsSession.send(Frame.Binary(true, payload))
        } catch (_: Exception) {
        }
    }

    /**
     * Pauses output from the terminal PTY (flow control).
     */
    suspend fun sendPause() {
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            wsSession.send(Frame.Binary(true, ClientCommand.PAUSE.encodeToByteArray()))
        } catch (_: Exception) {
        }
    }

    /**
     * Resumes output from the terminal PTY (flow control).
     */
    suspend fun sendResume() {
        val wsSession = session ?: return
        if (_connectionState.value != ConnectionState.Connected) return
        try {
            wsSession.send(Frame.Binary(true, ClientCommand.RESUME.encodeToByteArray()))
        } catch (_: Exception) {
        }
    }

    /**
     * Fetches available workspaces using this client's configured proxyHostUrl and credentials.
     */
    suspend fun fetchAvailableWorkspaces(): List<String> = fetchAvailableWorkspaces(proxyHostUrl, basicUser, basicPass, client, onLog)

    /**
     * Fetches available workspaces and remote session statuses using this client's host and credentials.
     */
    suspend fun fetchWorkspaceDiscovery(): WorkspaceDiscoveryResult =
        fetchWorkspaceDiscovery(proxyHostUrl, basicUser, basicPass, client, onLog)

    /**
     * Restarts the remote agent session for [workspaceId] (defaults to this client's workspace).
     */
    suspend fun restartSession(workspaceId: String = this.workspaceId): Boolean =
        restartSession(proxyHostUrl, workspaceId, basicUser, basicPass, client, onLog)
}
