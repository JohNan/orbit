package com.johnan.orbit.ui

import androidx.compose.ui.graphics.Color
import com.johnan.orbit.network.RemoteSessionStatus
import com.johnan.terminal.core.SelectionState
import com.johnan.terminal.core.TerminalColorScheme

val OrbitDarkTerminalScheme =
    TerminalColorScheme(
        id = "orbit-dark",
        name = "Orbit Dark",
        background = Color(0xFF090D16),
        foreground = Color(0xFFE2E8F0),
        cursor = Color(0xFFEC4899),
        black = Color(0xFF090D16),
        red = Color(0xFFEF4444),
        green = Color(0xFF10B981),
        yellow = Color(0xFFF59E0B),
        blue = Color(0xFF6366F1),
        magenta = Color(0xFFEC4899),
        cyan = Color(0xFF38BDF8),
        white = Color(0xFFF1F5F9),
        brightBlack = Color(0xFF64748B),
        brightRed = Color(0xFFF87171),
        brightGreen = Color(0xFF34D399),
        brightYellow = Color(0xFFFBBF24),
        brightBlue = Color(0xFF818CF8),
        brightMagenta = Color(0xFFF472B6),
        brightCyan = Color(0xFF7DD3FC),
        brightWhite = Color(0xFFFFFFFF),
    )

/**
 * Supported Terminal Theme Presets
 */
enum class ThemeOption(
    val id: String,
    val displayName: String,
) {
    ORBIT_DARK("orbit-dark", "Orbit Dark (Default)"),
    GITHUB_DARK("github-dark", "GitHub Dark"),
    DRACULA("dracula", "Dracula"),
    NORD("nord", "Nord"),
    ONE_DARK("one-dark", "One Dark"),
    ;

    fun toTerminalColorScheme(): TerminalColorScheme =
        when (this) {
            ORBIT_DARK -> OrbitDarkTerminalScheme
            NORD -> TerminalColorScheme.NORD
            DRACULA -> TerminalColorScheme.MONOKAI
            ONE_DARK -> TerminalColorScheme.SOLARIZED_DARK
            GITHUB_DARK -> TerminalColorScheme.DEFAULT
        }

    companion object {
        fun fromId(id: String): ThemeOption = entries.find { it.id.equals(id, ignoreCase = true) } ?: ORBIT_DARK
    }
}

/**
 * Connection status for a workspace session
 */
enum class ConnectionStatus {
    CONNECTED,
    CONNECTING,
    RECONNECTING,
    DISCONNECTED,
    FAILED,
}

/**
 * Live Antigravity CLI agent state parsed from terminal window titles (OSC 0 / OSC 2).
 */
enum class AgentState(
    val shortLabel: String,
    val isActive: Boolean,
) {
    IDLE("idle", false),
    THINKING("thinking", true),
    WORKING("working", true),
    TOOL_USE("tool", true),
    REVIEWING("review", true),
    WAITING("waiting", false),
    STARTING("starting", true),
    ERROR("error", false),
    ;

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun fromToken(token: String?): AgentState? {
            val normalized = token?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized) {
                "idle", "ready" -> IDLE
                "thinking" -> THINKING
                "working", "running" -> WORKING
                "tool_use", "tool" -> TOOL_USE
                "reviewing" -> REVIEWING
                "waiting", "blocked" -> WAITING
                "starting", "initializing", "authenticating" -> STARTING
                "error" -> ERROR
                else -> null
            }
        }

        fun fromWindowTitle(title: String?): AgentState? {
            if (title.isNullOrBlank()) return null
            val pipeIdx = title.indexOf('|')
            if (pipeIdx <= 0) return null
            val prefix = title.substring(0, pipeIdx).trim()
            if (prefix.isEmpty()) return null
            val token = prefix.split(WHITESPACE_REGEX).lastOrNull() ?: return null
            return fromToken(token)
        }
    }
}

/**
 * Represents a workspace tab in the top tab bar
 */
data class WorkspaceTab(
    val id: String,
    val name: String,
    val status: ConnectionStatus = ConnectionStatus.CONNECTED,
    val connectionError: String? = null,
    val currentWorkingDirectory: String? = null,
    val isDefault: Boolean = false,
    val hasAttention: Boolean = false,
    val agentState: AgentState? = null,
)

/**
 * Settings configuration model
 */
data class AgyUiSettings(
    val serverUrl: String = "ws://10.0.2.2:7681",
    val httpBasicUser: String = "",
    val httpBasicPass: String = "",
    val workspaceApiUrl: String = "http://10.0.2.2:7682",
    val theme: ThemeOption = ThemeOption.ORBIT_DARK,
    val fontSize: Float = 13f,
    val notificationsEnabled: Boolean = true,
    val backgroundMonitorEnabled: Boolean = false,
)

/**
 * Main UI State for the Agy Android Application
 */
data class AgyUiState(
    val workspaces: List<WorkspaceTab> = emptyList(),
    val activeWorkspaceId: String? = null,
    val settings: AgyUiSettings = AgyUiSettings(),
    val isSettingsOpen: Boolean = false,
    val isAddWorkspaceOpen: Boolean = false,
    val isSidebarOpen: Boolean = false,
    val availableWorkspaces: List<String> = emptyList(),
    val remoteSessions: Map<String, RemoteSessionStatus> = emptyMap(),
    val isLoadingWorkspaces: Boolean = false,
    val statusMessage: String? = null,
    val selectionState: SelectionState = SelectionState.None,
) {
    val activeWorkspace: WorkspaceTab?
        get() = workspaces.find { it.id == activeWorkspaceId } ?: workspaces.firstOrNull()
}
