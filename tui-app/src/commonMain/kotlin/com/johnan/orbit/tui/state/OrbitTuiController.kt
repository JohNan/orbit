package com.johnan.orbit.tui.state

import com.johnan.orbit.tui.config.ThemeOption
import com.johnan.orbit.tui.config.TuiSettings
import com.johnan.orbit.tui.config.TuiSettingsRepository
import com.johnan.orbit.tui.network.ConnectionState
import com.johnan.orbit.tui.network.WorkspaceClient
import com.johnan.orbit.tui.network.WorkspaceDiscoveryResult
import com.johnan.orbit.tui.ui.resolveTabBarClick
import com.johnan.terminal.core.MouseTrackingMode
import com.johnan.terminal.core.Osc52Policy
import com.johnan.terminal.core.ScreenBuffer
import com.johnan.terminal.core.TerminalEmulator
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalSelection
import com.johnan.terminal.core.TerminalSelectionLogic
import com.johnan.terminal.core.terminalConfig
import com.johnan.terminal.tui.TuiEvent
import com.johnan.terminal.tui.TuiInputParser
import com.johnan.terminal.tui.TuiKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

private fun defaultMonotonicClock(): () -> Long {
    val mark = TimeSource.Monotonic.markNow()
    return { mark.elapsedNow().inWholeMilliseconds }
}

/**
 * Controller orchestrating state transitions, workspace sessions, input parsing,
 * keyboard shortcuts, modals, and screen buffers for Orbit Terminal TUI.
 */
