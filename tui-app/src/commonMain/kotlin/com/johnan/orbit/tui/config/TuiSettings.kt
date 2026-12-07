package com.johnan.orbit.tui.config

import com.johnan.terminal.core.TerminalPalette
import kotlinx.serialization.Serializable

/**
 * Custom dark color palette designed for Orbit.
 */
val OrbitDarkPalette =
    TerminalPalette(
        id = "orbit-dark",
        name = "Orbit Dark",
        background = 0x090D16,
        foreground = 0xE2E8F0,
        cursor = 0xEC4899,
        black = 0x090D16,
        red = 0xEF4444,
        green = 0x10B981,
        yellow = 0xF59E0B,
        blue = 0x6366F1,
        magenta = 0xEC4899,
        cyan = 0x38BDF8,
        white = 0xF1F5F9,
        brightBlack = 0x64748B,
        brightRed = 0xF87171,
        brightGreen = 0x34D399,
        brightYellow = 0xFBBF24,
        brightBlue = 0x818CF8,
        brightMagenta = 0xF472B6,
        brightCyan = 0x7DD3FC,
        brightWhite = 0xFFFFFF,
    )

/**
 * Supported Terminal Theme Presets for TUI.
 */
enum class ThemeOption(
    val id: String,
    val displayName: String,
) {
    ORBIT_DARK("orbit-dark", "Orbit Dark"),
    GITHUB_DARK("github-dark", "GitHub Dark"),
    DRACULA("dracula", "Dracula"),
    NORD("nord", "Nord"),
    ONE_DARK("one-dark", "One Dark"),
    ;

    fun toTerminalPalette(): TerminalPalette =
        when (this) {
            ORBIT_DARK -> OrbitDarkPalette
            NORD -> TerminalPalette.NORD
            DRACULA -> TerminalPalette.MONOKAI
            ONE_DARK -> TerminalPalette.SOLARIZED_DARK
            GITHUB_DARK -> TerminalPalette.DEFAULT
        }

    companion object {
        fun fromId(id: String): ThemeOption = entries.find { it.id.equals(id, ignoreCase = true) } ?: ORBIT_DARK
    }
}

/**
 * Persistent configuration settings for the Orbit TUI application.
 */
@Serializable
data class TuiSettings(
    val serverUrl: String = "ws://localhost:7681",
    val httpBasicUser: String = "",
    val httpBasicPass: String = "",
    val theme: String = "orbit-dark",
    val openWorkspaces: List<String> = listOf("default"),
    val activeWorkspace: String = "default",
)
