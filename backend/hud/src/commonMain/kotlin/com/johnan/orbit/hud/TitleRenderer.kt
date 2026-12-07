package com.johnan.orbit.hud

object TitleRenderer {
    private val CONTROL_CLEAN_REGEX = Regex("[\\u0000-\\u001F\\u007F|]+")

    fun render(payload: CliStatusPayload): String {
        val rawDir =
            payload.workspace
                ?.currentDir
                ?.let(::clean)
                ?.takeIf { it.isNotEmpty() }
                ?: payload.cwd
                    ?.let(::clean)
                    ?.takeIf { it.isNotEmpty() }

        val workspace =
            if (rawDir == null) {
                "orbit"
            } else {
                val trimmed = rawDir.trimEnd('/')
                if (trimmed.isEmpty()) {
                    "orbit"
                } else {
                    val base = trimmed.substringAfterLast('/').replace('|', ' ')
                    if (base.isEmpty() || base == "." || base == "/") "orbit" else base
                }
            }

        val cleanedState = clean(payload.agentState)
        val (icon, label) =
            if (payload.toolConfirmationPending == true) {
                "⏳" to "waiting"
            } else {
                when (cleanedState.lowercase()) {
                    "idle", "ready", "" -> "●" to "idle"
                    "thinking" -> "◆" to "thinking"
                    "working", "running" -> "⚙" to "working"
                    "tool_use" -> "🔧" to "tool_use"
                    "reviewing" -> "🔍" to "reviewing"
                    "authenticating", "initializing" -> "🚀" to "starting"
                    "blocked" -> "⏳" to "waiting"
                    "error" -> "✖" to "error"
                    else -> "●" to cleanedState
                }
            }

        return "$icon $label | $workspace"
    }

    private fun clean(value: String?): String = value?.replace(CONTROL_CLEAN_REGEX, " ")?.trim().orEmpty()
}
