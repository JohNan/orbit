package com.johnan.orbit.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.johnan.orbit.network.WorkspaceClient
import com.johnan.orbit.state.SettingsRepository
import com.johnan.orbit.state.TerminalViewModel
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class OrbitDeepLinkTest {
    private val testMainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testMainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun parseWorkspaceIdFromUriHandlesSupportedSchemesAndRejectsUnsafeValues() {
        assertEquals("ghorbit", OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://open?workspace=ghorbit"))
        assertEquals("my repo", OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://open?workspace=my%20repo"))
        assertEquals("ha", OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://workspace/ha"))
        assertEquals("orbit", OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://workspace?id=orbit"))
        assertEquals("ghorbit", OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://ghorbit"))
        assertEquals("ha", OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://open?workspace=&id=ha"))
        assertNull(OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://open"))
        assertEquals("ghorbit", OrbitDeepLinkParser.parseWorkspaceIdFromUri("https://orbit.tailnet.ts.net/?workspace=ghorbit"))

        assertNull(OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://open?workspace=../escape"))
        assertNull(OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://open?workspace=a/b"))
        assertNull(OrbitDeepLinkParser.parseWorkspaceIdFromUri("javascript:alert(1)"))
        assertNull(OrbitDeepLinkParser.parseWorkspaceIdFromUri("orbit://open?workspace=%ZZ"))
    }

    @Test
    fun sanitizeWorkspaceIdValidatesBoundsAndForbiddenCharacters() {
        assertEquals("ghorbit", OrbitDeepLinkParser.sanitizeWorkspaceId("  ghorbit  "))
        assertEquals("a".repeat(128), OrbitDeepLinkParser.sanitizeWorkspaceId("a".repeat(128)))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId(null))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("   "))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("."))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId(".."))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("../escape"))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("a/b"))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("a\\b"))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("bad\nid"))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("bad\u0000id"))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("bad\u007Fid"))
        assertNull(OrbitDeepLinkParser.sanitizeWorkspaceId("a".repeat(129)))
    }

    @Test
    fun openOrFocusWorkspaceColdStartOpensAndActivatesDeepLinkOverSavedActive() =
        runTest {
            val dataStore = FakePreferencesDataStore(initialEmitDelayMs = 60L)
            dataStore.edit { prefs ->
                prefs[SettingsRepository.KEY_OPEN_WORKSPACES] = "default"
                prefs[SettingsRepository.KEY_ACTIVE_WORKSPACE] = "default"
            }

            val httpClient = createStubHttpClient()
            val viewModel = createViewModel(dataStore, httpClient, backgroundScope)

            try {
                viewModel.openOrFocusWorkspace("ghorbit")

                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        viewModel.workspaces.first { it.containsKey("default") && it.containsKey("ghorbit") }
                        viewModel.activeWorkspaceId.first { it == "ghorbit" }
                    }
                }

                assertEquals("ghorbit", viewModel.activeWorkspaceId.value)
                assertTrue(viewModel.workspaces.value.containsKey("default"))
                assertTrue(viewModel.workspaces.value.containsKey("ghorbit"))
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
            }
        }

    @Test
    fun openOrFocusWorkspaceWarmStartFocusesExistingWithoutReplacingSession() =
        runTest {
            val dataStore = FakePreferencesDataStore()
            dataStore.edit { prefs ->
                prefs[SettingsRepository.KEY_OPEN_WORKSPACES] = "default,ha"
                prefs[SettingsRepository.KEY_ACTIVE_WORKSPACE] = "default"
            }

            val httpClient = createStubHttpClient()
            val viewModel = createViewModel(dataStore, httpClient, backgroundScope)

            try {
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        viewModel.workspaces.first { it.containsKey("default") && it.containsKey("ha") }
                    }
                }

                val existingHaSession = viewModel.workspaces.value.getValue("ha")
                viewModel.openOrFocusWorkspace("ha")

                assertEquals("ha", viewModel.activeWorkspaceId.value)
                assertSame(existingHaSession, viewModel.workspaces.value.getValue("ha"))
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
            }
        }

    @Test
    fun openOrFocusWorkspaceWarmStartOpensNewWorkspaceAndIgnoresInvalidId() =
        runTest {
            val dataStore = FakePreferencesDataStore()
            dataStore.edit { prefs ->
                prefs[SettingsRepository.KEY_OPEN_WORKSPACES] = "default"
                prefs[SettingsRepository.KEY_ACTIVE_WORKSPACE] = "default"
            }

            val httpClient = createStubHttpClient()
            val viewModel = createViewModel(dataStore, httpClient, backgroundScope)

            try {
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        viewModel.workspaces.first { it.containsKey("default") }
                    }
                }

                viewModel.openOrFocusWorkspace("../escape")
                assertEquals("default", viewModel.activeWorkspaceId.value)
                assertEquals(setOf("default"), viewModel.workspaces.value.keys)

                viewModel.openOrFocusWorkspace("new-repo")
                assertEquals("new-repo", viewModel.activeWorkspaceId.value)
                assertTrue(viewModel.workspaces.value.containsKey("new-repo"))
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
            }
        }

    private fun createViewModel(
        dataStore: DataStore<Preferences>,
        httpClient: HttpClient,
        scope: kotlinx.coroutines.CoroutineScope,
    ): TerminalViewModel =
        TerminalViewModel(
            settingsRepository = SettingsRepository(dataStore),
            httpClient = httpClient,
            clientFactory = { wsId, proxyUrl, user, pass ->
                WorkspaceClient(
                    workspaceId = wsId,
                    proxyHostUrl = proxyUrl,
                    basicUser = user,
                    basicPass = pass,
                    coroutineScope = scope,
                    sessionOpener = { throw IOException("stub") },
                )
            },
        )

    private fun createStubHttpClient(): HttpClient =
        HttpClient(
            MockEngine {
                respond(
                    content = """{"workspaces":[]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            },
        )

    private class FakePreferencesDataStore(
        private val initialEmitDelayMs: Long = 0L,
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> =
            if (initialEmitDelayMs > 0L) {
                flow {
                    delay(initialEmitDelayMs)
                    state.collect { emit(it) }
                }
            } else {
                state
            }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
    }
}
