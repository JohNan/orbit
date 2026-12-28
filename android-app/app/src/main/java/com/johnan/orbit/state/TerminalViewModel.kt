package com.johnan.orbit.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.johnan.orbit.network.ConnectionState
import com.johnan.orbit.network.KittyImageDigestCalculator
import com.johnan.orbit.network.NetworkMonitor
import com.johnan.orbit.network.RemoteSessionStatus
import com.johnan.orbit.network.WorkspaceClient
import com.johnan.orbit.notification.BackgroundMonitorController
import com.johnan.orbit.notification.BackgroundMonitorSummary
import com.johnan.orbit.notification.NoOpBackgroundMonitorController
import com.johnan.orbit.notification.SessionNotificationManager
import com.johnan.orbit.ui.AgentState
import com.johnan.orbit.ui.OrbitDeepLinkParser
import com.johnan.terminal.core.ArrowDirection
import com.johnan.terminal.core.AttentionEvent
import com.johnan.terminal.core.ConnectionHealth
import com.johnan.terminal.core.Osc52Policy
import com.johnan.terminal.core.TerminalEmulator
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalUiState
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Represents an active terminal workspace session containing its emulator and network client.
 */
class WorkspaceSession(
    val workspaceId: String,
    val emulator: TerminalEmulator,
    val client: WorkspaceClient,
    val title: StateFlow<String?>,
    val connectionState: StateFlow<ConnectionState>,
    val screenState: StateFlow<TerminalScreenState>,
    private val onSendInput: (String) -> Unit,
    private val onResize: (Int, Int) -> Unit,
) {
    /**
     * Sends user keyboard input to this workspace.
     */
    fun sendInput(data: String) {
        onSendInput(data)
    }

    /**
     * Sends pasted text to this workspace, applying bracketed paste framing if active.
     */
    fun paste(text: String) {
        val payload =
            if (emulator.bracketedPasteModeEnabled) {
                "\u001B[200~$text\u001B[201~"
            } else {
                text
            }
        onSendInput(payload)
    }

    /**
     * Resizes this workspace emulator and notifies the backend PTY.
     */
    fun resize(
        rows: Int,
        cols: Int,
    ) {
        onResize(rows, cols)
    }

    /**
     * Reconnects the underlying WebSocket client.
     */
    fun reconnect() {
        client.connect()
    }

    /**
     * Disconnects the underlying WebSocket client.
     */
    fun disconnect() {
        client.disconnect()
    }
}

/**
 * ViewModel managing active workspace sessions, settings, and connecting
 * `:terminal-core` [TerminalEmulator] state to [WorkspaceClient] network instances.
 */
