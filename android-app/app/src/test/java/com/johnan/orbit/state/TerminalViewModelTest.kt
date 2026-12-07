package com.johnan.orbit.state

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.ViewModelStore
import com.johnan.orbit.network.ConnectionState
import com.johnan.orbit.network.NetworkMonitor
import com.johnan.orbit.network.WorkspaceClient
import com.johnan.orbit.notification.BackgroundMonitorController
import com.johnan.orbit.notification.BackgroundMonitorSummary
import com.johnan.terminal.core.TerminalScreenState
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class TerminalViewModelTest {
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
    fun outputProcessingRunsOnInjectedParserDispatcherNotMain() =
        runTest {
            val mainThreadName = Thread.currentThread().name
            val observedThreads = Collections.synchronizedList(mutableListOf<String>())
            val baseDispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "orbit-parser-test")
                    }.asCoroutineDispatcher()
            val trackingDispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        baseDispatcher.dispatch(
                            context,
                            Runnable {
                                observedThreads.add(Thread.currentThread().name)
                                block.run()
                            },
                        )
                    }
                }

            val httpClient = createStubHttpClient()
            val viewModel =
                TerminalViewModel(
                    settingsRepository = SettingsRepository(FakePreferencesDataStore()),
                    httpClient = httpClient,
                    parserDispatcherFactory = { trackingDispatcher },
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { throw IOException("stub") },
                        )
                    },
                )

            try {
                val session =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            viewModel.workspaces.first { it.containsKey("default") }.getValue("default")
                        }
                    }

                // Ensure the outputFlow collector has subscribed on the parser thread before emitting.
                withContext(baseDispatcher) {}
                observedThreads.clear()

                assertTrue(session.client.emitOutputForTest("hello-bg\r\n".encodeToByteArray()))

                val updatedScreen =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            session.screenState.first { state ->
                                state.toPlainText().contains("hello-bg")
                            }
                        }
                    }

                assertTrue(updatedScreen.toPlainText().contains("hello-bg"))
                assertTrue(observedThreads.isNotEmpty())
                assertTrue(observedThreads.all { it == "orbit-parser-test" })
                assertTrue(observedThreads.none { it == mainThreadName })
            } finally {
                viewModel.closeWorkspace("default")
                httpClient.close()
                baseDispatcher.close()
            }
        }

    @Test
    fun closeWorkspaceCancelsAllPerTabCollectorsAndStopsUpdates() =
        runTest {
            val dispatchers = mutableListOf<ExecutorCoroutineDispatcher>()
            val httpClient = createStubHttpClient()
            val viewModel =
                TerminalViewModel(
                    settingsRepository = SettingsRepository(FakePreferencesDataStore()),
                    httpClient = httpClient,
                    parserDispatcherFactory = {
                        val dispatcher =
                            Executors
                                .newSingleThreadExecutor { runnable ->
                                    Thread(runnable, "orbit-parser-close-test")
                                }.asCoroutineDispatcher()
                        dispatchers.add(dispatcher)
                        dispatcher
                    },
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { throw IOException("stub") },
                        )
                    },
                )

            try {
                viewModel.openWorkspace("tab-a")
                val session =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            viewModel.workspaces.first { it.containsKey("tab-a") }.getValue("tab-a")
                        }
                    }
                val closedClient = session.client
                val closedEmulator = session.emulator

                assertTrue(viewModel.hasActiveSessionJob("tab-a"))

                dispatchers.forEach { withContext(it) {} }

                val screenBeforeClose = closedEmulator.screenState.value
                viewModel.closeWorkspace("tab-a")

                assertFalse(viewModel.hasActiveSessionJob("tab-a"))
                assertFalse(viewModel.workspaces.value.containsKey("tab-a"))

                closedClient.emitOutputForTest("after-close\r\n".encodeToByteArray())
                dispatchers.forEach { withContext(it) {} }
                withContext(Dispatchers.Default) { delay(50) }
                assertFalse(
                    closedEmulator.screenState.value
                        .toPlainText()
                        .contains("after-close"),
                )
                assertTrue(closedEmulator.screenState.value === screenBeforeClose)

                closedEmulator.processOutput("\u001B]2;⚙ working | agy\u0007")
                withContext(Dispatchers.Default) { delay(50) }
                assertNull(viewModel.agentStateMap.value["tab-a"])

                closedEmulator.processOutput("\u0007")
                withContext(Dispatchers.Default) { delay(50) }
                assertFalse(viewModel.attentionMap.value["tab-a"] == true)
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
                dispatchers.forEach { it.close() }
            }
        }

    @Test
    fun perWorkspaceResizeDebouncePreservesRapidTabSwitches() =
        runTest {
            val httpClient = createStubHttpClient()
            val viewModel =
                TerminalViewModel(
                    settingsRepository = SettingsRepository(FakePreferencesDataStore()),
                    httpClient = httpClient,
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { throw IOException("stub") },
                        )
                    },
                )

            try {
                viewModel.openWorkspace("tab-a")
                viewModel.openWorkspace("tab-b")
                val tabA =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            viewModel.workspaces.first { it.containsKey("tab-a") }.getValue("tab-a")
                        }
                    }
                val tabB =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            viewModel.workspaces.first { it.containsKey("tab-b") }.getValue("tab-b")
                        }
                    }

                // Rapidly resize tab-a, switch to tab-b, and resize tab-b within the 250ms debounce window
                viewModel.resizeTerminal(rows = 40, cols = 120, workspaceId = "tab-a")
                viewModel.switchWorkspace("tab-b")
                viewModel.resizeTerminal(rows = 35, cols = 100, workspaceId = "tab-b")

                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        tabA.screenState.first { it.rows.size == 40 && it.rows.first().size == 120 }
                        tabB.screenState.first { it.rows.size == 35 && it.rows.first().size == 100 }
                    }
                }

                assertEquals(40, tabA.screenState.value.rows.size)
                assertEquals(
                    120,
                    tabA.screenState.value.rows
                        .first()
                        .size,
                )
                assertEquals(35, tabB.screenState.value.rows.size)
                assertEquals(
                    100,
                    tabB.screenState.value.rows
                        .first()
                        .size,
                )
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
            }
        }

    @Test
    fun startupWaitsForSettingsBeforeOpeningWorkspacesAndDiscovery() =
        runTest {
            val dataStore = FakePreferencesDataStore(initialEmitDelayMs = 60L)
            dataStore.edit { prefs ->
                prefs[SettingsRepository.KEY_PROXY_HOST_URL] = "https://remote.orbit.dev"
                prefs[SettingsRepository.KEY_HTTP_BASIC_USER] = "alice"
                prefs[SettingsRepository.KEY_HTTP_BASIC_PASS] = "secret"
                prefs[SettingsRepository.KEY_OPEN_WORKSPACES] = "ws-alpha,ws-beta"
                prefs[SettingsRepository.KEY_ACTIVE_WORKSPACE] = "ws-beta"
                prefs[SettingsRepository.KEY_NOTIFICATIONS_ENABLED] = false
            }

            val requestedUrls = Collections.synchronizedList(mutableListOf<String>())
            val openedClients = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            val httpClient =
                HttpClient(
                    MockEngine { request ->
                        requestedUrls.add(request.url.toString())
                        respond(
                            content = """{"workspaces":["ws-alpha","ws-beta"]}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    },
                )

            val viewModel =
                TerminalViewModel(
                    settingsRepository = SettingsRepository(dataStore),
                    httpClient = httpClient,
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        openedClients.add(wsId to proxyUrl)
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { throw IOException("stub") },
                        )
                    },
                )

            try {
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        viewModel.workspaces.first { it.containsKey("ws-alpha") && it.containsKey("ws-beta") }
                        viewModel.availableWorkspaces.first { it.contains("ws-alpha") }
                    }
                }

                assertEquals("ws-beta", viewModel.activeWorkspaceId.value)
                assertTrue(openedClients.none { (_, url) -> url.contains("10.0.2.2") })
                assertEquals(
                    listOf("ws-alpha" to "https://remote.orbit.dev", "ws-beta" to "https://remote.orbit.dev"),
                    openedClients.toList(),
                )
                assertTrue(requestedUrls.none { it.contains("10.0.2.2") })
                assertEquals(listOf("https://remote.orbit.dev/api/workspaces"), requestedUrls.toList())
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
            }
        }

    @Test
    fun networkMonitorAvailabilityTriggersReconnectAndStopsOnClear() =
        runTest {
            val httpClient = createStubHttpClient()
            val networkMonitor = FakeNetworkMonitor()
            val openAttempts = AtomicInteger(0)
            val viewModel =
                TerminalViewModel(
                    settingsRepository = SettingsRepository(FakePreferencesDataStore()),
                    httpClient = httpClient,
                    networkMonitor = networkMonitor,
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = {
                                openAttempts.incrementAndGet()
                                throw IOException("stub")
                            },
                            backoffJitterProvider = { 1.0 },
                        )
                    },
                )

            val store = ViewModelStore()
            store.put("terminal", viewModel)

            try {
                val session =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            viewModel.workspaces.first { it.containsKey("default") }.getValue("default")
                        }
                    }

                // Wait for first failed connection attempt entering 1,000ms backoff
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        session.client.connectionState.first { it is ConnectionState.Error }
                    }
                }
                val attemptsBeforeNetwork = openAttempts.get()
                assertTrue(attemptsBeforeNetwork >= 1)

                // Emit network availability; reconnect must fire well before the 1,000ms backoff expires
                networkMonitor.emitAvailable()

                withContext(Dispatchers.Default) {
                    withTimeout(450L) {
                        while (openAttempts.get() <= attemptsBeforeNetwork) {
                            delay(10)
                        }
                    }
                }
                assertTrue(openAttempts.get() > attemptsBeforeNetwork)
            } finally {
                store.clear()
                assertTrue(networkMonitor.stopped)
                httpClient.close()
            }
        }

    @Test
    fun cwdMapUpdatesFromOsc7AndCleansUpOnClose() =
        runTest {
            val httpClient = createStubHttpClient()
            val parserDispatcher =
                Executors
                    .newSingleThreadExecutor { runnable ->
                        Thread(runnable, "orbit-cwd-test")
                    }.asCoroutineDispatcher()
            val viewModel =
                TerminalViewModel(
                    settingsRepository = SettingsRepository(FakePreferencesDataStore()),
                    httpClient = httpClient,
                    parserDispatcherFactory = { parserDispatcher },
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { throw IOException("stub") },
                        )
                    },
                )

            try {
                val session =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            viewModel.workspaces.first { it.containsKey("default") }.getValue("default")
                        }
                    }
                withContext(parserDispatcher) {}

                assertTrue(session.client.emitOutputForTest("\u001B]7;file://localhost/workspace/agy\u0007".encodeToByteArray()))

                val updatedCwd =
                    withContext(Dispatchers.Default) {
                        withTimeout(5_000L) {
                            viewModel.cwdMap.first { it["default"] == "/workspace/agy" }
                        }
                    }
                assertEquals("/workspace/agy", updatedCwd["default"])

                viewModel.closeWorkspace("default")
                assertNull(viewModel.cwdMap.value["default"])
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
                parserDispatcher.close()
            }
        }

    @Test
    fun backgroundMonitorControllerSyncsStateAndCounts() =
        runTest {
            val httpClient = createStubHttpClient()
            val controller = RecordingBackgroundMonitorController()
            val dispatchers = mutableListOf<ExecutorCoroutineDispatcher>()
            val viewModel =
                TerminalViewModel(
                    settingsRepository = SettingsRepository(FakePreferencesDataStore()),
                    httpClient = httpClient,
                    backgroundMonitorController = controller,
                    parserDispatcherFactory = {
                        val dispatcher =
                            Executors
                                .newSingleThreadExecutor { runnable ->
                                    Thread(runnable, "orbit-monitor-test")
                                }.asCoroutineDispatcher()
                        dispatchers.add(dispatcher)
                        dispatcher
                    },
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { throw IOException("stub") },
                        )
                    },
                )

            try {
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        viewModel.workspaces.first { it.containsKey("default") }
                    }
                }

                // Disabled by default
                assertFalse(controller.lastShouldRun ?: true)

                viewModel.updateBackgroundMonitorEnabled(true)
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        while (controller.lastShouldRun != true) {
                            delay(10)
                        }
                    }
                }
                assertEquals(1, controller.lastSummary?.openCount)

                viewModel.openWorkspace("tab-b")
                viewModel.openWorkspace("tab-c")
                dispatchers.forEach { withContext(it) {} }

                val defaultSession = viewModel.workspaces.value.getValue("default")
                val tabB = viewModel.workspaces.value.getValue("tab-b")
                val tabC = viewModel.workspaces.value.getValue("tab-c")

                defaultSession.client.emitOutputForTest("\u001B]2;⚙ working | agy\u0007".encodeToByteArray())
                tabB.client.emitOutputForTest("\u001B]2;⏳ waiting | agy\u0007".encodeToByteArray())
                tabC.client.emitOutputForTest("\u001B]2;✖ error | agy\u0007".encodeToByteArray())

                val expectedSummary =
                    BackgroundMonitorSummary(
                        openCount = 3,
                        workingCount = 1,
                        waitingCount = 1,
                        errorCount = 1,
                    )
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        while (controller.lastSummary != expectedSummary) {
                            delay(10)
                        }
                    }
                }
                assertTrue(controller.lastShouldRun == true)
                assertEquals(expectedSummary, controller.lastSummary)

                viewModel.updateNotificationsEnabled(false)
                withContext(Dispatchers.Default) {
                    withTimeout(5_000L) {
                        while (controller.lastShouldRun != false) {
                            delay(10)
                        }
                    }
                }
                assertFalse(controller.lastShouldRun ?: true)
            } finally {
                viewModel.workspaces.value.keys
                    .toList()
                    .forEach { viewModel.closeWorkspace(it) }
                httpClient.close()
                dispatchers.forEach { it.close() }
            }
        }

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

    private fun TerminalScreenState.toPlainText(): String =
        rows.joinToString("\n") { row ->
            row.joinToString("") { it.glyphString() }
        }

    private class FakeNetworkMonitor : NetworkMonitor {
        private val events = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

        @Volatile
        var stopped: Boolean = false
            private set

        override val networkAvailableEvents: Flow<Unit> = events

        fun emitAvailable() {
            events.tryEmit(Unit)
        }

        override fun stop() {
            stopped = true
        }
    }

    private class RecordingBackgroundMonitorController : BackgroundMonitorController {
        @Volatile
        var lastShouldRun: Boolean? = null
            private set

        @Volatile
        var lastSummary: BackgroundMonitorSummary? = null
            private set

        override fun syncState(
            shouldRun: Boolean,
            summary: BackgroundMonitorSummary,
        ) {
            lastShouldRun = shouldRun
            lastSummary = summary
        }
    }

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
