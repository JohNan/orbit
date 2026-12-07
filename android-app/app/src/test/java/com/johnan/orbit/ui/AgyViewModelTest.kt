package com.johnan.orbit.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.johnan.orbit.network.WorkspaceClient
import com.johnan.orbit.state.SettingsRepository
import com.johnan.orbit.state.TerminalSettings
import com.johnan.orbit.state.TerminalViewModel
import com.johnan.terminal.core.Osc52Policy
import com.johnan.terminal.core.SelectionState
import com.johnan.terminal.core.TerminalColorScheme
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalSelection
import com.johnan.terminal.core.TerminalSelectionLogic
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Collections

@OptIn(ExperimentalCoroutinesApi::class)
class AgyViewModelTest {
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
    fun testBuildWebSocketUrlFormats() {
        // ws scheme with custom port
        val url1 = WorkspaceClient.buildWebSocketUrl("ws://10.0.2.2:7681", "default", "agy")
        assertEquals("ws://10.0.2.2:7681/ws?arg=default&arg=agy", url1)

        // wss scheme
        val url2 = WorkspaceClient.buildWebSocketUrl("wss://example.com", "my-ws", "agy")
        assertEquals("wss://example.com/ws?arg=my-ws&arg=agy", url2)

        // http scheme auto-converts to ws
        val url3 = WorkspaceClient.buildWebSocketUrl("http://localhost:8080", "root", "agy")
        assertEquals("ws://localhost:8080/ws?arg=root&arg=agy", url3)

        // https scheme auto-converts to wss
        val url4 = WorkspaceClient.buildWebSocketUrl("https://secure.host.dev/proxy", "backend", "agy")
        assertEquals("wss://secure.host.dev/proxy?arg=backend&arg=agy", url4)
    }

    @Test
    fun testParseEndpointWithBasicAuth() {
        // Embedded credentials in URL
        val parsed1 = WorkspaceClient.parseEndpoint("https://alice:secret123@orbit.example.com", "default", "agy")
        assertEquals("wss://orbit.example.com/ws?arg=default&arg=agy", parsed1.fullWebSocketUrl)
        assertEquals("alice", parsed1.user)
        assertEquals("secret123", parsed1.pass)

        // Embedded credentials in wss URL with path
        val parsed2 = WorkspaceClient.parseEndpoint("wss://admin:p@ss@custom.proxy.dev/terminal/ws", "ws1", "agy")
        assertEquals("wss://custom.proxy.dev/terminal/ws?arg=ws1&arg=agy", parsed2.fullWebSocketUrl)
        assertEquals("admin", parsed2.user)
        assertEquals("p@ss", parsed2.pass)

        // URL without credentials
        val parsed3 = WorkspaceClient.parseEndpoint("https://orbit.example.com", "default", "agy")
        assertEquals("wss://orbit.example.com/ws?arg=default&arg=agy", parsed3.fullWebSocketUrl)
        assertEquals(null, parsed3.user)
        assertEquals(null, parsed3.pass)
    }

    @Test
    fun testThemeOptions() {
        assertEquals(OrbitDarkTerminalScheme, ThemeOption.ORBIT_DARK.toTerminalColorScheme())
        assertEquals(TerminalColorScheme.DEFAULT, ThemeOption.GITHUB_DARK.toTerminalColorScheme())
        assertEquals(TerminalColorScheme.NORD, ThemeOption.NORD.toTerminalColorScheme())
        assertEquals(ThemeOption.DRACULA, ThemeOption.fromId("dracula"))
        assertEquals(ThemeOption.ORBIT_DARK, ThemeOption.fromId("orbit-dark"))
        assertEquals(ThemeOption.ORBIT_DARK, ThemeOption.fromId("unknown"))
    }

    @Test
    fun testTerminalSettingsDefaults() {
        val settings = TerminalSettings()
        assertEquals("ws://10.0.2.2:7681", settings.proxyHostUrl)
        assertEquals("default", settings.terminalTheme)
        assertEquals(13f, settings.fontSize, 0.001f)
        assertEquals(true, settings.notificationsEnabled)
        assertEquals(false, settings.backgroundMonitorEnabled)
    }