class OrbitTuiController(
    private val settingsRepository: TuiSettingsRepository,
    initialSettings: TuiSettings = settingsRepository.load(),
    private val coroutineScope: CoroutineScope,
    private val clientFactory: (workspaceId: String, settings: TuiSettings) -> WorkspaceClient =
        { workspaceId, settings ->
            WorkspaceClient(
                workspaceId = workspaceId,
                proxyHostUrl = settings.serverUrl,
                basicUser = settings.httpBasicUser.takeIf { it.isNotBlank() },
                basicPass = settings.httpBasicPass.takeIf { it.isNotBlank() },
                cliType = "agy",
                coroutineScope = coroutineScope,
            )
        },
    private val workspaceLister: (suspend () -> List<String>)? = null,
    var onInputSent: ((workspaceId: String, data: String) -> Unit)? = null,
    private val workspaceDiscoveryLister: (suspend () -> WorkspaceDiscoveryResult)? = null,
    private val sessionRestarter: (suspend (String) -> Boolean)? = null,
    private val onCopyToClipboard: ((String) -> Unit)? = null,
    private val clockMs: () -> Long = defaultMonotonicClock(),
    private val statusNoticeDurationMs: Long = 2500L,
    hasTransientPassword: Boolean = false,
    persistedHttpBasicPass: String = if (hasTransientPassword) "" else initialSettings.httpBasicPass,
) {
    private var isPasswordTransient: Boolean = hasTransientPassword
    private var savedHttpBasicPass: String = persistedHttpBasicPass

    private class WorkspaceSession(
        val workspaceId: String,
        val emulator: TerminalEmulator,
        val client: WorkspaceClient,
        var jobs: List<Job> = emptyList(),
    )

    private val sessions = mutableMapOf<String, WorkspaceSession>()

    private var dragAnchorAbsRow: Int = 0
    private var dragAnchorCol: Int = 0
    private var dragStartViewportRow: Int = 0
    private var dragStartViewportCol: Int = 0
    private var hasDraggedSelection: Boolean = false
    private var lastClickMs: Long = 0L
    private var lastClickAbsRow: Int = -1
    private var lastClickCol: Int = -1
    private var clickStreak: Int = 0

    @Volatile
    private var statusNoticeJob: Job? = null

    @Volatile
    private var statusNoticeId: Long = 0L

    internal fun getEmulator(workspaceId: String): TerminalEmulator? = sessions[workspaceId]?.emulator

    private val _state: MutableStateFlow<OrbitTuiState>
    val state: StateFlow<OrbitTuiState>

    init {
        val initialWorkspaces = initialSettings.openWorkspaces.ifEmpty { listOf("default") }
        val initialActive = initialSettings.activeWorkspace.takeIf { it in initialWorkspaces } ?: initialWorkspaces.first()

        val initialTabs =
            initialWorkspaces.map { wsId ->
                WorkspaceTabState(
                    id = wsId,
                    name = wsId,
                    status = ConnectionStatus.CONNECTING,
                    terminalState = TerminalScreenState.from(ScreenBuffer(22, 80)),
                )
            }

        _state =
            MutableStateFlow(
                OrbitTuiState(
                    tabs = initialTabs,
                    activeWorkspaceId = initialActive,
                    settings = initialSettings,
                    terminalCols = 80,
                    terminalRows = 24,
                ),
            )
        state = _state.asStateFlow()

        // Create sessions and initiate connections
        initialTabs.forEach { tab ->
            createAndStartSession(tab.id, initialSettings)
        }
    }

    private fun getActiveSession(): WorkspaceSession? =
        _state.value.activeWorkspaceId?.let { sessions[it] } ?: sessions.values.firstOrNull()

    private fun createAndStartSession(
        workspaceId: String,
        settings: TuiSettings,
    ): WorkspaceSession {
        val emuCols = _state.value.terminalCols.coerceAtLeast(10)
        val emuRows = (_state.value.terminalRows - 2).coerceAtLeast(5)

        val client = clientFactory(workspaceId, settings)

        val emulator =
            TerminalEmulator(
                config =
                    terminalConfig {
                        initialRows = emuRows
                        initialCols = emuCols
                        maxScrollback = 1000
                        osc52Policy = Osc52Policy.ALWAYS_ALLOW
                        kittyGraphicsEnabled = true
                        maxImageMemoryBytes = 32 * 1024 * 1024
                    },
                onTerminalResponse = { response ->
                    onInputSent?.invoke(workspaceId, response)
                    coroutineScope.launch {
                        client.sendInput(response)
                    }
                },
            )

        val session =
            WorkspaceSession(
                workspaceId = workspaceId,
                emulator = emulator,
                client = client,
            )

        val jobs = mutableListOf<Job>()

        // 1. Connection status flow
        jobs.add(
            coroutineScope.launch {
                client.connectionState.collect { connState ->
                    _state.update { current ->
                        current.copy(
                            tabs =
                                current.tabs.map { tab ->
                                    if (tab.id == workspaceId) {
                                        when (connState) {
                                            ConnectionState.Connected ->
                                                tab.copy(
                                                    status = ConnectionStatus.CONNECTED,
                                                    connectionError = null,
                                                )
                                            ConnectionState.Connecting ->
                                                tab.copy(
                                                    status = ConnectionStatus.CONNECTING,
                                                    connectionError = tab.connectionError,
                                                )
                                            ConnectionState.Disconnected ->
                                                tab.copy(
                                                    status = ConnectionStatus.DISCONNECTED,
                                                    connectionError = null,
                                                )
                                            is ConnectionState.Error ->
                                                tab.copy(
                                                    status = ConnectionStatus.FAILED,
                                                    connectionError = connState.message,
                                                )
                                        }
                                    } else {
                                        tab
                                    }
                                },
                        )
                    }
                }
            },
        )

        // 2. Incoming terminal output flow
        jobs.add(
            coroutineScope.launch {
                client.outputFlow.collect { bytes ->
                    emulator.processOutput(bytes)
                }
            },
        )

        // 3. Window title flow
        jobs.add(
            coroutineScope.launch {
                client.titleFlow.collect { newTitle ->
                    if (!newTitle.isNullOrBlank()) {
                        _state.update { current ->
                            current.copy(
                                tabs =
                                    current.tabs.map { tab ->
                                        if (tab.id == workspaceId) tab.copy(title = newTitle) else tab
                                    },
                            )
                        }
                    }
                }
            },
        )

        // 4. Reactive terminal screen state flow
        jobs.add(
            coroutineScope.launch {
                emulator.screenState.collect { screenState ->
                    _state.update { current ->
                        current.copy(
                            tabs =
                                current.tabs.map { tab ->
                                    if (tab.id == workspaceId) tab.copy(terminalState = screenState) else tab
                                },
                        )
                    }
                }
            },
        )

        // 5. Attention events (Bell, Notification)
        jobs.add(
            coroutineScope.launch {
                emulator.attentionEvents.collect { _ ->
                    if (_state.value.activeWorkspaceId != workspaceId) {
                        _state.update { current ->
                            current.copy(
                                tabs =
                                    current.tabs.map { tab ->
                                        if (tab.id == workspaceId) tab.copy(hasAttention = true) else tab
                                    },
                            )
                        }
                    }
                }
            },
        )

        // 6. Remote OSC 52 clipboard events
        jobs.add(
            coroutineScope.launch {
                emulator.clipboardEvents.collect { text ->
                    if (workspaceId == _state.value.activeWorkspaceId && text.isNotEmpty()) {
                        copyTextToClipboard(text)
                    }
                }
            },
        )

        session.jobs = jobs
        sessions[workspaceId] = session

        // Connect client and send initial size
        client.connect()
        coroutineScope.launch {
            client.sendResize(emuCols, emuRows)
        }

        return session
    }

    /**
     * Resizes the TUI dimensions, updating viewport size and alerting emulators and server PTYs.
     */
    fun onTerminalResize(
        cols: Int,
        rows: Int,
    ) {
        val emuCols = cols.coerceAtLeast(10)
        val emuRows = (rows - 2).coerceAtLeast(5)

        _state.update { it.copy(terminalCols = cols, terminalRows = rows) }

        coroutineScope.launch {
            sessions.values.forEach { session ->
                session.emulator.resize(emuRows, emuCols)
                session.client.sendResize(emuCols, emuRows)
            }
        }
    }

    /**
     * Selects an active tab by [workspaceId] and clears its attention indicator.
     */
    fun selectTab(workspaceId: String) {
        hasDraggedSelection = false
        val previousId = _state.value.activeWorkspaceId
        if (previousId != null && previousId != workspaceId) {
            sessions[previousId]?.emulator?.reportFocusChanged(false)
            sessions[workspaceId]?.emulator?.reportFocusChanged(true)
        }
        _state.update { current ->
            current.copy(
                activeWorkspaceId = workspaceId,
                tabs =
                    current.tabs.map { tab ->
                        if (tab.id == workspaceId) {
                            tab.copy(hasAttention = false, scrollOffset = 0, isSelecting = false)
                        } else if (tab.isSelecting) {
                            tab.copy(isSelecting = false)
                        } else {
                            tab
                        }
                    },
            )
        }
    }

    private fun switchTabRelative(offset: Int) {
        val tabs = _state.value.tabs
        if (tabs.isEmpty()) return
        val currentIndex = tabs.indexOfFirst { it.id == _state.value.activeWorkspaceId }.coerceAtLeast(0)
        val nextIndex = (currentIndex + offset + tabs.size) % tabs.size
        selectTab(tabs[nextIndex].id)
    }

    private fun saveWorkspaceState(settings: TuiSettings) {
        val settingsToPersist =
            if (isPasswordTransient) {
                settings.copy(httpBasicPass = savedHttpBasicPass)
            } else {
                settings
            }
        settingsRepository.save(settingsToPersist)
    }

    /**
     * Opens a workspace tab, adding it to the open list if not already open.
     */
    fun openWorkspace(workspaceId: String) {
        val existing = _state.value.tabs.find { it.id == workspaceId }
        if (existing != null) {
            selectTab(workspaceId)
            return
        }

        createAndStartSession(workspaceId, _state.value.settings)

        val updatedState =
            _state.updateAndGet { current ->
                val updatedTabs =
                    current.tabs +
                        WorkspaceTabState(
                            id = workspaceId,
                            name = workspaceId,
                            status = ConnectionStatus.CONNECTING,
                            terminalState = TerminalScreenState.from(ScreenBuffer(22, 80)),
                        )
                val updatedOpen = current.settings.openWorkspaces + workspaceId
                val newSettings = current.settings.copy(openWorkspaces = updatedOpen, activeWorkspace = workspaceId)

                current.copy(
                    tabs = updatedTabs,
                    activeWorkspaceId = workspaceId,
                    settings = newSettings,
                )
            }
        saveWorkspaceState(updatedState.settings)
    }

    /**
     * Closes the active workspace tab and disposes its connection session.
     */
    fun closeActiveWorkspace() {
        hasDraggedSelection = false
        val activeId = _state.value.activeWorkspaceId ?: return
        val currentTabs = _state.value.tabs
        if (currentTabs.isEmpty()) return

        val session = sessions.remove(activeId)
        session?.jobs?.forEach { it.cancel() }
        session?.client?.disconnect()

        val newTabs = currentTabs.filter { it.id != activeId }
        if (newTabs.isEmpty()) {
            val fallbackId = "default"
            createAndStartSession(fallbackId, _state.value.settings)
            val fallbackTabs =
                listOf(
                    WorkspaceTabState(
                        id = fallbackId,
                        name = fallbackId,
                        status = ConnectionStatus.CONNECTING,
                        terminalState = TerminalScreenState.from(ScreenBuffer(22, 80)),
                    ),
                )
            val newSettings =
                _state.value.settings.copy(
                    openWorkspaces = listOf(fallbackId),
                    activeWorkspace = fallbackId,
                )
            saveWorkspaceState(newSettings)
            _state.update {
                it.copy(
                    tabs = fallbackTabs,
                    activeWorkspaceId = fallbackId,
                    settings = newSettings,
                )
            }
        } else {
            val nextActiveId = newTabs.first().id
            val newSettings =
                _state.value.settings.copy(
                    openWorkspaces = newTabs.map { it.id },
                    activeWorkspace = nextActiveId,
                )
            saveWorkspaceState(newSettings)
            _state.update {
                it.copy(
                    tabs = newTabs,
                    activeWorkspaceId = nextActiveId,
                    settings = newSettings,
                )
            }
        }
    }

    /**
     * Queries available workspaces and detached session statuses from the proxy REST API.
     */
    fun refreshAvailableWorkspaces() {
        coroutineScope.launch {
            try {
                val discovery =
                    when {
                        workspaceDiscoveryLister != null -> workspaceDiscoveryLister.invoke()
                        workspaceLister != null -> WorkspaceDiscoveryResult(workspaceLister.invoke())
                        else -> {
                            val client =
                                sessions.values.firstOrNull()?.client
                                    ?: WorkspaceClient(
                                        workspaceId = "discovery",
                                        proxyHostUrl = _state.value.settings.serverUrl,
                                        basicUser =
                                            _state.value.settings.httpBasicUser
                                                .takeIf { it.isNotBlank() },
                                        basicPass =
                                            _state.value.settings.httpBasicPass
                                                .takeIf { it.isNotBlank() },
                                        coroutineScope = coroutineScope,
                                    )
                            client.fetchWorkspaceDiscovery()
                        }
                    }
                _state.update { current ->
                    val modal = current.addWorkspaceModal
                    if (modal != null) {
                        current.copy(
                            addWorkspaceModal =
                                modal.copy(
                                    availableWorkspaces = discovery.workspaces,
                                    sessionStatuses = discovery.sessions,
                                    isLoading = false,
                                ),
                        )
                    } else {
                        current
                    }
                }
            } catch (_: Throwable) {
                _state.update { current ->
                    val modal = current.addWorkspaceModal
                    if (modal != null) {
                        current.copy(addWorkspaceModal = modal.copy(isLoading = false))
                    } else {
                        current
                    }
                }
            }
        }
    }

    /**
     * Restarts the active workspace's remote agent session, clears local attention,
     * and reconnects the WebSocket client cleanly.
     */
    fun restartActiveWorkspace() {
        val session = getActiveSession() ?: return
        val activeId = session.workspaceId
        coroutineScope.launch {
            val restarted =
                sessionRestarter?.invoke(activeId) ?: session.client.restartSession(activeId)
            if (restarted) {
                _state.update { current ->
                    current.copy(
                        tabs =
                            current.tabs.map { tab ->
                                if (tab.id == activeId) tab.copy(hasAttention = false) else tab
                            },
                    )
                }
                session.client.disconnect()
                session.client.connect()
            }
        }
    }

    private fun reconnectAllSessions(newSettings: TuiSettings) {
        _state.update { current ->
            current.copy(
                tabs = current.tabs.map { it.copy(connectionError = null) },
            )
        }
        sessions.values.forEach { session ->
            session.client.disconnect()
            session.client.proxyHostUrl = newSettings.serverUrl
            session.client.basicUser = newSettings.httpBasicUser.takeIf { it.isNotBlank() }
            session.client.basicPass = newSettings.httpBasicPass.takeIf { it.isNotBlank() }
            session.client.connect()
        }
    }

    private fun updateTabScrollOffset(
        workspaceId: String,
        offset: Int,
    ) {
        _state.update { current ->
            current.copy(
                tabs =
                    current.tabs.map { tab ->
                        if (tab.id == workspaceId) tab.copy(scrollOffset = offset) else tab
                    },
            )
        }
    }

    private fun resetActiveTabScrollOffset() {
        _state.value.activeWorkspaceId?.let { updateTabScrollOffset(it, 0) }
    }

    /**
     * Copies [text] via [onCopyToClipboard] and displays a transient status bar notice.
     */
    fun copyTextToClipboard(text: String) {
        if (text.isEmpty()) return
        onCopyToClipboard?.invoke(text)
        val unit = if (text.length == 1) "char" else "chars"
        val notice = "Copied ${text.length} $unit"
        val noticeId = ++statusNoticeId
        _state.update { it.copy(statusNotice = notice) }
        statusNoticeJob?.cancel()
        if (statusNoticeDurationMs > 0) {
            statusNoticeJob =
                coroutineScope.launch {
                    delay(statusNoticeDurationMs)
                    if (statusNoticeId == noticeId) {
                        _state.update { current ->
                            if (current.statusNotice == notice) current.copy(statusNotice = null) else current
                        }
                    }
                }
        }
    }

    /**
     * Extracts and copies the active tab's text selection to the clipboard, returning `true` if copied.
     */
    fun copyActiveSelection(): Boolean {
        val activeTab = _state.value.activeTab ?: return false
        val sel = activeTab.selection ?: return false
        val text = sel.extractText(activeTab.terminalState)
        return if (text.isNotEmpty()) {
            copyTextToClipboard(text)
            true
        } else {
            false
        }
    }

    /**
     * Clears any active or in-progress text selection on [workspaceId].
     */
    fun clearTabSelection(workspaceId: String? = _state.value.activeWorkspaceId) {
        val targetId = workspaceId ?: return
        _state.update { current ->
            current.copy(
                tabs =
                    current.tabs.map { tab ->
                        if (tab.id == targetId && (tab.selection != null || tab.isSelecting)) {
                            tab.copy(selection = null, isSelecting = false)
                        } else {
                            tab
                        }
                    },
            )
        }
    }

    private fun updateTabSelection(
        workspaceId: String,
        selection: TerminalSelection?,
        isSelecting: Boolean,
    ) {
        _state.update { current ->
            current.copy(
                tabs =
                    current.tabs.map { tab ->
                        if (tab.id == workspaceId) {
                            tab.copy(selection = selection, isSelecting = isSelecting)
                        } else {
                            tab
                        }
                    },
            )
        }
    }

    /**
     * Opens the Add Workspace modal and initiates discovery of available workspaces.
     */
    fun openAddWorkspaceModal() {
        hasDraggedSelection = false
        _state.update {
            it.copy(
                tabs = it.tabs.map { tab -> if (tab.isSelecting) tab.copy(isSelecting = false) else tab },
                addWorkspaceModal =
                    AddWorkspaceModalState(
                        customName = "",
                        isLoading = true,
                    ),
            )
        }
        refreshAvailableWorkspaces()
    }

    /**
     * Opens the Settings modal initialized with current settings.
     */
    fun openSettingsModal() {
        hasDraggedSelection = false
        val s = _state.value.settings
        _state.update {
            it.copy(
                tabs = it.tabs.map { tab -> if (tab.isSelecting) tab.copy(isSelecting = false) else tab },
                settingsModal =
                    SettingsModalState(
                        serverUrl = s.serverUrl,
                        basicUser = s.httpBasicUser,
                        basicPass = s.httpBasicPass,
                        theme = ThemeOption.fromId(s.theme),
                        focusedField = SettingsField.SERVER_URL,
                    ),
            )
        }
    }

    /**
     * Central event dispatcher handling input events, modal states, leader mode, and terminal forwarding.
     */
    fun handleEvent(
        event: TuiEvent,
        inputParser: TuiInputParser,
    ) {
        // 1. Settings Modal Active
        val settingsModal = _state.value.settingsModal
        if (settingsModal != null) {
            handleSettingsModalEvent(event, settingsModal)
            return
        }

        // 2. Add Workspace Modal Active
        val addModal = _state.value.addWorkspaceModal
        if (addModal != null) {
            handleAddWorkspaceModalEvent(event, addModal)
            return
        }

        // 3. Leader Mode Armed
        if (_state.value.isLeaderArmed) {
            if (event is TuiEvent.Key && event.eventType == 3) return
            _state.update { it.copy(isLeaderArmed = false) }
            handleLeaderEvent(event)
            return
        }

        // 4. Normal Terminal Mode
        handleNormalEvent(event, inputParser)
    }

    private fun handleSettingsModalEvent(
        event: TuiEvent,
        modal: SettingsModalState,
    ) {
        if (event !is TuiEvent.Key || event.eventType == 3) return

        when (event.key) {
            TuiKey.ESCAPE -> {
                _state.update { it.copy(settingsModal = null) }
            }
            TuiKey.TAB, TuiKey.DOWN -> {
                _state.update { it.copy(settingsModal = modal.copy(focusedField = modal.focusedField.next())) }
            }
            TuiKey.UP -> {
                _state.update { it.copy(settingsModal = modal.copy(focusedField = modal.focusedField.previous())) }
            }
            TuiKey.LEFT, TuiKey.RIGHT -> {
                when (modal.focusedField) {
                    SettingsField.THEME -> {
                        val allThemes = ThemeOption.entries
                        val curIdx = allThemes.indexOf(modal.theme)
                        val nextIdx =
                            if (event.key == TuiKey.RIGHT) {
                                (curIdx + 1) % allThemes.size
                            } else {
                                (curIdx - 1 + allThemes.size) % allThemes.size
                            }
                        _state.update { it.copy(settingsModal = modal.copy(theme = allThemes[nextIdx])) }
                    }
                    else -> {}
                }
            }
            TuiKey.BACKSPACE -> {
                val updatedModal =
                    when (modal.focusedField) {
                        SettingsField.SERVER_URL -> modal.copy(serverUrl = modal.serverUrl.dropLast(1))
                        SettingsField.BASIC_USER -> modal.copy(basicUser = modal.basicUser.dropLast(1))
                        SettingsField.BASIC_PASS -> modal.copy(basicPass = modal.basicPass.dropLast(1))
                        else -> modal
                    }
                _state.update { it.copy(settingsModal = updatedModal) }
            }
            TuiKey.CHAR -> {
                val ch = event.char ?: return
                if (!event.ctrl && !event.alt) {
                    val updatedModal =
                        when (modal.focusedField) {
                            SettingsField.SERVER_URL -> modal.copy(serverUrl = modal.serverUrl + ch)
                            SettingsField.BASIC_USER -> modal.copy(basicUser = modal.basicUser + ch)
                            SettingsField.BASIC_PASS -> modal.copy(basicPass = modal.basicPass + ch)
                            else -> modal
                        }
                    _state.update { it.copy(settingsModal = updatedModal) }
                }
            }
            TuiKey.ENTER -> {
                val curSettings = _state.value.settings
                val newSettings =
                    curSettings.copy(
                        serverUrl = modal.serverUrl,
                        httpBasicUser = modal.basicUser,
                        httpBasicPass = modal.basicPass,
                        theme = modal.theme.id,
                    )
                settingsRepository.save(newSettings)
                isPasswordTransient = false
                savedHttpBasicPass = newSettings.httpBasicPass
                val urlOrCredsChanged =
                    curSettings.serverUrl != newSettings.serverUrl ||
                        curSettings.httpBasicUser != newSettings.httpBasicUser ||
                        curSettings.httpBasicPass != newSettings.httpBasicPass
                if (urlOrCredsChanged) {
                    reconnectAllSessions(newSettings)
                }
                _state.update { it.copy(settings = newSettings, settingsModal = null) }
            }
            else -> {}
        }
    }

    private fun handleAddWorkspaceModalEvent(
        event: TuiEvent,
        modal: AddWorkspaceModalState,
    ) {
        if (event is TuiEvent.Key && event.eventType == 3) return

        val visibleRows = computeAddWorkspaceVisibleRows(_state.value.terminalRows, modal.availableWorkspaces.size)

        if (event is TuiEvent.Mouse) {
            if (event.wheelUp) {
                _state.update { it.copy(addWorkspaceModal = modal.withSelection(modal.selectedIndex - 1, visibleRows)) }
            } else if (event.wheelDown) {
                _state.update { it.copy(addWorkspaceModal = modal.withSelection(modal.selectedIndex + 1, visibleRows)) }
            }
            return
        }

        if (event !is TuiEvent.Key) return

        when (event.key) {
            TuiKey.ESCAPE -> {
                _state.update { it.copy(addWorkspaceModal = null) }
            }
            TuiKey.UP -> {
                _state.update {
                    it.copy(addWorkspaceModal = modal.withSelection(modal.selectedIndex - 1, visibleRows))
                }
            }
            TuiKey.DOWN -> {
                _state.update {
                    it.copy(addWorkspaceModal = modal.withSelection(modal.selectedIndex + 1, visibleRows))
                }
            }
            TuiKey.PAGE_UP -> {
                _state.update {
                    it.copy(addWorkspaceModal = modal.withSelection(modal.selectedIndex - visibleRows, visibleRows))
                }
            }
            TuiKey.PAGE_DOWN -> {
                _state.update {
                    it.copy(addWorkspaceModal = modal.withSelection(modal.selectedIndex + visibleRows, visibleRows))
                }
            }
            TuiKey.HOME -> {
                _state.update {
                    it.copy(addWorkspaceModal = modal.withSelection(0, visibleRows))
                }
            }
            TuiKey.END -> {
                _state.update {
                    it.copy(addWorkspaceModal = modal.withSelection(modal.availableWorkspaces.size, visibleRows))
                }
            }
            TuiKey.BACKSPACE -> {
                _state.update {
                    it.copy(
                        addWorkspaceModal =
                            modal.copy(
                                customName = modal.customName.dropLast(1),
                                selectedIndex = 0,
                                scrollOffset = 0,
                            ),
                    )
                }
            }
            TuiKey.CHAR -> {
                val ch = event.char ?: return
                if (!event.ctrl && !event.alt) {
                    _state.update {
                        it.copy(
                            addWorkspaceModal =
                                modal.copy(
                                    customName = modal.customName + ch,
                                    selectedIndex = 0,
                                    scrollOffset = 0,
                                ),
                        )
                    }
                }
            }
            TuiKey.ENTER -> {
                val targetName =
                    if (modal.selectedIndex == 0) {
                        modal.customName.ifBlank { "default" }
                    } else {
                        modal.availableWorkspaces.getOrNull(modal.selectedIndex - 1)
                            ?: modal.customName.ifBlank { "default" }
                    }
                _state.update { it.copy(addWorkspaceModal = null) }
                openWorkspace(targetName)
            }
            else -> {}
        }
    }

    private fun handleLeaderEvent(event: TuiEvent) {
        if (event !is TuiEvent.Key || event.eventType == 3) return

        // Literal Ctrl+O when in leader mode
        if (event.ctrl && (event.char == 'o' || event.char == 'O')) {
            getActiveSession()?.let { session ->
                onInputSent?.invoke(session.workspaceId, "\u000f")
                coroutineScope.launch {
                    session.client.sendInput("\u000f")
                }
            }
            return
        }

        // Shift+R restarts the active remote agent session (must precede lowercase 'r' reconnect)
        if (event.char == 'R' || (event.shift && event.char?.lowercaseChar() == 'r')) {
            restartActiveWorkspace()
            return
        }

        when (event.char?.lowercaseChar()) {
            'c' -> copyActiveSelection()
            'n' -> openAddWorkspaceModal()
            's' -> openSettingsModal()
            'x' -> closeActiveWorkspace()
            't' -> switchTabRelative(+1)
            'p' -> switchTabRelative(-1)
            'r' -> {
                getActiveSession()?.client?.let { client ->
                    client.disconnect()
                    client.connect()
                }
            }
            'q' -> {
                _state.update { it.copy(shouldQuit = true) }
                sessions.values.forEach { it.client.disconnect() }
            }
            in '1'..'9' -> {
                val idx = (event.char!! - '1')
                if (idx in _state.value.tabs.indices) {
                    selectTab(_state.value.tabs[idx].id)
                }
            }
            else -> {
                when (event.key) {
                    TuiKey.TAB, TuiKey.RIGHT -> switchTabRelative(+1)
                    TuiKey.LEFT -> switchTabRelative(-1)
                    else -> {}
                }
            }
        }
    }

    private fun handleNormalEvent(
        event: TuiEvent,
        inputParser: TuiInputParser,
    ) {
        when (event) {
            is TuiEvent.Key -> {
                if (event.eventType != 3) {
                    val activeTab = _state.value.activeTab
                    if (activeTab?.selection != null) {
                        if (event.ctrl && event.shift && event.char?.lowercaseChar() == 'c') {
                            copyActiveSelection()
                            return
                        }
                        if (event.key == TuiKey.ESCAPE && !event.ctrl && !event.alt && !event.shift) {
                            clearTabSelection(activeTab.id)
                            return
                        }
                        if (!(event.ctrl && (event.char == 'o' || event.char == 'O'))) {
                            clearTabSelection(activeTab.id)
                        }
                    }

                    // Ctrl+O arms leader mode
                    if (event.ctrl && (event.char == 'o' || event.char == 'O')) {
                        _state.update { it.copy(isLeaderArmed = true) }
                        return
                    }

                    // Alt+1..9 fast workspace switching
                    if (event.alt && event.char in '1'..'9') {
                        val idx = (event.char!! - '1')
                        if (idx in _state.value.tabs.indices) {
                            selectTab(_state.value.tabs[idx].id)
                        }
                        return
                    }

                    // Shift+PageUp / Shift+PageDown viewport scrolling
                    if (event.shift && event.key == TuiKey.PAGE_UP) {
                        val activeTab = _state.value.activeTab ?: return
                        val maxScroll = activeTab.terminalState.scrollback.size
                        val pageSize = (_state.value.terminalRows - 2).coerceAtLeast(1)
                        updateTabScrollOffset(activeTab.id, (activeTab.scrollOffset + pageSize).coerceAtMost(maxScroll))
                        return
                    }

                    if (event.shift && event.key == TuiKey.PAGE_DOWN) {
                        val activeTab = _state.value.activeTab ?: return
                        val pageSize = (_state.value.terminalRows - 2).coerceAtLeast(1)
                        updateTabScrollOffset(activeTab.id, (activeTab.scrollOffset - pageSize).coerceAtLeast(0))
                        return
                    }
                }

                // Normal key: reset scroll offset and forward ANSI sequence
                if (event.eventType != 3) resetActiveTabScrollOffset()
                val session = getActiveSession() ?: return
                val seq =
                    inputParser.toAnsiSequence(
                        event = event,
                        applicationCursorKeys = session.emulator.applicationCursorKeysEnabled,
                        kittyKeyboardFlags = session.emulator.kittyKeyboardFlags,
                    )
                if (seq.isNotEmpty()) {
                    onInputSent?.invoke(session.workspaceId, seq)
                    coroutineScope.launch {
                        session.client.sendInput(seq)
                    }
                }
            }
            is TuiEvent.Paste -> {
                clearTabSelection()
                resetActiveTabScrollOffset()
                val session = getActiveSession() ?: return
                val payload =
                    if (session.emulator.bracketedPasteModeEnabled) {
                        "\u001b[200~${event.text}\u001b[201~"
                    } else {
                        event.text
                    }
                onInputSent?.invoke(session.workspaceId, payload)
                coroutineScope.launch {
                    session.client.sendInput(payload)
                }
            }
            is TuiEvent.Mouse -> {
                val viewportHeight = (_state.value.terminalRows - 2).coerceAtLeast(1)
                val activeTab = _state.value.activeTab

                // Row 0 click hit-testing (only when not actively dragging a selection)
                if (
                    activeTab?.isSelecting != true &&
                    event.row == 0 &&
                    !event.released &&
                    !event.isMotion &&
                    !event.wheelUp &&
                    !event.wheelDown &&
                    event.baseButton == 0
                ) {
                    clearTabSelection()
                    when (val action = resolveTabBarClick(_state.value, event.col, _state.value.terminalCols)) {
                        is TabBarClickAction.SelectTab -> selectTab(action.workspaceId)
                        is TabBarClickAction.OpenAddModal -> openAddWorkspaceModal()
                        is TabBarClickAction.OpenSettingsModal -> openSettingsModal()
                        null -> {}
                    }
                    return
                }

                val session = getActiveSession() ?: return

                // Mouse wheel in terminal viewport
                if (event.wheelUp || event.wheelDown) {
                    if (session.emulator.mouseTrackingMode != MouseTrackingMode.None) {
                        val remoteRow = (event.row - 1).coerceIn(0, viewportHeight - 1) + 1
                        val remoteCol = event.col.coerceAtLeast(0) + 1
                        val wheelBtn = if (event.wheelUp) 64 else 65
                        val sgr = "\u001b[<$wheelBtn;$remoteCol;${remoteRow}M"
                        onInputSent?.invoke(session.workspaceId, sgr)
                        coroutineScope.launch { session.client.sendInput(sgr) }
                    } else if (activeTab != null) {
                        val newOffset =
                            if (event.wheelUp) {
                                val maxScroll = activeTab.terminalState.scrollback.size
                                (activeTab.scrollOffset + 3).coerceAtMost(maxScroll)
                            } else {
                                (activeTab.scrollOffset - 3).coerceAtLeast(0)
                            }
                        updateTabScrollOffset(activeTab.id, newOffset)
                    }
                    return
                }

                // Left button selection / click handling
                if (event.baseButton == 0) {
                    if (activeTab == null) return
                    val viewportRow = (event.row - 1).coerceIn(0, viewportHeight - 1)
                    val maxCol = (activeTab.terminalState.cols - 1).coerceAtLeast(0)
                    val viewportCol = event.col.coerceIn(0, maxCol)
                    val startLine = maxOf(0, activeTab.terminalState.scrollback.size - activeTab.scrollOffset)
                    val absRow = startLine + viewportRow

                    if (!event.released && !event.isMotion) {
                        if (event.row !in 1 until (_state.value.terminalRows - 1)) return
                        val now = clockMs()
                        if (now - lastClickMs <= 400L && absRow == lastClickAbsRow && viewportCol == lastClickCol) {
                            clickStreak = if (clickStreak >= 3) 1 else clickStreak + 1
                        } else {
                            clickStreak = 1
                        }
                        lastClickMs = now
                        lastClickAbsRow = absRow
                        lastClickCol = viewportCol

                        when (clickStreak) {
                            2 -> {
                                val rowCells =
                                    if (absRow < activeTab.terminalState.scrollback.size) {
                                        activeTab.terminalState.scrollback.getOrNull(absRow)
                                    } else {
                                        activeTab.terminalState.rows.getOrNull(absRow - activeTab.terminalState.scrollback.size)
                                    }
                                if (rowCells != null) {
                                    val bounds = TerminalSelectionLogic.findWordBounds(rowCells, viewportCol)
                                    if (!bounds.isEmpty()) {
                                        updateTabSelection(
                                            activeTab.id,
                                            TerminalSelection(absRow, bounds.first, absRow, bounds.last),
                                            isSelecting = false,
                                        )
                                        copyActiveSelection()
                                    }
                                }
                                return
                            }
                            3 -> {
                                updateTabSelection(
                                    activeTab.id,
                                    TerminalSelection(absRow, 0, absRow, maxCol),
                                    isSelecting = false,
                                )
                                copyActiveSelection()
                                return
                            }
                            else -> {
                                dragAnchorAbsRow = absRow
                                dragAnchorCol = viewportCol
                                dragStartViewportRow = viewportRow
                                dragStartViewportCol = viewportCol
                                hasDraggedSelection = false
                                updateTabSelection(activeTab.id, selection = null, isSelecting = true)
                                return
                            }
                        }
                    }

                    if (event.isMotion && !event.released) {
                        if (activeTab.isSelecting) {
                            hasDraggedSelection = true
                            updateTabSelection(
                                activeTab.id,
                                TerminalSelection(dragAnchorAbsRow, dragAnchorCol, absRow, viewportCol),
                                isSelecting = true,
                            )
                        }
                        return
                    }

                    if (event.released) {
                        if (activeTab.isSelecting) {
                            val dragged = hasDraggedSelection || absRow != dragAnchorAbsRow || viewportCol != dragAnchorCol
                            if (dragged) {
                                clickStreak = 0
                                val finalSel = TerminalSelection(dragAnchorAbsRow, dragAnchorCol, absRow, viewportCol)
                                updateTabSelection(activeTab.id, selection = finalSel, isSelecting = false)
                                copyActiveSelection()
                            } else {
                                updateTabSelection(activeTab.id, selection = null, isSelecting = false)
                                if (session.emulator.mouseTrackingMode != MouseTrackingMode.None && !event.shift) {
                                    val remoteCol = dragStartViewportCol + 1
                                    val remoteRow = dragStartViewportRow + 1
                                    val sgr = "\u001b[<0;$remoteCol;${remoteRow}M\u001b[<0;$remoteCol;${remoteRow}m"
                                    onInputSent?.invoke(session.workspaceId, sgr)
                                    coroutineScope.launch { session.client.sendInput(sgr) }
                                }
                            }
                        }
                        return
                    }
                }

                // Middle / Right button forwarding
                if (event.baseButton == 1 || event.baseButton == 2) {
                    if (session.emulator.mouseTrackingMode != MouseTrackingMode.None &&
                        event.row in 1 until (_state.value.terminalRows - 1)
                    ) {
                        val remoteRow = (event.row - 1).coerceIn(0, viewportHeight - 1) + 1
                        val remoteCol = event.col.coerceAtLeast(0) + 1
                        val term = if (event.released) 'm' else 'M'
                        val sgr = "\u001b[<${event.button};$remoteCol;$remoteRow$term"
                        onInputSent?.invoke(session.workspaceId, sgr)
                        coroutineScope.launch { session.client.sendInput(sgr) }
                    }
                }
            }
        }
    }
}
