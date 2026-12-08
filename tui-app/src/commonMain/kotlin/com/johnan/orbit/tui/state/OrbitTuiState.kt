package com.johnan.orbit.tui.state

import com.johnan.orbit.tui.config.ThemeOption
import com.johnan.orbit.tui.config.TuiSettings
import com.johnan.orbit.tui.network.RemoteSessionStatus
import com.johnan.terminal.core.ScreenBuffer
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalSelection

/**
 * Connection lifecycle states for an individual workspace tab.
 */
enum class ConnectionStatus {
    CONNECTED,
    CONNECTING,
    DISCONNECTED,
    FAILED,
}

/**
 * State representing an open workspace tab.
 */
data class WorkspaceTabState(
    val id: String,
    val name: String,
    val title: String? = null,
    val status: ConnectionStatus = ConnectionStatus.CONNECTING,
    val connectionError: String? = null,
    val terminalState: TerminalScreenState = TerminalScreenState.from(ScreenBuffer(24, 80)),
    val hasAttention: Boolean = false,
    val scrollOffset: Int = 0,
    val selection: TerminalSelection? = null,
    val isSelecting: Boolean = false,
)

/**
 * Focusable input fields in the Settings modal dialog.
 */
enum class SettingsField {
    SERVER_URL,
    BASIC_USER,
    BASIC_PASS,
    THEME,
    ;

    fun next(): SettingsField =
        when (this) {
            SERVER_URL -> BASIC_USER
            BASIC_USER -> BASIC_PASS
            BASIC_PASS -> THEME
            THEME -> SERVER_URL
        }

    fun previous(): SettingsField =
        when (this) {
            SERVER_URL -> THEME
            BASIC_USER -> SERVER_URL
            BASIC_PASS -> BASIC_USER
            THEME -> BASIC_PASS
        }
}

/**
 * State for the Add Workspace modal dialog.
 */
data class AddWorkspaceModalState(
    val customName: String = "",
    val selectedIndex: Int = 0,
    val availableWorkspaces: List<String> = emptyList(),
    val isLoading: Boolean = false,
    val scrollOffset: Int = 0,
    val sessionStatuses: Map<String, RemoteSessionStatus> = emptyMap(),
) {
    fun withSelection(
        newSelectedIndex: Int,
        visibleRows: Int,
    ): AddWorkspaceModalState {
        val clampedIndex = newSelectedIndex.coerceIn(0, availableWorkspaces.size)
        val safeVisible = visibleRows.coerceAtLeast(1)
        val maxOffset = (availableWorkspaces.size - safeVisible).coerceAtLeast(0)
        val newOffset =
            if (clampedIndex == 0) {
                0
            } else {
                val wsIdx = clampedIndex - 1
                val curOffset = scrollOffset.coerceIn(0, maxOffset)
                when {
                    wsIdx < curOffset -> wsIdx
                    wsIdx >= curOffset + safeVisible -> wsIdx - safeVisible + 1
                    else -> curOffset
                }.coerceIn(0, maxOffset)
            }
        return copy(
            selectedIndex = clampedIndex,
            scrollOffset = newOffset,
        )
    }
}

/**
 * Computes the number of workspace list rows that fit in the Add Workspace modal given the terminal row height.
 */
fun computeAddWorkspaceVisibleRows(
    terminalRows: Int,
    totalWorkspaces: Int,
): Int {
    val maxModalHeight = (terminalRows - 4).coerceAtLeast(9)
    val desiredListRows = totalWorkspaces.coerceIn(1, 10)
    val modalHeight = (8 + desiredListRows).coerceAtMost(maxModalHeight)
    return (modalHeight - 8).coerceAtLeast(1)
}

/**
 * State for the Settings modal dialog.
 */
data class SettingsModalState(
    val serverUrl: String = "",
    val basicUser: String = "",
    val basicPass: String = "",
    val theme: ThemeOption = ThemeOption.ORBIT_DARK,
    val focusedField: SettingsField = SettingsField.SERVER_URL,
)

/**
 * Top-level immutable state snapshot for Orbit Terminal TUI.
 */
data class OrbitTuiState(
    val tabs: List<WorkspaceTabState> = emptyList(),
    val activeWorkspaceId: String? = null,
    val settings: TuiSettings = TuiSettings(),
    val isLeaderArmed: Boolean = false,
    val addWorkspaceModal: AddWorkspaceModalState? = null,
    val settingsModal: SettingsModalState? = null,
    val shouldQuit: Boolean = false,
    val terminalCols: Int = 80,
    val terminalRows: Int = 24,
    val statusNotice: String? = null,
) {
    val activeTab: WorkspaceTabState?
        get() = tabs.find { it.id == activeWorkspaceId } ?: tabs.firstOrNull()
}

/**
 * Action triggered by clicking on the top tab bar.
 */
sealed interface TabBarClickAction {
    data class SelectTab(
        val workspaceId: String,
    ) : TabBarClickAction

    data object OpenAddModal : TabBarClickAction

    data object OpenSettingsModal : TabBarClickAction
}