    @Test
    fun testParseApiEndpointFormats() {
        // ws scheme converted to http with /api/workspaces
        val endpoint1 = WorkspaceClient.parseApiEndpoint("ws://10.0.2.2:7681")
        assertEquals("http://10.0.2.2:7681/api/workspaces", endpoint1.fullApiUrl)
        assertEquals(null, endpoint1.user)
        assertEquals(null, endpoint1.pass)

        // ws scheme with /ws stripped
        val endpoint2 = WorkspaceClient.parseApiEndpoint("ws://10.0.2.2:7681/ws")
        assertEquals("http://10.0.2.2:7681/api/workspaces", endpoint2.fullApiUrl)

        // wss scheme converted to https with proxy path
        val endpoint3 = WorkspaceClient.parseApiEndpoint("wss://orbit.example.com/proxy/ws")
        assertEquals("https://orbit.example.com/proxy/api/workspaces", endpoint3.fullApiUrl)

        // Embedded credentials
        val endpoint4 = WorkspaceClient.parseApiEndpoint("https://alice:secret123@orbit.example.com")
        assertEquals("https://orbit.example.com/api/workspaces", endpoint4.fullApiUrl)
        assertEquals("alice", endpoint4.user)
        assertEquals("secret123", endpoint4.pass)

        // Explicit credentials override embedded
        val endpoint5 = WorkspaceClient.parseApiEndpoint("https://alice:secret123@orbit.example.com", user = "bob", pass = "bobpass")
        assertEquals("https://orbit.example.com/api/workspaces", endpoint5.fullApiUrl)
        assertEquals("bob", endpoint5.user)
        assertEquals("bobpass", endpoint5.pass)

        // Already ends with /api/workspaces
        val endpoint6 = WorkspaceClient.parseApiEndpoint("http://localhost:8080/api/workspaces")
        assertEquals("http://localhost:8080/api/workspaces", endpoint6.fullApiUrl)
    }

    @Test
    fun testParseWorkspacesJsonFormats() {
        // Array of strings
        val jsonArrayStrings = """["project-a", "project-b", "/home/user/app"]"""
        assertEquals(listOf("project-a", "project-b", "/home/user/app"), WorkspaceClient.parseWorkspacesJson(jsonArrayStrings))

        // Array of objects with name / id / path
        val jsonArrayObjects = """[{"name": "workspace-1"}, {"id": "workspace-2"}, {"path": "workspace-3"}]"""
        assertEquals(listOf("workspace-1", "workspace-2", "workspace-3"), WorkspaceClient.parseWorkspacesJson(jsonArrayObjects))

        // Object with workspaces array of strings
        val jsonObjectStrings = """{"workspaces": ["ws-alpha", "ws-beta"]}"""
        assertEquals(listOf("ws-alpha", "ws-beta"), WorkspaceClient.parseWorkspacesJson(jsonObjectStrings))

        // Object with workspaces array of objects
        val jsonObjectObjects = """{"workspaces": [{"name": "repo-one"}, {"name": "repo-two"}]}"""
        assertEquals(listOf("repo-one", "repo-two"), WorkspaceClient.parseWorkspacesJson(jsonObjectObjects))

        // Object with directories array
        val jsonDirectories = """{"directories": ["dir1", "dir2"]}"""
        assertEquals(listOf("dir1", "dir2"), WorkspaceClient.parseWorkspacesJson(jsonDirectories))

        // Empty array
        assertEquals(emptyList<String>(), WorkspaceClient.parseWorkspacesJson("[]"))

        // Empty string / invalid json
        assertEquals(emptyList<String>(), WorkspaceClient.parseWorkspacesJson(""))
        assertEquals(emptyList<String>(), WorkspaceClient.parseWorkspacesJson("not valid json"))
    }

