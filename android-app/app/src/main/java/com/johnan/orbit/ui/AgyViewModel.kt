package com.johnan.orbit.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.johnan.orbit.network.ConnectionState
import com.johnan.orbit.network.RemoteSessionStatus
import com.johnan.orbit.state.SettingsRepository
import com.johnan.orbit.state.TerminalSettings
import com.johnan.orbit.state.TerminalViewModel
import com.johnan.orbit.state.WorkspaceSession
import com.johnan.terminal.core.ArrowDirection
import com.johnan.terminal.core.SelectionState
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalSelection
import com.johnan.terminal.core.TerminalSelectionLogic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * Main ViewModel for Antigravity Android UI, coordinating workspace sessions and settings.
 */
class AgyViewModel(
    private val terminalViewModel: TerminalViewModel,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    private val _uiState =
        MutableStateFlow(
            AgyUiState(
                isSettingsOpen = false,
                isAddWorkspaceOpen = false,
                isSidebarOpen = false,
                availableWorkspaces = emptyList(),
                isLoadingWorkspaces = false,
            ),
        )

    val clipboardEvents: SharedFlow<String> = terminalViewModel.clipboardEvents

    val activeTerminalState: StateFlow<TerminalScreenState?> = terminalViewModel.activeTerminalScreenState

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<AgyUiState> =
        combine(
            combine(
                _uiState,
                terminalViewModel.workspaces,
                terminalViewModel.activeWorkspaceId,
                terminalViewModel.attentionMap,
                terminalViewModel.agentStateMap,
            ) { control, wsMap, activeId, attnMap, agentMap ->
                Tuple5(control, wsMap, activeId, attnMap, agentMap)
            },
            combine(
                terminalViewModel.settings,
                terminalViewModel.availableWorkspaces,
                terminalViewModel.isLoadingWorkspaces,
                terminalViewModel.remoteSessions,
                terminalViewModel.cwdMap,
            ) { termSettings, availableWs, isLoadingWs, remoteSessions, cwdMap ->
                DiscoverySnapshot(termSettings, availableWs, isLoadingWs, remoteSessions, cwdMap)
            },
        ) { (control, workspacesMap, activeId, attnMap, agentMap), discovery ->
            StateHolder(
                control = control,
                workspacesMap = workspacesMap,
                activeId = activeId,
                attentionMap = attnMap,
                agentStateMap = agentMap,
                termSettings = discovery.termSettings,
                availableWs = discovery.availableWs,
                isLoadingWs = discovery.isLoadingWs,
                remoteSessions = discovery.remoteSessions,
                cwdMap = discovery.cwdMap,
            )
        }.flatMapLatest { holder ->
            val (
                control,
                workspacesMap,
                activeId,
                attnMap,
                agentMap,
                termSettings,
                availableWs,
                isLoadingWs,
                remoteSessions,
                cwdMap,
            ) = holder

            val sessions = workspacesMap.values.toList()
            val connectionStatesFlow =
                if (sessions.isEmpty()) {
                    flowOf(emptyMap())
                } else {
                    combine(
                        sessions.map { session ->
                            session.connectionState.map { state -> session.workspaceId to state }
                        },
                    ) { pairs ->
                        pairs.toMap()
                    }
                }

            connectionStatesFlow.map { connStates ->
                control.copy(
                    workspaces =
                        buildTabs(
                            workspacesMap = workspacesMap,
                            connectionStates = connStates,
                            activeId = activeId,
                            attentionMap = attnMap,
                            agentStateMap = agentMap,
                            remoteSessions = remoteSessions,
                            cwdMap = cwdMap,
                        ),
                    activeWorkspaceId = activeId,
                    availableWorkspaces = availableWs,
                    remoteSessions = remoteSessions,
                    isLoadingWorkspaces = isLoadingWs,
                    settings =
                        control.settings.copy(
                            serverUrl = termSettings.proxyHostUrl,
                            httpBasicUser = termSettings.httpBasicUser,
                            httpBasicPass = termSettings.httpBasicPass,
                            fontSize = termSettings.fontSize,
                            theme = ThemeOption.fromId(termSettings.terminalTheme),
                            notificationsEnabled = termSettings.notificationsEnabled,
                            backgroundMonitorEnabled = termSettings.backgroundMonitorEnabled,
                        ),
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AgyUiState())

    private fun buildTabs(
        workspacesMap: Map<String, WorkspaceSession>,
        connectionStates: Map<String, ConnectionState>,
        activeId: String?,
        attentionMap: Map<String, Boolean>,
        agentStateMap: Map<String, AgentState>,
        remoteSessions: Map<String, RemoteSessionStatus>,
        cwdMap: Map<String, String>,
    ): List<WorkspaceTab> =
        workspacesMap.values.map { session ->
            val isActive = session.workspaceId == activeId
            val connState = connectionStates[session.workspaceId] ?: session.connectionState.value
            val hasAttention = attentionMap[session.workspaceId] == true && !isActive

            val connStatus =
                when (connState) {
                    is ConnectionState.Connected -> ConnectionStatus.CONNECTED
                    is ConnectionState.Connecting -> ConnectionStatus.CONNECTING
                    is ConnectionState.Reconnecting -> ConnectionStatus.RECONNECTING
                    is ConnectionState.Disconnected -> ConnectionStatus.DISCONNECTED
                    is ConnectionState.Error -> ConnectionStatus.FAILED
                }
            val agentState =
                when (connStatus) {
                    ConnectionStatus.CONNECTED -> agentStateMap[session.workspaceId]
                    ConnectionStatus.DISCONNECTED, ConnectionStatus.FAILED ->
                        AgentState.fromToken(remoteSessions[session.workspaceId]?.agentState)
                    ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> null
                }

            WorkspaceTab(
                id = session.workspaceId,
                name = session.workspaceId,
                status = connStatus,
                connectionError = (connState as? ConnectionState.Error)?.message,
                currentWorkingDirectory = cwdMap[session.workspaceId],
                isDefault = session.workspaceId == "default" || session.workspaceId.isBlank(),
                hasAttention = hasAttention,
                agentState = agentState,
            )
        }

    private data class Tuple5<A, B, C, D, E>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
        val fifth: E,
    )

    private data class DiscoverySnapshot(
        val termSettings: TerminalSettings,
        val availableWs: List<String>,
        val isLoadingWs: Boolean,
        val remoteSessions: Map<String, RemoteSessionStatus>,
        val cwdMap: Map<String, String>,
    )

    private data class StateHolder(
        val control: AgyUiState,
        val workspacesMap: Map<String, WorkspaceSession>,
        val activeId: String?,
        val attentionMap: Map<String, Boolean>,
        val agentStateMap: Map<String, AgentState>,
        val termSettings: TerminalSettings,
        val availableWs: List<String>,
        val isLoadingWs: Boolean,
        val remoteSessions: Map<String, RemoteSessionStatus>,
        val cwdMap: Map<String, String>,
    )

    private fun currentActiveScreenState(): TerminalScreenState? {
        val activeId = terminalViewModel.activeWorkspaceId.value ?: return null
        return terminalViewModel.workspaces.value[activeId]
            ?.screenState
            ?.value
    }

    fun selectWorkspace(id: String) {
        terminalViewModel.switchWorkspace(id)
        _uiState.update { it.copy(isSidebarOpen = false, selectionState = SelectionState.None) }
    }

    fun openOrSelectWorkspace(id: String) {
        terminalViewModel.openOrFocusWorkspace(id)
        _uiState.update {
            it.copy(
                isSidebarOpen = false,
                isAddWorkspaceOpen = false,
                selectionState = SelectionState.None,
            )
        }
    }

    fun openWorkspace(name: String) {
        terminalViewModel.openWorkspace(name)
        _uiState.update { it.copy(isAddWorkspaceOpen = false, selectionState = SelectionState.None) }
    }

    fun closeWorkspace(id: String) {
        terminalViewModel.closeWorkspace(id)
        _uiState.update { it.copy(selectionState = SelectionState.None) }
    }

    fun reconnectWorkspace(id: String) {
        terminalViewModel.reconnect(id)
    }

    fun restartWorkspaceSession(id: String) {
        terminalViewModel.restartWorkspaceSession(id)
        _uiState.update { it.copy(selectionState = SelectionState.None) }
    }

    fun enterCopyMode() {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.enterCopyMode()) }
    }

    fun exitCopyMode() {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.exitCopyMode()) }
    }

    fun placeStartCursor(
        row: Int,
        col: Int,
    ) {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.placeStartCursor(it.selectionState, row, col)) }
    }

    fun onSelectionSingleTap(
        row: Int,
        col: Int,
    ) {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.onSingleTap(it.selectionState, row, col)) }
    }

    fun startDraggingStartCursor(
        row: Int,
        col: Int,
    ) {
        _uiState.update {
            it.copy(selectionState = TerminalSelectionLogic.startDraggingStartCursor(it.selectionState, row, col))
        }
    }

    fun updateStartCursor(
        row: Int,
        col: Int,
    ) {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.updateStartCursor(it.selectionState, row, col)) }
    }

    fun finalizeStartCursor() {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.finalizeStartCursor(it.selectionState)) }
    }

    fun startDraggingEndCursor(
        row: Int,
        col: Int,
    ) {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.startDraggingEndCursor(it.selectionState, row, col)) }
    }

    fun updateEndCursor(
        row: Int,
        col: Int,
    ) {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.updateEndCursor(it.selectionState, row, col)) }
    }

    fun finalizeEndCursor() {
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.finalizeEndCursor(it.selectionState)) }
    }

    fun startDirectSelection(
        row: Int,
        col: Int,
    ) {
        _uiState.update { it.copy(selectionState = SelectionState.EndCursorDragging(row, col, row, col)) }
    }

    fun selectRange(
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
    ) {
        _uiState.update {
            it.copy(selectionState = SelectionState.SelectionComplete(TerminalSelection(startRow, startCol, endRow, endCol)))
        }
    }

    fun selectVisible(
        firstVisibleRow: Int,
        visibleRowCount: Int,
    ) {
        val cols = currentActiveScreenState()?.cols ?: 80
        _uiState.update {
            it.copy(selectionState = TerminalSelectionLogic.selectVisible(firstVisibleRow, visibleRowCount, cols))
        }
    }

    fun selectAll() {
        val screenState = currentActiveScreenState() ?: return
        _uiState.update { it.copy(selectionState = TerminalSelectionLogic.selectAll(screenState)) }
    }

    fun extractSelectedText(): String? {
        val selection = _uiState.value.selectionState.toTerminalSelection() ?: return null
        val screenState = currentActiveScreenState() ?: return null
        return com.johnan.orbit.ui.components
            .extractSelectedText(selection, screenState)
            .takeIf { it.isNotEmpty() }
    }

    fun sendInput(
        workspaceId: String,
        text: String,
    ) {
        terminalViewModel.sendInput(text, workspaceId)
    }

    fun paste(
        workspaceId: String,
        text: String,
    ) {
        terminalViewModel.paste(text, workspaceId)
    }

    fun sendArrowKey(
        workspaceId: String,
        direction: ArrowDirection,
        isShift: Boolean = false,
        isAlt: Boolean = false,
        isCtrl: Boolean = false,
    ) {
        terminalViewModel.onArrowKey(
            direction = direction,
            shift = isShift,
            workspaceId = workspaceId,
            alt = isAlt,
            ctrl = isCtrl,
        )
    }

    fun extractLastCommandOutput(workspaceId: String): String? = terminalViewModel.extractLastCommandOutput(workspaceId)

    fun resizeTerminal(
        workspaceId: String,
        cols: Int,
        rows: Int,
    ) {
        terminalViewModel.resizeTerminal(rows = rows, cols = cols, workspaceId = workspaceId)
    }

    fun updateCellDimensions(
        widthPx: Int,
        heightPx: Int,
    ) {
        terminalViewModel.updateCellDimensions(widthPx, heightPx)
    }

    fun updateServerUrl(url: String) {
        terminalViewModel.updateProxyHostUrl(url)
    }

    fun updateHttpBasicCredentials(
        user: String,
        pass: String,
    ) {
        terminalViewModel.updateHttpBasicCredentials(user, pass)
    }

    fun updateConnectionSettings(
        url: String,
        user: String,
        pass: String,
    ) {
        terminalViewModel.updateConnectionSettings(url, user, pass)
    }

    fun updateTheme(theme: ThemeOption) {
        terminalViewModel.updateTerminalTheme(theme.id)
    }

    fun updateFontSize(fontSize: Float) {
        terminalViewModel.updateFontSize(fontSize)
    }

    fun updateNotificationsEnabled(enabled: Boolean) {
        terminalViewModel.updateNotificationsEnabled(enabled)
    }

    fun updateBackgroundMonitorEnabled(enabled: Boolean) {
        terminalViewModel.updateBackgroundMonitorEnabled(enabled)
    }

    fun setSettingsOpen(isOpen: Boolean) {
        _uiState.update { it.copy(isSettingsOpen = isOpen) }
    }

    fun setAddWorkspaceOpen(isOpen: Boolean) {
        _uiState.update { it.copy(isAddWorkspaceOpen = isOpen) }
        if (isOpen) {
            refreshAvailableWorkspaces()
        }
    }

    fun setSidebarOpen(isOpen: Boolean) {
        _uiState.update { it.copy(isSidebarOpen = isOpen) }
        if (isOpen) {
            refreshAvailableWorkspaces()
        }
    }

    fun refreshAvailableWorkspaces() {
        terminalViewModel.refreshAvailableWorkspaces()
    }

    /**
     * Called when the application enters the background.
     * Pauses the active terminal's backend stream to save resources.
     */
    fun onAppBackgrounded() {
        terminalViewModel.pauseActiveWorkspace()
    }

    /**
     * Called when the application returns to the foreground.
     * Resumes the active terminal's backend stream.
     */
    fun onAppForegrounded() {
        terminalViewModel.resumeActiveWorkspace()
    }
}
