package com.johnan.orbit.state

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.johnan.orbit.security.AesGcmCredentialCipher
import com.johnan.orbit.security.CredentialCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class SettingsRepositoryTest {
    private fun createAesCipher(): AesGcmCredentialCipher {
        val key =
            KeyGenerator.getInstance("AES").run {
                init(256)
                generateKey()
            }
        return AesGcmCredentialCipher { key }
    }

    @Test
    fun encryptedPasswordRoundTrip() =
        runTest {
            val dataStore = FakePreferencesDataStore()
            val cipher = createAesCipher()
            val repo = SettingsRepository(dataStore, cipher)

            repo.setHttpBasicCredentials("alice", "s3cr3t!")

            val rawStored = dataStore.data.first()[SettingsRepository.KEY_HTTP_BASIC_PASS] ?: ""
            assertTrue(rawStored.startsWith(CredentialCipher.ENCRYPTED_PREFIX))
            assertNotEquals("s3cr3t!", rawStored)

            val settings = repo.settingsFlow.first()
            assertEquals("alice", settings.httpBasicUser)
            assertEquals("s3cr3t!", settings.httpBasicPass)
        }

    @Test
    fun migratePlaintextCredentialsIfNeededIsOneTime() =
        runTest {
            val dataStore = FakePreferencesDataStore()
            val cipher = createAesCipher()
            val repo = SettingsRepository(dataStore, cipher)

            dataStore.edit { prefs ->
                prefs[SettingsRepository.KEY_HTTP_BASIC_USER] = "legacy-user"
                prefs[SettingsRepository.KEY_HTTP_BASIC_PASS] = "legacy-pass"
            }

            repo.migratePlaintextCredentialsIfNeeded()

            val firstMigratedRaw = dataStore.data.first()[SettingsRepository.KEY_HTTP_BASIC_PASS] ?: ""
            assertTrue(cipher.isEncrypted(firstMigratedRaw))
            assertEquals("legacy-pass", repo.settingsFlow.first().httpBasicPass)

            repo.migratePlaintextCredentialsIfNeeded()

            val secondMigratedRaw = dataStore.data.first()[SettingsRepository.KEY_HTTP_BASIC_PASS] ?: ""
            assertEquals(firstMigratedRaw, secondMigratedRaw)
        }

    @Test
    fun migratePlaintextCredentialsLeavesEmptyPasswordUnchanged() =
        runTest {
            val dataStore = FakePreferencesDataStore()
            val cipher = createAesCipher()
            val repo = SettingsRepository(dataStore, cipher)

            repo.migratePlaintextCredentialsIfNeeded()

            val stored = dataStore.data.first()[SettingsRepository.KEY_HTTP_BASIC_PASS]
            assertEquals(null, stored)
            assertEquals("", repo.settingsFlow.first().httpBasicPass)
        }

    @Test
    fun updateConnectionSettingsPersistsAtomicallyWithEncryptedPass() =
        runTest {
            val dataStore = FakePreferencesDataStore()
            val cipher = createAesCipher()
            val repo = SettingsRepository(dataStore, cipher)

            repo.updateConnectionSettings(
                url = "wss://orbit.example.com",
                user = "bob",
                pass = "hunter2",
            )

            val rawPass = dataStore.data.first()[SettingsRepository.KEY_HTTP_BASIC_PASS] ?: ""
            assertTrue(cipher.isEncrypted(rawPass))

            val settings = repo.settingsFlow.first()
            assertEquals("wss://orbit.example.com", settings.proxyHostUrl)
            assertEquals("bob", settings.httpBasicUser)
            assertEquals("hunter2", settings.httpBasicPass)
        }

    @Test
    fun fontSizeIsClampedBetweenMinAndMaxOnWriteAndRead() =
        runTest {
            assertEquals(13f, SettingsRepository.DEFAULT_FONT_SIZE, 0.001f)
            assertEquals(8f, SettingsRepository.MIN_FONT_SIZE, 0.001f)
            assertEquals(32f, SettingsRepository.MAX_FONT_SIZE, 0.001f)
            assertEquals(8f, SettingsRepository.clampFontSize(2f), 0.001f)
            assertEquals(32f, SettingsRepository.clampFontSize(48f), 0.001f)

            val dataStore = FakePreferencesDataStore()
            val repo = SettingsRepository(dataStore, createAesCipher())

            repo.setFontSize(4f)
            assertEquals(8f, repo.fontSize.first(), 0.001f)
            assertEquals(8f, repo.settingsFlow.first().fontSize, 0.001f)

            repo.setFontSize(60f)
            assertEquals(32f, repo.fontSize.first(), 0.001f)
            assertEquals(32f, repo.settingsFlow.first().fontSize, 0.001f)

            repo.updateSettings(TerminalSettings(fontSize = 1f))
            assertEquals(8f, repo.settingsFlow.first().fontSize, 0.001f)

            dataStore.edit { prefs ->
                prefs[SettingsRepository.KEY_FONT_SIZE] = 100f
            }
            assertEquals(32f, repo.fontSize.first(), 0.001f)
            assertEquals(32f, repo.settingsFlow.first().fontSize, 0.001f)
        }

    @Test
    fun backgroundMonitorEnabledPersistsAndResetsToDefaults() =
        runTest {
            val dataStore = FakePreferencesDataStore()
            val repo = SettingsRepository(dataStore, createAesCipher())

            assertFalse(repo.settingsFlow.first().backgroundMonitorEnabled)

            repo.setBackgroundMonitorEnabled(true)
            assertTrue(repo.settingsFlow.first().backgroundMonitorEnabled)

            repo.setHttpBasicCredentials("user", "pw")
            repo.setFontSize(20f)
            repo.resetToDefaults()

            val reset = repo.settingsFlow.first()
            assertFalse(reset.backgroundMonitorEnabled)
            assertEquals(13f, reset.fontSize, 0.001f)
            assertEquals("", reset.httpBasicPass)
        }

    private class FakePreferencesDataStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }
}