    @Test
    fun testFetchAvailableWorkspacesWithMockEngine() =
        runTest {
            var capturedAuthHeader: String? = null
            val mockEngine =
                MockEngine { request ->
                    capturedAuthHeader = request.headers["Authorization"]
                    respond(
                        content = """{"workspaces": ["my-ws-1", "my-ws-2"]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }

            val client = HttpClient(mockEngine)
            val workspaces =
                WorkspaceClient.fetchAvailableWorkspaces(
                    baseUrl = "http://10.0.2.2:7681",
                    user = "testuser",
                    pass = "testpass",
                    client = client,
                )

            assertEquals(listOf("my-ws-1", "my-ws-2"), workspaces)
            val expectedAuth =
                "Basic " +
                    java.util.Base64.getEncoder().encodeToString(
                        "testuser:testpass".toByteArray(java.nio.charset.StandardCharsets.UTF_8),
                    )
            assertEquals(expectedAuth, capturedAuthHeader)
        }

    @Test
    fun testFetchAvailableWorkspacesFailureGracefulFallback() =
        runTest {
            val mockEngine =
                MockEngine {
                    respond(
                        content = "Internal Server Error",
                        status = HttpStatusCode.InternalServerError,
                    )
                }

            val client = HttpClient(mockEngine)
            val workspaces =
                WorkspaceClient.fetchAvailableWorkspaces(
                    baseUrl = "http://10.0.2.2:7681",
                    client = client,
                )

            assertEquals(emptyList<String>(), workspaces)
        }

    @Test
    fun testTerminalEmulatorBracketedPasteFlag() {
        val emulator =
            com.johnan.terminal.core.TerminalEmulator(
                config =
                    com.johnan.terminal.core.terminalConfig {
                        initialRows = 24
                        initialCols = 80
                    },
            )
        val text = "const a = 1\nconst b = 2"
        val payload =
            if (emulator.bracketedPasteModeEnabled) {
                "\u001B[200~$text\u001B[201~"
            } else {
                text
            }
        // Initially bracketed paste is disabled
        assertEquals(text, payload)
    }

    @Test
    fun testWorkspaceTabHasAttentionDefaultAndOverride() {
        val defaultTab = WorkspaceTab(id = "ws1", name = "ws1")
        assertEquals(false, defaultTab.hasAttention)

        val attentionTab = WorkspaceTab(id = "ws2", name = "ws2", hasAttention = true)
        assertEquals(true, attentionTab.hasAttention)
    }

    @Test
    fun testWorkspaceTabAgentStateDefaultAndOverride() {
        val defaultTab = WorkspaceTab(id = "ws1", name = "ws1")
        assertEquals(null, defaultTab.agentState)

        val workingTab = WorkspaceTab(id = "ws2", name = "ws2", agentState = AgentState.WORKING)
        assertEquals(AgentState.WORKING, workingTab.agentState)
    }

    @Test
    fun testAgentStateFromWindowTitle() {
        assertEquals(AgentState.IDLE, AgentState.fromWindowTitle("● idle | agy"))
        assertEquals(AgentState.IDLE, AgentState.fromWindowTitle("ready | agy"))
        assertEquals(AgentState.THINKING, AgentState.fromWindowTitle("◆ thinking | agy"))
        assertEquals(AgentState.WORKING, AgentState.fromWindowTitle("⚙ working | agy"))
        assertEquals(AgentState.WORKING, AgentState.fromWindowTitle("🏃 RUNNING | my-repo"))
        assertEquals(AgentState.TOOL_USE, AgentState.fromWindowTitle("🔧 tool_use | agy"))
        assertEquals(AgentState.TOOL_USE, AgentState.fromWindowTitle("tool | agy"))
        assertEquals(AgentState.REVIEWING, AgentState.fromWindowTitle("🔍 reviewing | agy"))
        assertEquals(AgentState.WAITING, AgentState.fromWindowTitle("⏳ waiting | agy"))
        assertEquals(AgentState.WAITING, AgentState.fromWindowTitle("blocked | agy"))
        assertEquals(AgentState.STARTING, AgentState.fromWindowTitle("🚀 starting | agy"))
        assertEquals(AgentState.STARTING, AgentState.fromWindowTitle("🚀 initializing | agy"))
        assertEquals(AgentState.STARTING, AgentState.fromWindowTitle("authenticating | agy"))
        assertEquals(AgentState.ERROR, AgentState.fromWindowTitle("✖ error | agy"))

        // Non-agent or malformed titles should return null
        assertEquals(null, AgentState.fromWindowTitle(null))
        assertEquals(null, AgentState.fromWindowTitle(""))
        assertEquals(null, AgentState.fromWindowTitle("ubuntu@host: ~/workspace"))
        assertEquals(null, AgentState.fromWindowTitle("| agy"))
        assertEquals(null, AgentState.fromWindowTitle("bash | agy"))
    }

    @Test
    fun testTerminalEmulatorOscTitleToAgentState() =
        runTest {
            val emulator =
                com.johnan.terminal.core.TerminalEmulator(
                    config =
                        com.johnan.terminal.core.terminalConfig {
                            initialRows = 24
                            initialCols = 80
                        },
                )

            emulator.processOutput("\u001B]2;⚙ working | agy\u0007")
            assertEquals(AgentState.WORKING, AgentState.fromWindowTitle(emulator.windowTitle.value))

            emulator.processOutput("\u001B]0;⏳ waiting | agy\u0007")
            assertEquals(AgentState.WAITING, AgentState.fromWindowTitle(emulator.windowTitle.value))

            emulator.processOutput("\u001B]2;● idle | agy\u0007")
            assertEquals(AgentState.IDLE, AgentState.fromWindowTitle(emulator.windowTitle.value))
        }

    @Test
    fun testSessionNotificationManagerConstants() {
        assertEquals("session_attention", com.johnan.orbit.notification.SessionNotificationManager.CHANNEL_ID)
        assertEquals(
            "com.johnan.orbit.action.FOCUS_WORKSPACE",
            com.johnan.orbit.notification.SessionNotificationManager.ACTION_FOCUS_WORKSPACE,
        )
        assertEquals(
            "extra_workspace_id",
            com.johnan.orbit.notification.SessionNotificationManager.EXTRA_WORKSPACE_ID,
        )
    }

    @Test
    fun testTerminalEmulatorKittyGraphicsConfigAndCellDimensions() =
        runTest {
            val responses = mutableListOf<String>()
            val emulator =
                com.johnan.terminal.core.TerminalEmulator(
                    config =
                        com.johnan.terminal.core.terminalConfig {
                            initialRows = 24
                            initialCols = 80
                            kittyGraphicsEnabled = true
                            maxImageMemoryBytes = 32 * 1024 * 1024
                        },
                    onTerminalResponse = { responses.add(it) },
                )
            emulator.setCellDimensionsPx(10, 20)

            // Query cell dimensions in pixels (CSI 16 t) -> CSI 6 ; 20 ; 10 t
            emulator.processOutput("\u001B[16t")
            assertEquals(listOf("\u001B[6;20;10t"), responses)

            // Transmit and display a 1x1 RGB Kitty image (id=7)
            responses.clear()
            emulator.processOutput("\u001B_Ga=T,f=24,s=1,v=1,i=7;AAAA\u001B\\")
            assertEquals(listOf("\u001B_Gi=7;OK\u001B\\"), responses)
            assertEquals(1, emulator.screenState.value.imagePlacements.size)
            assertEquals(
                7,
                emulator.screenState.value.imagePlacements
                    .first()
                    .imageId,
            )
        }

    @Test
    fun testTerminalEmulatorFocusReportingDecMode1004() =
        runTest {
            val responses = mutableListOf<String>()
            val emulator =
                com.johnan.terminal.core.TerminalEmulator(
                    config =
                        com.johnan.terminal.core.terminalConfig {
                            initialRows = 24
                            initialCols = 80
                        },
                    onTerminalResponse = { responses.add(it) },
                )

            // Initially focus reporting is disabled
            assertEquals(false, emulator.screenState.value.focusReportingEnabled)
            assertEquals(null, emulator.reportFocusChanged(true))
            assertEquals(null, emulator.reportFocusChanged(false))
            assertEquals(emptyList<String>(), responses)

            // Enable DEC Mode 1004
            emulator.processOutput("\u001B[?1004h")
            assertEquals(true, emulator.screenState.value.focusReportingEnabled)

            // Focused -> CSI I
            val focusIn = emulator.reportFocusChanged(true)
            assertEquals("\u001B[I", focusIn)
            assertEquals(listOf("\u001B[I"), responses)

            // Unfocused -> CSI O
            responses.clear()
            val focusOut = emulator.reportFocusChanged(false)
            assertEquals("\u001B[O", focusOut)
            assertEquals(listOf("\u001B[O"), responses)

            // Disable DEC Mode 1004
            responses.clear()
            emulator.processOutput("\u001B[?1004l")
            assertEquals(false, emulator.screenState.value.focusReportingEnabled)
            assertEquals(null, emulator.reportFocusChanged(true))
            assertEquals(emptyList<String>(), responses)
        }

    @Test
    fun testTerminalEmulatorOsc133CommandOutputAndOsc7Cwd() =
        runTest {
            val emulator =
                com.johnan.terminal.core.TerminalEmulator(
                    config =
                        com.johnan.terminal.core.terminalConfig {
                            initialRows = 24
                            initialCols = 80
                        },
                )

            // OSC 7 sets current working directory
            emulator.processOutput("\u001B]7;file://localhost/workspace/agy\u0007")
            assertEquals("/workspace/agy", emulator.screenState.value.currentWorkingDirectory)

            // Semantic prompt sequence with OSC 133
            // A: prompt start, B: command start, C: output start, D: command finished
            val shellStream =
                "\u001B]133;A\u0007user@orbit:~$ \u001B]133;B\u0007git status\r\n" +
                    "\u001B]133;C\u0007On branch main\r\nnothing to commit, working tree clean\r\n\u001B]133;D;0\u0007"
            emulator.processOutput(shellStream)

            val output = emulator.extractLastCommandOutput()
            val expected = "On branch main\nnothing to commit, working tree clean"
            assertEquals(expected, output)
            assertEquals(0, emulator.screenState.value.lastExitCode)
        }

    @Test
    fun testSelectionReducerLifecycle() {
        var state: SelectionState = TerminalSelectionLogic.enterCopyMode()
        assertEquals(SelectionState.CopyModeActive, state)

        state = TerminalSelectionLogic.onSingleTap(state, 2, 5)
        assertEquals(SelectionState.StartCursorPlaced(2, 5), state)

        state = TerminalSelectionLogic.startDraggingStartCursor(state, 2, 5)
        assertTrue(state is SelectionState.StartCursorDragging)

        state = TerminalSelectionLogic.updateStartCursor(state, 1, 3)
        assertTrue(state is SelectionState.StartCursorDragging)

        state = TerminalSelectionLogic.finalizeStartCursor(state)
        assertEquals(SelectionState.StartCursorPlaced(1, 3), state)

        state = TerminalSelectionLogic.onSingleTap(state, 4, 10)
        assertEquals(SelectionState.SelectionComplete(TerminalSelection(1, 3, 4, 10)), state)

        state = TerminalSelectionLogic.startDraggingEndCursor(state, 4, 10)
        assertTrue(state is SelectionState.EndCursorDragging)

        state = TerminalSelectionLogic.updateEndCursor(state, 5, 12)
        assertTrue(state is SelectionState.EndCursorDragging)

        state = TerminalSelectionLogic.finalizeEndCursor(state)
        assertEquals(SelectionState.SelectionComplete(TerminalSelection(1, 3, 5, 12)), state)

        state = TerminalSelectionLogic.exitCopyMode()
        assertEquals(SelectionState.None, state)
    }

    @Test
    fun testDirectSelectionAndSelectRange() {
        val dragging = SelectionState.EndCursorDragging(startRow = 3, startCol = 2, endRow = 6, endCol = 15)
        val finalized = TerminalSelectionLogic.finalizeEndCursor(dragging)
        assertEquals(
            SelectionState.SelectionComplete(TerminalSelection(startRow = 3, startCol = 2, endRow = 6, endCol = 15)),
            finalized,
        )

        val rangeSelection = SelectionState.SelectionComplete(TerminalSelection(startRow = 0, startCol = 1, endRow = 2, endCol = 8))
        assertEquals(TerminalSelection(0, 1, 2, 8), rangeSelection.toTerminalSelection())
    }

    @Test
    fun testOsc52AlwaysAllowEmitsClipboardEvents() =
        runTest {
            val emulator =
                com.johnan.terminal.core.TerminalEmulator(
                    config =
                        com.johnan.terminal.core.terminalConfig {
                            initialRows = 24
                            initialCols = 80
                            osc52Policy = Osc52Policy.ALWAYS_ALLOW
                        },
                )
            val clipboardDeferred =
                async(start = CoroutineStart.UNDISPATCHED) {
                    emulator.clipboardEvents.first()
                }
            emulator.processOutput("\u001B]52;c;aGVsbG8=\u0007")
            assertEquals("hello", clipboardDeferred.await())
        }

    @Test
    fun highFrequencyScreenStateDoesNotReEmitUiStateOrTabs() =
        runTest {
            val httpClient = createStubHttpClient()
            val settingsRepository = SettingsRepository(FakePreferencesDataStore())
            val terminalViewModel =
                TerminalViewModel(
                    settingsRepository = settingsRepository,
                    httpClient = httpClient,
                    parserDispatcherFactory = { UnconfinedTestDispatcher(testScheduler) },
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { awaitCancellation() },
                        )
                    },
                )
            val agyViewModel = AgyViewModel(terminalViewModel, settingsRepository)

            try {
                val uiEmissions = Collections.synchronizedList(mutableListOf<AgyUiState>())
                val tabEmissions = Collections.synchronizedList(mutableListOf<List<WorkspaceTab>>())

                val uiJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        agyViewModel.uiState.collect { uiEmissions.add(it) }
                    }
                val tabJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        agyViewModel.uiState
                            .map { it.workspaces }
                            .distinctUntilChanged()
                            .collect { tabEmissions.add(it) }
                    }

                val session =
                    withTimeout(5_000L) {
                        terminalViewModel.workspaces.first { it.containsKey("default") }.getValue("default")
                    }
                withTimeout(5_000L) {
                    agyViewModel.uiState.first { !it.isLoadingWorkspaces && it.workspaces.isNotEmpty() }
                }

                session.emulator.processOutput("warmup\r\n")
                val warmupState =
                    withTimeout(5_000L) {
                        agyViewModel.activeTerminalState.first { it != null && it.toPlainText().contains("warmup") }
                    }
                assertTrue(warmupState?.toPlainText()?.contains("warmup") == true)

                uiEmissions.clear()
                tabEmissions.clear()

                repeat(50) { idx ->
                    session.emulator.processOutput("frame-$idx\r\n")
                }

                val finalScreen =
                    withTimeout(5_000L) {
                        agyViewModel.activeTerminalState.first { it != null && it.toPlainText().contains("frame-49") }
                    }
                assertTrue(finalScreen?.toPlainText()?.contains("frame-49") == true)
                assertEquals(0, uiEmissions.size)
                assertEquals(0, tabEmissions.size)

                uiJob.cancel()
                tabJob.cancel()
            } finally {
                terminalViewModel.workspaces.value.keys
                    .toList()
                    .forEach { terminalViewModel.closeWorkspace(it) }
                httpClient.close()
            }
        }

    @Test
    fun emulatorCurrentWorkingDirectoryPropagatesToWorkspaceTab() =
        runTest {
            val httpClient = createStubHttpClient()
            val settingsRepository = SettingsRepository(FakePreferencesDataStore())
            val terminalViewModel =
                TerminalViewModel(
                    settingsRepository = settingsRepository,
                    httpClient = httpClient,
                    parserDispatcherFactory = { UnconfinedTestDispatcher(testScheduler) },
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            sessionOpener = { awaitCancellation() },
                        )
                    },
                )
            val agyViewModel = AgyViewModel(terminalViewModel, settingsRepository)

            try {
                val uiJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        agyViewModel.uiState.collect {}
                    }
                val session =
                    withTimeout(5_000L) {
                        terminalViewModel.workspaces.first { it.containsKey("default") }.getValue("default")
                    }

                session.emulator.processOutput("\u001B]7;file://localhost/workspace/agy\u0007")

                val updatedState =
                    withTimeout(5_000L) {
                        agyViewModel.uiState.first { state ->
                            state.workspaces
                                .firstOrNull { it.id == "default" }
                                ?.currentWorkingDirectory == "/workspace/agy"
                        }
                    }
                assertEquals(
                    "/workspace/agy",
                    updatedState.workspaces.first { it.id == "default" }.currentWorkingDirectory,
                )
                uiJob.cancel()
            } finally {
                terminalViewModel.workspaces.value.keys
                    .toList()
                    .forEach { terminalViewModel.closeWorkspace(it) }
                httpClient.close()
            }
        }

    @Test
    fun reconnectingConnectionStateMapsToReconnectingTabStatus() =
        runTest {
            val httpClient = createStubHttpClient()
            val settingsRepository = SettingsRepository(FakePreferencesDataStore())
            val terminalViewModel =
                TerminalViewModel(
                    settingsRepository = settingsRepository,
                    httpClient = httpClient,
                    parserDispatcherFactory = { UnconfinedTestDispatcher(testScheduler) },
                    clientFactory = { wsId, proxyUrl, user, pass ->
                        var attempt = 0
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = proxyUrl,
                            basicUser = user,
                            basicPass = pass,
                            coroutineScope = backgroundScope,
                            backoffJitterProvider = { 0.0 },
                            sessionOpener = {
                                if (attempt++ == 0) {
                                    throw IOException("stub")
                                }
                                awaitCancellation()
                            },
                        )
                    },
                )
            val agyViewModel = AgyViewModel(terminalViewModel, settingsRepository)

            try {
                val state =
                    withTimeout(5_000L) {
                        agyViewModel.uiState.first { uiState ->
                            uiState.workspaces
                                .firstOrNull { it.id == "default" }
                                ?.status == ConnectionStatus.RECONNECTING
                        }
                    }
                assertEquals(
                    ConnectionStatus.RECONNECTING,
                    state.workspaces.first { it.id == "default" }.status,
                )
            } finally {
                terminalViewModel.workspaces.value.keys
                    .toList()
                    .forEach { terminalViewModel.closeWorkspace(it) }
                httpClient.close()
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