class TerminalViewModel(
    private val settingsRepository: SettingsRepository,
    private val httpClient: HttpClient = WorkspaceClient.createDefaultHttpClient(),
    private val notificationManager: SessionNotificationManager? = null,
    private val parserDispatcherFactory: () -> CoroutineDispatcher = {
        @OptIn(ExperimentalCoroutinesApi::class)
        Dispatchers.Default.limitedParallelism(1)
    },
    private val clientFactory: (
        (
            workspaceId: String,
            proxyHostUrl: String,
            basicUser: String?,
            basicPass: String?,
        ) -> WorkspaceClient
    )? = null,
    private val networkMonitor: NetworkMonitor? = null,
    private val backgroundMonitorController: BackgroundMonitorController = NoOpBackgroundMonitorController,
) : ViewModel() {
    // Per-workspace resize debouncing state
    private val resizeDebounceMs = 250L
    private val resizeJobs = mutableMapOf<String, Job>()
    private val lastSentDimensions = mutableMapOf<String, Pair<Int, Int>>()

    // Map of active workspace IDs to their corresponding WorkspaceSession
    private val _workspaces = MutableStateFlow<Map<String, WorkspaceSession>>(emptyMap())
    val workspaces: StateFlow<Map<String, WorkspaceSession>> = _workspaces.asStateFlow()

    // Currently focused / active workspace ID
    private val _activeWorkspaceId = MutableStateFlow<String?>(null)
    val activeWorkspaceId: StateFlow<String?> = _activeWorkspaceId.asStateFlow()

    private var isInitialized = false
    private var pendingWorkspaceId: String? = null

    // Measured character cell pixel dimensions for CSI 14 t / 16 t and Kitty Graphics placement sizing
    private var cellWidthPx: Int = 8
    private var cellHeightPx: Int = 16

    // Attention state tracking per workspace
    private val _attentionMap = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val attentionMap: StateFlow<Map<String, Boolean>> = _attentionMap.asStateFlow()

    // Live agent state parsed from terminal window titles per workspace
    private val _agentStateMap = MutableStateFlow<Map<String, AgentState>>(emptyMap())
    val agentStateMap: StateFlow<Map<String, AgentState>> = _agentStateMap.asStateFlow()

    // Live current working directory reported via OSC 7 / OSC 9;9 per workspace
    private val _cwdMap = MutableStateFlow<Map<String, String>>(emptyMap())
    val cwdMap: StateFlow<Map<String, String>> = _cwdMap.asStateFlow()

    private var networkMonitorJob: Job? = null

    private class SessionRuntime(
        val job: Job,
        val scope: CoroutineScope,
        val parserDispatcher: CoroutineDispatcher,
    )

    private val sessionRuntimes = mutableMapOf<String, SessionRuntime>()

    internal fun hasActiveSessionJob(workspaceId: String): Boolean = sessionRuntimes[workspaceId]?.job?.isActive == true

    // OSC 52 clipboard events emitted from the active foreground workspace
    private val _clipboardEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val clipboardEvents: SharedFlow<String> = _clipboardEvents.asSharedFlow()

    // Application foreground / background state
    private val _isAppForegrounded = MutableStateFlow(true)
    val isAppForegrounded: StateFlow<Boolean> = _isAppForegrounded.asStateFlow()

    // Combined settings state flow
    val settings: StateFlow<TerminalSettings> =
        settingsRepository.settingsFlow.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = TerminalSettings(),
        )

    // Discovered available workspaces from server REST discovery endpoint
    private val _availableWorkspaces = MutableStateFlow<List<String>>(emptyList())
    val availableWorkspaces: StateFlow<List<String>> = _availableWorkspaces.asStateFlow()

    // Discovered remote session statuses keyed by workspace ID
    private val _remoteSessions = MutableStateFlow<Map<String, RemoteSessionStatus>>(emptyMap())
    val remoteSessions: StateFlow<Map<String, RemoteSessionStatus>> = _remoteSessions.asStateFlow()

    // Loading state for workspaces discovery
    private val _isLoadingWorkspaces = MutableStateFlow(false)
    val isLoadingWorkspaces: StateFlow<Boolean> = _isLoadingWorkspaces.asStateFlow()

    // Active session flow
    val activeSession: StateFlow<WorkspaceSession?> =
        combine(_activeWorkspaceId, _workspaces) { activeId, workspaceMap ->
            activeId?.let { workspaceMap[it] }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null,
        )

    // TerminalScreenState of the active session
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeTerminalScreenState: StateFlow<TerminalScreenState?> =
        activeSession
            .flatMapLatest { session ->
                session?.screenState ?: flowOf(null)
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = null,
            )

    // Maps the active session to TerminalUiState from :terminal-core
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<TerminalUiState> =
        activeSession
            .flatMapLatest { session ->
                if (session == null) {
                    flowOf(TerminalUiState.Disconnected)
                } else {
                    combine(
                        session.screenState,
                        session.connectionState,
                        session.title,
                    ) { screenState, connState, title ->
                        val health =
                            when (connState) {
                                is ConnectionState.Connected -> ConnectionHealth.Healthy
                                is ConnectionState.Connecting -> ConnectionHealth.Degraded("Connecting...")
                                is ConnectionState.Reconnecting -> ConnectionHealth.Degraded("Reconnecting...")
                                is ConnectionState.Error -> ConnectionHealth.Lost(connState.message, canReconnect = true)
                                is ConnectionState.Disconnected ->
                                    ConnectionHealth.Lost(
                                        "Disconnected",
                                        canReconnect = true,
                                    )
                            }

                        TerminalUiState.Active(
                            hostId = session.workspaceId,
                            hostName = session.workspaceId,
                            terminalState = screenState,
                            connecting =
                                connState is ConnectionState.Connecting ||
                                    connState is ConnectionState.Reconnecting,
                            connectionError = if (connState is ConnectionState.Error) connState.message else null,
                            connectionHealth = health,
                        )
                    }
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = TerminalUiState.Disconnected,
            )

    init {
        // Ordered startup: migrate credentials, load persisted settings, open tabs, then collect live updates
        viewModelScope.launch {
            settingsRepository.migratePlaintextCredentialsIfNeeded()
            val initialSettings = settingsRepository.settingsFlow.first()

            val openWorkspaces =
                initialSettings.openWorkspaces
                    .map { it.trim().ifEmpty { "default" } }
                    .distinct()
                    .takeIf { it.isNotEmpty() }
                    ?: listOf("default")
            val savedActive = initialSettings.activeWorkspace?.trim()?.takeIf { it.isNotEmpty() }
            val pending = pendingWorkspaceId
            pendingWorkspaceId = null
            val finalOpenWorkspaces =
                if (pending != null && !openWorkspaces.contains(pending)) {
                    openWorkspaces + pending
                } else {
                    openWorkspaces
                }
            val resolvedActiveId =
                pending
                    ?: if (savedActive != null && finalOpenWorkspaces.contains(savedActive)) {
                        savedActive
                    } else {
                        finalOpenWorkspaces.firstOrNull()
                    }

            finalOpenWorkspaces.forEach { wsId ->
                openWorkspaceInternal(
                    workspaceId = wsId,
                    initialSettings = initialSettings,
                    startPaused = !initialSettings.notificationsEnabled && wsId != resolvedActiveId,
                )
            }

            _activeWorkspaceId.value = resolvedActiveId
            resolvedActiveId?.let { activeId ->
                _workspaces.value[activeId]?.emulator?.reportFocusChanged(true)
            }
            isInitialized = true
            if (pending != null && (!openWorkspaces.contains(pending) || savedActive != pending)) {
                saveState()
            }
            pendingWorkspaceId?.let { nextPending ->
                pendingWorkspaceId = null
                openOrFocusWorkspace(nextPending)
            }

            refreshAvailableWorkspaces(initialSettings)

            var lastSettings = initialSettings
            settingsRepository.settingsFlow.collect { newSettings ->
                val newUrl = newSettings.proxyHostUrl
                val newUser = newSettings.httpBasicUser
                val newPass = newSettings.httpBasicPass
                val urlChangedGlobal = newUrl != lastSettings.proxyHostUrl
                val authChangedGlobal =
                    newUser != lastSettings.httpBasicUser || newPass != lastSettings.httpBasicPass
                if (urlChangedGlobal || authChangedGlobal) {
                    _workspaces.value.values.forEach { session ->
                        val sessionUrlChanged = session.client.proxyHostUrl != newUrl
                        val sessionAuthChanged =
                            session.client.basicUser != newUser || session.client.basicPass != newPass
                        if (sessionUrlChanged || sessionAuthChanged) {
                            if (sessionUrlChanged) {
                                session.client.resetSyncState()
                            }
                            session.client.proxyHostUrl = newUrl
                            session.client.basicUser = newUser
                            session.client.basicPass = newPass
                            session.client.disconnect()
                            session.client.connect()
                        }
                    }
                    refreshAvailableWorkspaces(newSettings)
                }

                if (lastSettings.notificationsEnabled != newSettings.notificationsEnabled) {
                    val activeId = _activeWorkspaceId.value
                    val appForegrounded = _isAppForegrounded.value
                    _workspaces.value.values.forEach { session ->
                        if (newSettings.notificationsEnabled) {
                            viewModelScope.launch {
                                session.client.sendResume()
                            }
                        } else {
                            val isCurrentActive = session.workspaceId == activeId && appForegrounded
                            if (!isCurrentActive) {
                                viewModelScope.launch {
                                    session.client.sendPause()
                                }
                            }
                        }
                    }
                }
                lastSettings = newSettings
            }
        }

        networkMonitorJob =
            networkMonitor?.let { monitor ->
                viewModelScope.launch {
                    monitor.networkAvailableEvents.collect {
                        _workspaces.value.values.forEach { session ->
                            session.client.onNetworkAvailable()
                        }
                    }
                }
            }

        viewModelScope.launch {
            combine(settings, _workspaces, _agentStateMap) { s, wsMap, agentMap ->
                val shouldRun = s.notificationsEnabled && s.backgroundMonitorEnabled && wsMap.isNotEmpty()
                var workingCount = 0
                var waitingCount = 0
                var errorCount = 0
                for (id in wsMap.keys) {
                    when (agentMap[id]) {
                        AgentState.WORKING,
                        AgentState.THINKING,
                        AgentState.TOOL_USE,
                        AgentState.REVIEWING,
                        AgentState.STARTING,
                        -> workingCount++
                        AgentState.WAITING -> waitingCount++
                        AgentState.ERROR -> errorCount++
                        AgentState.IDLE, null -> Unit
                    }
                }
                shouldRun to
                    BackgroundMonitorSummary(
                        openCount = wsMap.size,
                        workingCount = workingCount,
                        waitingCount = waitingCount,
                        errorCount = errorCount,
                    )
            }.distinctUntilChanged()
                .collect { (shouldRun, summary) ->
                    backgroundMonitorController.syncState(shouldRun, summary)
                }
        }
    }

    /**
     * Refreshes the list of available workspaces and remote session statuses from `/api/workspaces`.
     */
    fun refreshAvailableWorkspaces() {
        refreshAvailableWorkspaces(settings.value)
    }

    private fun refreshAvailableWorkspaces(targetSettings: TerminalSettings) {
        viewModelScope.launch {
            _isLoadingWorkspaces.value = true
            try {
                val discovery =
                    WorkspaceClient.fetchWorkspaceDiscovery(
                        baseUrl = targetSettings.proxyHostUrl,
                        user = targetSettings.httpBasicUser,
                        pass = targetSettings.httpBasicPass,
                        client = httpClient,
                    )
                _availableWorkspaces.value = discovery.workspaces
                _remoteSessions.value = discovery.sessions
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                _availableWorkspaces.value = emptyList()
                _remoteSessions.value = emptyMap()
            } finally {
                _isLoadingWorkspaces.value = false
            }
        }
    }

    /**
     * Restarts the remote agent session for [workspaceId], clears local attention,
     * reconnects any open WebSocket client for that workspace, and refreshes discovery.
     */
    fun restartWorkspaceSession(workspaceId: String) {
        val cleanId = workspaceId.trim().ifEmpty { "default" }
        viewModelScope.launch {
            val currentSettings = settings.value
            val restarted =
                WorkspaceClient.restartSession(
                    baseUrl = currentSettings.proxyHostUrl,
                    workspaceId = cleanId,
                    user = currentSettings.httpBasicUser,
                    pass = currentSettings.httpBasicPass,
                    client = httpClient,
                )
            if (restarted) {
                clearAttention(cleanId)
                _workspaces.value[cleanId]?.client?.let { client ->
                    client.resetSyncState()
                    client.disconnect()
                    client.connect()
                }
                refreshAvailableWorkspaces()
            }
        }
    }

    private fun saveState() {
        val openWorkspaces = _workspaces.value.keys.toList()
        val activeId = _activeWorkspaceId.value
        viewModelScope.launch {
            settingsRepository.saveWorkspaceState(openWorkspaces, activeId)
        }
    }

    /**
     * Internal method to open a workspace without saving state.
     */
    private fun openWorkspaceInternal(
        workspaceId: String,
        initialSettings: TerminalSettings = settings.value,
        startPaused: Boolean = false,
    ) {
        val cleanId = workspaceId.trim().ifEmpty { "default" }
        if (_workspaces.value.containsKey(cleanId)) {
            switchWorkspaceInternal(cleanId)
            return
        }

        val proxyUrl = initialSettings.proxyHostUrl
        val basicUser = initialSettings.httpBasicUser
        val basicPass = initialSettings.httpBasicPass

        sessionRuntimes.remove(cleanId)?.job?.cancel()
        val sessionJob = SupervisorJob(viewModelScope.coroutineContext[Job])
        val sessionScope = CoroutineScope(viewModelScope.coroutineContext + sessionJob)
        val tabParserDispatcher = parserDispatcherFactory()
        sessionRuntimes[cleanId] = SessionRuntime(sessionJob, sessionScope, tabParserDispatcher)

        // Initialize terminal emulator from :terminal-core
        lateinit var client: WorkspaceClient
        val emulator =
            TerminalEmulator(
                config =
                    com.johnan.terminal.core.terminalConfig {
                        initialRows = 24
                        initialCols = 80
                        kittyGraphicsEnabled = true
                        maxImageMemoryBytes = 32 * 1024 * 1024
                        osc52Policy = Osc52Policy.ALWAYS_ALLOW
                    },
                onTerminalResponse = { response ->
                    viewModelScope.launch {
                        client.sendInput(response)
                    }
                },
            )
        emulator.setCellDimensionsPx(cellWidthPx, cellHeightPx)

        // Initialize Ktor WebSocket client
        val digestCalculator = KittyImageDigestCalculator()
        client =
            clientFactory?.invoke(cleanId, proxyUrl, basicUser, basicPass)
                ?: WorkspaceClient(
                    workspaceId = cleanId,
                    proxyHostUrl = proxyUrl,
                    basicUser = basicUser,
                    basicPass = basicPass,
                    client = httpClient,
                    coroutineScope = viewModelScope,
                    cachedImagesProvider = {
                        digestCalculator.computeCachedDigests(emulator.screenState.value.images)
                    },
                )

        // Connect output callback: WorkspaceClient -> TerminalEmulator (offloaded to per-tab single-threaded dispatcher)
        sessionScope.launch(tabParserDispatcher) {
            try {
                client.outputFlow.collect { outputBytes ->
                    try {
                        emulator.processOutput(outputBytes)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Isolate processing errors so one broken terminal tab doesn't crash sibling tabs
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Isolate flow collection errors per tab
            }
        }

        // Connect attention event callback: TerminalEmulator -> SessionNotificationManager & UI state
        sessionScope.launch {
            try {
                emulator.attentionEvents.collect { event ->
                    val isForegrounded = _isAppForegrounded.value
                    val isActive = _activeWorkspaceId.value == cleanId
                    if (!isForegrounded || !isActive) {
                        _attentionMap.update { it + (cleanId to true) }
                        val (title, message) =
                            when (event) {
                                is AttentionEvent.Bell -> {
                                    "Session Alert: $cleanId" to "Session '$cleanId' requested attention."
                                }
                                is AttentionEvent.Notification -> {
                                    val t = event.title.ifBlank { "Session Alert: $cleanId" }
                                    t to event.message
                                }
                            }
                        notificationManager?.showSessionAttentionNotification(
                            workspaceId = cleanId,
                            title = title,
                            message = message,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Isolate attention flow collection per tab
            }
        }

        // Connect window title updates: TerminalEmulator -> AgentState per workspace tab
        sessionScope.launch {
            try {
                emulator.windowTitle.collect { rawTitle ->
                    val parsed = AgentState.fromWindowTitle(rawTitle)
                    _agentStateMap.update { current ->
                        if (parsed != null) {
                            current + (cleanId to parsed)
                        } else {
                            current - cleanId
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Isolate title flow collection per tab
            }
        }

        // Connect OSC 52 clipboard events: TerminalEmulator -> clipboardEvents
        sessionScope.launch {
            try {
                emulator.clipboardEvents.collect { text ->
                    if (text.isNotEmpty() && _activeWorkspaceId.value == cleanId && _isAppForegrounded.value) {
                        _clipboardEvents.tryEmit(text)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Isolate clipboard flow collection per tab
            }
        }

        // Connect CWD updates: TerminalEmulator -> cwdMap per workspace tab
        sessionScope.launch {
            try {
                emulator.currentWorkingDirectory.collect { cwd ->
                    _cwdMap.update { current ->
                        val trimmed = cwd?.trim()
                        if (!trimmed.isNullOrEmpty()) {
                            current + (cleanId to trimmed)
                        } else {
                            current - cleanId
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Isolate CWD flow collection per tab
            }
        }

        val session =
            WorkspaceSession(
                workspaceId = cleanId,
                emulator = emulator,
                client = client,
                title = client.titleFlow,
                connectionState = client.connectionState,
                screenState = emulator.screenState,
                onSendInput = { input ->
                    viewModelScope.launch {
                        client.sendInput(input)
                    }
                },
                onResize = { rows, cols ->
                    sessionScope.launch(tabParserDispatcher) {
                        emulator.resize(rows, cols)
                        client.sendResize(cols, rows)
                    }
                },
            )

        if (startPaused) {
            client.setDesiredPaused(true)
        }
        emulator.reportFocusChanged(false)

        // Start connection
        client.connect()

        _workspaces.value = _workspaces.value + (cleanId to session)
    }

    /**
     * Opens [workspaceId] if it is not yet open, or focuses it if it already exists.
     * Defers execution until initial workspace restoration completes on cold start.
     */
    fun openOrFocusWorkspace(workspaceId: String) {
        val cleanId = OrbitDeepLinkParser.sanitizeWorkspaceId(workspaceId) ?: return
        if (!isInitialized) {
            pendingWorkspaceId = cleanId
            return
        }
        if (_workspaces.value.containsKey(cleanId)) {
            switchWorkspace(cleanId)
        } else {
            openWorkspace(cleanId)
            refreshAvailableWorkspaces()
        }
    }

    /**
     * Opens and connects a workspace session for the given [workspaceId].
     */
    fun openWorkspace(workspaceId: String) {
        openWorkspaceInternal(workspaceId)
        switchWorkspace(workspaceId.trim().ifEmpty { "default" })
        saveState()
    }

    /**
     * Internal method to switch the active workspace without saving state.
     */
    private fun switchWorkspaceInternal(workspaceId: String) {
        val currentId = _activeWorkspaceId.value
        if (currentId == workspaceId) return

        val currentSession = currentId?.let { _workspaces.value[it] }
        val newSession = _workspaces.value[workspaceId]

        if (newSession != null) {
            currentSession?.emulator?.reportFocusChanged(false)
            newSession.emulator.reportFocusChanged(true)
            // Pause background session if notifications are disabled
            viewModelScope.launch {
                if (!settings.value.notificationsEnabled) {
                    currentSession?.client?.sendPause()
                }
                newSession.client.sendResume()
            }
            _activeWorkspaceId.value = workspaceId
            _attentionMap.update { it - workspaceId }
            notificationManager?.clearSessionNotification(workspaceId)
        }
    }

    /**
     * Switches the active workspace, pausing background PTY and resuming the foreground PTY.
     */
    fun switchWorkspace(workspaceId: String) {
        switchWorkspaceInternal(workspaceId)
        saveState()
    }

    /**
     * Clears attention flag and dismisses any active system notifications for the workspace.
     */
    fun clearAttention(workspaceId: String) {
        _attentionMap.update { it - workspaceId }
        notificationManager?.clearSessionNotification(workspaceId)
    }

    /**
     * Pauses the active workspace server stream when the application is backgrounded.
     */
    fun pauseActiveWorkspace() {
        _isAppForegrounded.value = false
        val targetId = _activeWorkspaceId.value ?: return
        val session = _workspaces.value[targetId] ?: return
        session.emulator.reportFocusChanged(false)
        if (settings.value.notificationsEnabled) {
            // Keep workspace resumed to receive background attention events/notifications
            return
        }
        viewModelScope.launch {
            session.client.sendPause()
        }
    }

    /**
     * Resumes the active workspace server stream when the application is foregrounded.
     */
    fun resumeActiveWorkspace() {
        _isAppForegrounded.value = true
        val targetId = _activeWorkspaceId.value ?: return
        _attentionMap.update { it - targetId }
        notificationManager?.clearSessionNotification(targetId)
        val session = _workspaces.value[targetId] ?: return
        session.emulator.reportFocusChanged(true)
        viewModelScope.launch {
            session.client.sendResume()
        }
    }

    /**
     * Closes and cleans up a workspace session.
     */
    fun closeWorkspace(workspaceId: String) {
        val session = _workspaces.value[workspaceId] ?: return
        resizeJobs.remove(workspaceId)?.cancel()
        lastSentDimensions.remove(workspaceId)
        session.disconnect()
        sessionRuntimes.remove(workspaceId)?.job?.cancel()
        _attentionMap.update { it - workspaceId }
        _agentStateMap.update { it - workspaceId }
        _cwdMap.update { it - workspaceId }
        notificationManager?.clearSessionNotification(workspaceId)

        val updated = _workspaces.value.toMutableMap()
        updated.remove(workspaceId)
        _workspaces.value = updated

        if (_activeWorkspaceId.value == workspaceId) {
            val nextId = updated.keys.firstOrNull()
            if (nextId != null) {
                switchWorkspaceInternal(nextId)
            } else {
                _activeWorkspaceId.value = null
            }
        }

        saveState()
    }

    /**
     * Sends keyboard input string to the active or specified workspace.
     */
    fun sendInput(
        input: String,
        workspaceId: String? = null,
    ) {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return
        val session = _workspaces.value[targetId] ?: return
        if (input.length > 1 && !input.startsWith('\u001B') && session.emulator.bracketedPasteModeEnabled) {
            session.paste(input)
        } else {
            session.sendInput(input)
        }
    }

    /**
     * Pastes text into the active or specified workspace, applying bracketed paste framing if active.
     */
    fun paste(
        text: String,
        workspaceId: String? = null,
    ) {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return
        val session = _workspaces.value[targetId] ?: return
        session.paste(text)
    }

    /**
     * Resizes the terminal grid (rows and columns) for the active or specified workspace.
     */
    fun resizeTerminal(
        rows: Int,
        cols: Int,
        workspaceId: String? = null,
    ) {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return
        _workspaces.value[targetId]?.client?.updateDesiredDimensions(cols, rows)
        resizeJobs.remove(targetId)?.cancel()
        resizeJobs[targetId] =
            viewModelScope.launch {
                delay(resizeDebounceMs)
                val session = _workspaces.value[targetId] ?: return@launch
                val dimensions = rows to cols
                if (lastSentDimensions[targetId] == dimensions) {
                    return@launch
                }
                lastSentDimensions[targetId] = dimensions
                session.resize(rows, cols)
            }
    }

    /**
     * Updates the measured character cell dimensions in pixels across all active workspace emulators
     * for CSI 14 t / CSI 16 t window geometry reports and Kitty Graphics Protocol cell placement mapping.
     */
    fun updateCellDimensions(
        widthPx: Int,
        heightPx: Int,
    ) {
        if (widthPx > 0 && heightPx > 0) {
            cellWidthPx = widthPx
            cellHeightPx = heightPx
            _workspaces.value.values.forEach { session ->
                session.emulator.setCellDimensionsPx(widthPx, heightPx)
            }
        }
    }

    /**
     * Handles arrow key navigation, supporting modifier keys and application cursor keys mode.
     */
    fun onArrowKey(
        direction: ArrowDirection,
        shift: Boolean = false,
        workspaceId: String? = null,
        alt: Boolean = false,
        ctrl: Boolean = false,
    ) {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return
        val session = _workspaces.value[targetId] ?: return

        val mod = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        val isAppCursor = session.emulator.applicationCursorKeysEnabled
        val finalChar =
            when (direction) {
                ArrowDirection.UP -> 'A'
                ArrowDirection.DOWN -> 'B'
                ArrowDirection.RIGHT -> 'C'
                ArrowDirection.LEFT -> 'D'
            }
        val escapeSequence =
            if (mod > 1) {
                "\u001b[1;${mod}$finalChar"
            } else if (isAppCursor) {
                "\u001bO$finalChar"
            } else {
                "\u001b[$finalChar"
            }
        session.sendInput(escapeSequence)
    }

    /**
     * Extracts output of the last executed command from semantic OSC 133 prompt markers.
     */
    fun extractLastCommandOutput(workspaceId: String? = null): String? {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return null
        val session = _workspaces.value[targetId] ?: return null
        return session.emulator.extractLastCommandOutput()
    }

    /**
     * Clears the terminal screen buffer.
     */
    fun clearTerminal(workspaceId: String? = null) {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return
        val session = _workspaces.value[targetId] ?: return
        val runtime = sessionRuntimes[targetId] ?: return
        runtime.scope.launch(runtime.parserDispatcher) {
            session.emulator.clear()
        }
    }

    /**
     * Resets the terminal screen buffer and attributes.
     */
    fun resetTerminal(workspaceId: String? = null) {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return
        val session = _workspaces.value[targetId] ?: return
        val runtime = sessionRuntimes[targetId] ?: return
        runtime.scope.launch(runtime.parserDispatcher) {
            session.emulator.reset()
        }
    }

    /**
     * Triggers a manual reconnect for the active or specified workspace.
     */
    fun reconnect(workspaceId: String? = null) {
        val targetId = workspaceId ?: _activeWorkspaceId.value ?: return
        val session = _workspaces.value[targetId] ?: return
        session.reconnect()
    }

    /**
     * Updates the Proxy Host URL setting.
     */
    fun updateProxyHostUrl(url: String) {
        viewModelScope.launch {
            settingsRepository.setProxyHostUrl(url)
        }
    }

    /**
     * Updates the HTTP Basic Auth credentials setting.
     */
    fun updateHttpBasicCredentials(
        user: String,
        pass: String,
    ) {
        viewModelScope.launch {
            settingsRepository.setHttpBasicCredentials(user, pass)
        }
    }

    /**
     * Updates the Terminal Theme setting.
     */
    fun updateTerminalTheme(theme: String) {
        viewModelScope.launch {
            settingsRepository.setTerminalTheme(theme)
        }
    }

    /**
     * Updates the Terminal Font Size setting.
     */
    fun updateFontSize(size: Float) {
        viewModelScope.launch {
            settingsRepository.setFontSize(size)
        }
    }

    /**
     * Atomically updates Proxy Host URL and HTTP Basic Auth credentials.
     */
    fun updateConnectionSettings(
        url: String,
        user: String,
        pass: String,
    ) {
        viewModelScope.launch {
            settingsRepository.updateConnectionSettings(url, user, pass)
        }
    }

    /**
     * Updates the Notifications Enabled setting.
     */
    fun updateNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setNotificationsEnabled(enabled)
        }
    }

    /**
     * Updates the Background Monitor Enabled setting.
     */
    fun updateBackgroundMonitorEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setBackgroundMonitorEnabled(enabled)
        }
    }

    override fun onCleared() {
        super.onCleared()
        resizeJobs.values.forEach { it.cancel() }
        resizeJobs.clear()
        lastSentDimensions.clear()
        networkMonitorJob?.cancel()
        networkMonitorJob = null
        networkMonitor?.stop()
        backgroundMonitorController.syncState(
            shouldRun = false,
            summary = BackgroundMonitorSummary(0, 0, 0, 0),
        )
        sessionRuntimes.values.forEach { it.job.cancel() }
        sessionRuntimes.clear()
        _workspaces.value.values.forEach { it.disconnect() }
        _workspaces.value = emptyMap()
        _cwdMap.value = emptyMap()
    }
}
