package com.johnan.orbit.tui.config

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Platform-specific environment variable accessor.
 */
expect fun getPlatformEnv(name: String): String?

/**
 * Default filesystem path for orbit config JSON (~/.config/orbit/config.json).
 */
expect fun defaultConfigPath(): String

/**
 * Reads text content from a file path, returning null if the file does not exist or cannot be read.
 */
expect fun readTextFile(path: String): String?

/**
 * Writes text content to a file path, creating any necessary parent directories.
 */
expect fun writeTextFile(
    path: String,
    content: String,
)

/**
 * Repository responsible for loading, persisting, and merging TUI settings.
 */
class TuiSettingsRepository(
    private val configPath: String = defaultConfigPath(),
    private val fileReader: (String) -> String? = ::readTextFile,
    private val fileWriter: (String, String) -> Unit = ::writeTextFile,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            prettyPrint = true
            encodeDefaults = true
        }

    /**
     * Loads settings from disk, returning defaults if the file does not exist or contains invalid JSON.
     */
    fun load(): TuiSettings {
        val content = fileReader(configPath) ?: return TuiSettings()
        if (content.isBlank()) return TuiSettings()
        return try {
            json.decodeFromString<TuiSettings>(content)
        } catch (_: Throwable) {
            TuiSettings()
        }
    }

    /**
     * Persists settings to disk as formatted JSON.
     */
    fun save(settings: TuiSettings) {
        try {
            val content = json.encodeToString(settings)
            fileWriter(configPath, content)
        } catch (_: Throwable) {
        }
    }

    /**
     * Merges command-line options into base persistent settings, returning a new [TuiSettings] instance.
     */
    fun applyCliOverrides(
        base: TuiSettings,
        cli: CliOptions,
    ): TuiSettings {
        val serverUrl = cli.serverUrl?.takeIf { it.isNotBlank() } ?: base.serverUrl
        val httpBasicUser = cli.httpBasicUser ?: base.httpBasicUser
        val httpBasicPass = cli.httpBasicPass ?: base.httpBasicPass
        val theme = cli.theme?.takeIf { it.isNotBlank() } ?: base.theme

        val (openWorkspaces, activeWorkspace) =
            if (!cli.workspace.isNullOrBlank()) {
                val target = cli.workspace
                val open =
                    if (base.openWorkspaces.contains(target)) {
                        base.openWorkspaces
                    } else {
                        base.openWorkspaces + target
                    }
                open to target
            } else {
                base.openWorkspaces to base.activeWorkspace
            }

        return base.copy(
            serverUrl = serverUrl,
            httpBasicUser = httpBasicUser,
            httpBasicPass = httpBasicPass,
            theme = theme,
            openWorkspaces = openWorkspaces,
            activeWorkspace = activeWorkspace,
        )
    }
}
