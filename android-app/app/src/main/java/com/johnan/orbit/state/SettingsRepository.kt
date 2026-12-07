package com.johnan.orbit.state

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.johnan.orbit.security.AndroidKeystoreCredentialCipher
import com.johnan.orbit.security.CredentialCipher
import com.johnan.orbit.security.NoOpCredentialCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * Extension property for DataStore delegate on Context.
 */
val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "agy_settings")

/**
 * Data class representing all terminal preferences.
 */
data class TerminalSettings(
    val proxyHostUrl: String = SettingsRepository.DEFAULT_PROXY_HOST_URL,
    val terminalTheme: String = SettingsRepository.DEFAULT_TERMINAL_THEME,
    val fontSize: Float = SettingsRepository.DEFAULT_FONT_SIZE,
    val httpBasicUser: String = "",
    val httpBasicPass: String = "",
    val openWorkspaces: List<String> = emptyList(),
    val activeWorkspace: String? = null,
    val notificationsEnabled: Boolean = true,
    val backgroundMonitorEnabled: Boolean = false,
)

/**
 * Repository for managing application settings stored in Jetpack DataStore Preferences.
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val credentialCipher: CredentialCipher = NoOpCredentialCipher,
) {
    /**
     * Secondary constructor taking Android [Context].
     */
    constructor(context: Context) : this(context.settingsDataStore, AndroidKeystoreCredentialCipher())

    companion object {
        const val DEFAULT_PROXY_HOST_URL: String = "ws://10.0.2.2:7681"
        const val DEFAULT_TERMINAL_THEME: String = "default"
        const val DEFAULT_FONT_SIZE: Float = 13f
        const val MIN_FONT_SIZE: Float = 8f
        const val MAX_FONT_SIZE: Float = 32f

        val KEY_PROXY_HOST_URL = stringPreferencesKey("proxy_host_url")
        val KEY_TERMINAL_THEME = stringPreferencesKey("terminal_theme")
        val KEY_FONT_SIZE = floatPreferencesKey("font_size")
        val KEY_HTTP_BASIC_USER = stringPreferencesKey("http_basic_user")
        val KEY_HTTP_BASIC_PASS = stringPreferencesKey("http_basic_pass")
        val KEY_OPEN_WORKSPACES = stringPreferencesKey("open_workspaces")
        val KEY_ACTIVE_WORKSPACE = stringPreferencesKey("active_workspace")
        val KEY_NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val KEY_BACKGROUND_MONITOR_ENABLED = booleanPreferencesKey("background_monitor_enabled")

        fun clampFontSize(size: Float): Float = size.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
    }

    private fun encryptPassword(pass: String): String = if (pass.isEmpty()) "" else credentialCipher.encrypt(pass)

    private fun decryptPassword(storedValue: String): String = if (storedValue.isEmpty()) "" else credentialCipher.decrypt(storedValue)

    private val safePreferencesFlow: Flow<Preferences> =
        dataStore.data.catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }

    /**
     * Flow of the configured Proxy Host URL.
     */
    val proxyHostUrl: Flow<String> =
        safePreferencesFlow.map { preferences ->
            preferences[KEY_PROXY_HOST_URL] ?: DEFAULT_PROXY_HOST_URL
        }

    /**
     * Flow of the configured Terminal Theme ID.
     */
    val terminalTheme: Flow<String> =
        safePreferencesFlow.map { preferences ->
            preferences[KEY_TERMINAL_THEME] ?: DEFAULT_TERMINAL_THEME
        }

    /**
     * Flow of the configured Terminal Font Size in sp.
     */
    val fontSize: Flow<Float> =
        safePreferencesFlow.map { preferences ->
            clampFontSize(preferences[KEY_FONT_SIZE] ?: DEFAULT_FONT_SIZE)
        }

    /**
     * Combined flow of all [TerminalSettings].
     */
    val settingsFlow: Flow<TerminalSettings> =
        safePreferencesFlow.map { preferences ->
            val rawPass = preferences[KEY_HTTP_BASIC_PASS] ?: ""
            TerminalSettings(
                proxyHostUrl = preferences[KEY_PROXY_HOST_URL] ?: DEFAULT_PROXY_HOST_URL,
                terminalTheme = preferences[KEY_TERMINAL_THEME] ?: DEFAULT_TERMINAL_THEME,
                fontSize = clampFontSize(preferences[KEY_FONT_SIZE] ?: DEFAULT_FONT_SIZE),
                httpBasicUser = preferences[KEY_HTTP_BASIC_USER] ?: "",
                httpBasicPass = decryptPassword(rawPass),
                openWorkspaces = (preferences[KEY_OPEN_WORKSPACES] ?: "").split(",").filter { it.isNotBlank() },
                activeWorkspace = preferences[KEY_ACTIVE_WORKSPACE],
                notificationsEnabled = preferences[KEY_NOTIFICATIONS_ENABLED] ?: true,
                backgroundMonitorEnabled = preferences[KEY_BACKGROUND_MONITOR_ENABLED] ?: false,
            )
        }

    /**
     * Migrates any legacy plaintext HTTP Basic password in DataStore to encrypted storage.
     */
    suspend fun migratePlaintextCredentialsIfNeeded() {
        val raw = safePreferencesFlow.first()[KEY_HTTP_BASIC_PASS] ?: ""
        if (raw.isNotEmpty() && !credentialCipher.isEncrypted(raw)) {
            val encrypted = credentialCipher.encrypt(raw)
            if (encrypted != raw && encrypted.isNotEmpty()) {
                dataStore.edit { preferences ->
                    val current = preferences[KEY_HTTP_BASIC_PASS] ?: ""
                    if (current == raw) {
                        preferences[KEY_HTTP_BASIC_PASS] = encrypted
                    }
                }
            }
        }
    }

    /**
     * Updates the Proxy Host URL.
     */
    suspend fun setProxyHostUrl(url: String) {
        dataStore.edit { preferences ->
            preferences[KEY_PROXY_HOST_URL] = url
        }
    }

    /**
     * Updates HTTP Basic Auth credentials.
     */
    suspend fun setHttpBasicCredentials(
        user: String,
        pass: String,
    ) {
        dataStore.edit { preferences ->
            preferences[KEY_HTTP_BASIC_USER] = user
            preferences[KEY_HTTP_BASIC_PASS] = encryptPassword(pass)
        }
    }

    /**
     * Atomically updates proxy host URL and HTTP Basic Auth credentials.
     */
    suspend fun updateConnectionSettings(
        url: String,
        user: String,
        pass: String,
    ) {
        dataStore.edit { preferences ->
            preferences[KEY_PROXY_HOST_URL] = url
            preferences[KEY_HTTP_BASIC_USER] = user
            preferences[KEY_HTTP_BASIC_PASS] = encryptPassword(pass)
        }
    }

    /**
     * Updates the Terminal Theme ID.
     */
    suspend fun setTerminalTheme(theme: String) {
        dataStore.edit { preferences ->
            preferences[KEY_TERMINAL_THEME] = theme
        }
    }

    /**
     * Updates the Terminal Font Size.
     */
    suspend fun setFontSize(size: Float) {
        dataStore.edit { preferences ->
            preferences[KEY_FONT_SIZE] = clampFontSize(size)
        }
    }

    /**
     * Updates the Terminal Font Size from an integer value.
     */
    suspend fun setFontSize(size: Int) {
        setFontSize(size.toFloat())
    }

    /**
     * Updates the notifications enabled setting.
     */
    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[KEY_NOTIFICATIONS_ENABLED] = enabled
        }
    }

    /**
     * Updates the background monitor foreground service setting.
     */
    suspend fun setBackgroundMonitorEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[KEY_BACKGROUND_MONITOR_ENABLED] = enabled
        }
    }

    /**
     * Updates all settings atomically.
     */
    suspend fun updateSettings(settings: TerminalSettings) {
        dataStore.edit { preferences ->
            preferences[KEY_PROXY_HOST_URL] = settings.proxyHostUrl
            preferences[KEY_TERMINAL_THEME] = settings.terminalTheme
            preferences[KEY_FONT_SIZE] = clampFontSize(settings.fontSize)
            preferences[KEY_HTTP_BASIC_USER] = settings.httpBasicUser
            preferences[KEY_HTTP_BASIC_PASS] = encryptPassword(settings.httpBasicPass)
            preferences[KEY_NOTIFICATIONS_ENABLED] = settings.notificationsEnabled
            preferences[KEY_BACKGROUND_MONITOR_ENABLED] = settings.backgroundMonitorEnabled
        }
    }

    /**
     * Updates the saved open workspaces and the active workspace.
     * Note: DataStore writes involve I/O. Do not call this function on continuous UI loops
     * (e.g. during drag events or continuous recompositions) to avoid performance degradation.
     * Workspaces are serialized as a comma-separated string for persistence.
     *
     * @param workspaces List of open workspace IDs.
     * @param activeId The ID of the currently active workspace, or null if none is active.
     */
    suspend fun saveWorkspaceState(
        workspaces: List<String>,
        activeId: String?,
    ) {
        dataStore.edit { preferences ->
            preferences[KEY_OPEN_WORKSPACES] = workspaces.joinToString(",")
            if (activeId != null) {
                preferences[KEY_ACTIVE_WORKSPACE] = activeId
            } else {
                preferences.remove(KEY_ACTIVE_WORKSPACE)
            }
        }
    }

    /**
     * Resets all settings to their default values.
     */
    suspend fun resetToDefaults() {
        dataStore.edit { preferences ->
            preferences[KEY_PROXY_HOST_URL] = DEFAULT_PROXY_HOST_URL
            preferences[KEY_TERMINAL_THEME] = DEFAULT_TERMINAL_THEME
            preferences[KEY_FONT_SIZE] = DEFAULT_FONT_SIZE
            preferences[KEY_HTTP_BASIC_USER] = ""
            preferences[KEY_HTTP_BASIC_PASS] = ""
            preferences[KEY_NOTIFICATIONS_ENABLED] = true
            preferences[KEY_BACKGROUND_MONITOR_ENABLED] = false
        }
    }
}
