package com.johnan.orbit.server.workspace

/**
 * Live Antigravity CLI agent state parsed from terminal window titles (OSC 0 / OSC 2),
 * matching Android's `AgentState` and `orbit-hud title`.
 */
enum class AgentState(
    val shortLabel: String,
    val wireToken: String,
    val isActive: Boolean,
) {
    IDLE("idle", "idle", false),
    THINKING("thinking", "thinking", true),
    WORKING("working", "working", true),
    TOOL_USE("tool", "tool_use", true),
    REVIEWING("review", "reviewing", true),
    WAITING("waiting", "waiting", false),
    STARTING("starting", "starting", true),
    ERROR("error", "error", false),
    ;

    companion object {
        fun fromToken(token: String?): AgentState? = AgentStateParser.fromToken(token)

        fun fromWindowTitle(title: String?): AgentState? = AgentStateParser.fromWindowTitle(title)
    }
}

/**
 * Parses [AgentState] tokens from raw title strings emitted by `orbit-hud title` (`<icon> <state> | <workspace>`).
 */
object AgentStateParser {
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun fromToken(token: String?): AgentState? {
        val normalized = token?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when (normalized) {
            "idle", "ready" -> AgentState.IDLE
            "thinking" -> AgentState.THINKING
            "working", "running" -> AgentState.WORKING
            "tool_use", "tool" -> AgentState.TOOL_USE
            "reviewing", "review" -> AgentState.REVIEWING
            "waiting", "blocked" -> AgentState.WAITING
            "starting", "initializing", "authenticating" -> AgentState.STARTING
            "error" -> AgentState.ERROR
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
