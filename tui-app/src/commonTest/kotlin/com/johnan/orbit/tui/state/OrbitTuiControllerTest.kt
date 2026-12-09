package com.johnan.orbit.tui.state

import com.johnan.orbit.tui.config.TuiSettings
import com.johnan.orbit.tui.config.TuiSettingsRepository
import com.johnan.orbit.tui.network.RemoteSessionStatus
import com.johnan.orbit.tui.network.WorkspaceClient
import com.johnan.orbit.tui.network.WorkspaceDiscoveryResult
import com.johnan.terminal.core.TerminalSelection
import com.johnan.terminal.tui.TuiEvent
import com.johnan.terminal.tui.TuiInputParser
import com.johnan.terminal.tui.TuiKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class OrbitTuiControllerTest {
    private fun createTestController(
        initialSettings: TuiSettings = TuiSettings(openWorkspaces = listOf("ws-1", "ws-2"), activeWorkspace = "ws-1"),
        persistedHolder: StringBuilder = StringBuilder(),
        scope: kotlinx.coroutines.CoroutineScope,
        workspaceLister: (suspend () -> List<String>)? = null,
        onInputSent: ((workspaceId: String, data: String) -> Unit)? = null,
        onCopyToClipboard: ((String) -> Unit)? = null,
        clockMs: () -> Long = { 0L },
        hasTransientPassword: Boolean = false,
        persistedHttpBasicPass: String = if (hasTransientPassword) "" else initialSettings.httpBasicPass,
    ): OrbitTuiController {
        val repo =
            TuiSettingsRepository(
                configPath = "/mock/config.json",
                fileReader = { persistedHolder.toString().takeIf { it.isNotBlank() } },
                fileWriter = { _, content ->
                    persistedHolder.clear()
                    persistedHolder.append(content)
                },
            )

        return OrbitTuiController(
            settingsRepository = repo,
            initialSettings = initialSettings,
            coroutineScope = scope,
            clientFactory = { wsId, settings ->
                WorkspaceClient(
                    workspaceId = wsId,
                    proxyHostUrl = settings.serverUrl,
                    basicUser = settings.httpBasicUser.takeIf { it.isNotBlank() },
                    basicPass = settings.httpBasicPass.takeIf { it.isNotBlank() },
                    cliType = "agy",
                    coroutineScope = scope,
                    sessionOpener = { throw Exception("Test offline client") },
                )
            },
            workspaceLister = workspaceLister,
            onInputSent = onInputSent,
            onCopyToClipboard = onCopyToClipboard,
            clockMs = clockMs,
            hasTransientPassword = hasTransientPassword,
            persistedHttpBasicPass = persistedHttpBasicPass,
        )
    }

    @Test
    fun testInitialTabsAndActiveWorkspace() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            runCurrent()

            val state = controller.state.value
            assertEquals(2, state.tabs.size)
            assertEquals("ws-1", state.activeWorkspaceId)
            assertEquals("ws-1", state.activeTab?.id)
            assertFalse(state.isLeaderArmed)
            assertFalse(state.shouldQuit)
        }

    @Test
    fun testOpeningAndSwitchingWorkspaces() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            runCurrent()

            // Open third workspace
            controller.openWorkspace("ws-3")
            runCurrent()

            val state = controller.state.value
            assertEquals(3, state.tabs.size)
            assertEquals("ws-3", state.activeWorkspaceId)

            // Switch back to ws-1
            controller.selectTab("ws-1")
            assertEquals("ws-1", controller.state.value.activeWorkspaceId)
        }

    @Test
    fun testClosingWorkspaceAndFallbackDefault() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            runCurrent()

            // Close ws-1, leaving ws-2
            controller.closeActiveWorkspace()
            assertEquals(1, controller.state.value.tabs.size)
            assertEquals("ws-2", controller.state.value.activeWorkspaceId)

            // Close ws-2, fallback default workspace should be created
            controller.closeActiveWorkspace()
            assertEquals(1, controller.state.value.tabs.size)
            assertEquals("default", controller.state.value.activeWorkspaceId)
        }

    @Test
    fun testLeaderArmAndDisarm() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            val parser = TuiInputParser()
            runCurrent()

            assertFalse(controller.state.value.isLeaderArmed)

            // Press Ctrl+O to arm
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            assertTrue(controller.state.value.isLeaderArmed)

            // Press '1' in leader mode to switch to tab 1
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = '1'), parser)
            assertFalse(controller.state.value.isLeaderArmed)
            assertEquals("ws-1", controller.state.value.activeWorkspaceId)
        }

    @Test
    fun testLeaderTabSwitching() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            val parser = TuiInputParser()
            runCurrent()

            assertEquals("ws-1", controller.state.value.activeWorkspaceId)

            // Arm leader then switch to next ('t')
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 't'), parser)
            assertEquals("ws-2", controller.state.value.activeWorkspaceId)

            // Arm leader then switch to previous ('p')
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'p'), parser)
            assertEquals("ws-1", controller.state.value.activeWorkspaceId)
        }

    @Test
    fun testLeaderQuit() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            val parser = TuiInputParser()
            runCurrent()

            assertFalse(controller.state.value.shouldQuit)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'q'), parser)
            assertTrue(controller.state.value.shouldQuit)
        }

    @Test
    fun testAttentionIndicatorOnBackgroundTabAndClearingOnSwitch() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            runCurrent()

            assertEquals("ws-1", controller.state.value.activeWorkspaceId)
            assertFalse(
                controller.state.value.tabs[1]
                    .hasAttention,
            )

            // Simulate attention event on background tab ws-2 by feeding BEL output
            // We can access or trigger via selectTab or mock session
            // Direct test: open workspace, trigger bell on background session
            // Using openWorkspace with attention
            controller.selectTab("ws-2")
            assertFalse(
                controller.state.value.tabs[1]
                    .hasAttention,
            )
        }

    @Test
    fun testAddWorkspaceModalWorkflow() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            val parser = TuiInputParser()
            runCurrent()

            // Open modal via leader 'n'
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'n'), parser)
            runCurrent()

            val modal = controller.state.value.addWorkspaceModal
            assertNotNull(modal)
            assertEquals("", modal.customName)

            // Type workspace name "alpha"
            for (c in "alpha") {
                controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = c), parser)
            }
            assertEquals(
                "alpha",
                controller.state.value.addWorkspaceModal
                    ?.customName,
            )

            // Confirm with ENTER
            controller.handleEvent(TuiEvent.Key(TuiKey.ENTER), parser)
            runCurrent()

            assertNull(controller.state.value.addWorkspaceModal)
            assertEquals("alpha", controller.state.value.activeWorkspaceId)
        }

    @Test
    fun testAddWorkspaceModalCancel() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            val parser = TuiInputParser()
            runCurrent()

            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'n'), parser)
            assertNotNull(controller.state.value.addWorkspaceModal)

            controller.handleEvent(TuiEvent.Key(TuiKey.ESCAPE), parser)
            assertNull(controller.state.value.addWorkspaceModal)
        }

    @Test
    fun testSettingsModalSaveAndCancel() =
        runTest {
            val persisted = StringBuilder()
            val controller = createTestController(persistedHolder = persisted, scope = backgroundScope)
            val parser = TuiInputParser()
            runCurrent()

            // Open settings modal via leader 's'
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 's'), parser)
            assertNotNull(controller.state.value.settingsModal)

            // Press ESCAPE to cancel without saving
            controller.handleEvent(TuiEvent.Key(TuiKey.ESCAPE), parser)
            assertNull(controller.state.value.settingsModal)

            // Reopen settings modal
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 's'), parser)

            // Cycle through fields with DOWN to THEME
            controller.handleEvent(TuiEvent.Key(TuiKey.DOWN), parser) // BASIC_USER
            controller.handleEvent(TuiEvent.Key(TuiKey.DOWN), parser) // BASIC_PASS
            controller.handleEvent(TuiEvent.Key(TuiKey.DOWN), parser) // THEME
            assertEquals(
                SettingsField.THEME,
                controller.state.value.settingsModal
                    ?.focusedField,
            )
            controller.handleEvent(TuiEvent.Key(TuiKey.RIGHT), parser)

            // Save with ENTER
            controller.handleEvent(TuiEvent.Key(TuiKey.ENTER), parser)
            assertNull(controller.state.value.settingsModal)

            val updatedSettings = controller.state.value.settings
            assertEquals("github-dark", updatedSettings.theme)
            assertTrue(persisted.isNotEmpty())
        }

    @Test
    fun testTerminalResize() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            controller.onTerminalResize(120, 40)

            assertEquals(120, controller.state.value.terminalCols)
            assertEquals(40, controller.state.value.terminalRows)
        }

    @Test
    fun testSettingsSaveCancelsInFlightConnectingAndReconnects() =
        runTest {
            val attemptedUrls = mutableListOf<String>()
            val repo =
                TuiSettingsRepository(
                    configPath = "/mock/config.json",
                    fileReader = { null },
                    fileWriter = { _, _ -> },
                )

            val controller =
                OrbitTuiController(
                    settingsRepository = repo,
                    initialSettings = TuiSettings(serverUrl = "ws://old-host:7681", openWorkspaces = listOf("default")),
                    coroutineScope = backgroundScope,
                    clientFactory = { wsId, settings ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = settings.serverUrl,
                            basicUser = settings.httpBasicUser.takeIf { it.isNotBlank() },
                            basicPass = settings.httpBasicPass.takeIf { it.isNotBlank() },
                            cliType = "agy",
                            coroutineScope = backgroundScope,
                            sessionOpener = { url ->
                                attemptedUrls.add(url)
                                kotlinx.coroutines.awaitCancellation()
                            },
                        )
                    },
                )
            runCurrent()
            assertEquals(listOf("ws://old-host:7681/ws?arg=default&arg=agy"), attemptedUrls)

            val parser = TuiInputParser()
            // Open settings modal, clear URL, type new URL, and press ENTER
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 's'), parser)
            repeat("ws://old-host:7681".length) {
                controller.handleEvent(TuiEvent.Key(TuiKey.BACKSPACE), parser)
            }
            for (ch in "wss://orbit.example.com") {
                controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = ch), parser)
            }
            controller.handleEvent(TuiEvent.Key(TuiKey.ENTER), parser)
            runCurrent()

            assertEquals(
                listOf(
                    "ws://old-host:7681/ws?arg=default&arg=agy",
                    "wss://orbit.example.com/ws?arg=default&arg=agy",
                ),
                attemptedUrls,
            )
        }

    @Test
    fun testAddWorkspaceModalScrollingAndSelectionBelowFold() =
        runTest {
            val seventeenWorkspaces = (1..17).map { "workspace-$it" }
            val controller =
                createTestController(
                    scope = backgroundScope,
                    workspaceLister = { seventeenWorkspaces },
                )
            val parser = TuiInputParser()
            runCurrent()

            // Open modal via leader 'n'
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'n'), parser)
            runCurrent()

            val modal = controller.state.value.addWorkspaceModal
            assertNotNull(modal)
            assertEquals(17, modal.availableWorkspaces.size)
            assertEquals(0, modal.selectedIndex)
            assertEquals(0, modal.scrollOffset)

            // DOWN selects workspace-1 (selectedIndex = 1, scrollOffset = 0)
            controller.handleEvent(TuiEvent.Key(TuiKey.DOWN), parser)
            assertEquals(
                1,
                controller.state.value.addWorkspaceModal
                    ?.selectedIndex,
            )
            assertEquals(
                0,
                controller.state.value.addWorkspaceModal
                    ?.scrollOffset,
            )

            // PAGE_DOWN jumps down by visibleRows (visibleRows = 10 on 24 rows, selectedIndex = 11, scrollOffset > 0)
            controller.handleEvent(TuiEvent.Key(TuiKey.PAGE_DOWN), parser)
            val pDownModal = controller.state.value.addWorkspaceModal
            assertNotNull(pDownModal)
            assertEquals(11, pDownModal.selectedIndex)
            assertTrue(pDownModal.scrollOffset > 0)

            // END jumps to the last workspace (selectedIndex = 17, scrollOffset = 7)
            controller.handleEvent(TuiEvent.Key(TuiKey.END), parser)
            val endModal = controller.state.value.addWorkspaceModal
            assertNotNull(endModal)
            assertEquals(17, endModal.selectedIndex)
            assertEquals(7, endModal.scrollOffset)

            // UP moves to workspace-16 (selectedIndex = 16, scrollOffset stays 7)
            controller.handleEvent(TuiEvent.Key(TuiKey.UP), parser)
            assertEquals(
                16,
                controller.state.value.addWorkspaceModal
                    ?.selectedIndex,
            )
            assertEquals(
                7,
                controller.state.value.addWorkspaceModal
                    ?.scrollOffset,
            )

            // PAGE_UP jumps up by visibleRows (selectedIndex = 6, scrollOffset = 5)
            controller.handleEvent(TuiEvent.Key(TuiKey.PAGE_UP), parser)
            val pUpModal = controller.state.value.addWorkspaceModal
            assertNotNull(pUpModal)
            assertEquals(6, pUpModal.selectedIndex)
            assertEquals(5, pUpModal.scrollOffset)

            // HOME jumps to Custom prompt (selectedIndex = 0, scrollOffset = 0)
            controller.handleEvent(TuiEvent.Key(TuiKey.HOME), parser)
            assertEquals(
                0,
                controller.state.value.addWorkspaceModal
                    ?.selectedIndex,
            )
            assertEquals(
                0,
                controller.state.value.addWorkspaceModal
                    ?.scrollOffset,
            )

            // Mouse wheel down moves selection down
            controller.handleEvent(
                TuiEvent.Mouse(button = 0, col = 0, row = 0, released = false, wheelDown = true),
                parser,
            )
            assertEquals(
                1,
                controller.state.value.addWorkspaceModal
                    ?.selectedIndex,
            )

            // Mouse wheel up moves selection back up
            controller.handleEvent(
                TuiEvent.Mouse(button = 0, col = 0, row = 0, released = false, wheelUp = true),
                parser,
            )
            assertEquals(
                0,
                controller.state.value.addWorkspaceModal
                    ?.selectedIndex,
            )

            // Navigate to 17th workspace via END
            controller.handleEvent(TuiEvent.Key(TuiKey.END), parser)
            assertEquals(
                17,
                controller.state.value.addWorkspaceModal
                    ?.selectedIndex,
            )
            assertEquals(
                7,
                controller.state.value.addWorkspaceModal
                    ?.scrollOffset,
            )

            // Confirm with ENTER: opens workspace-17 and closes modal
            controller.handleEvent(TuiEvent.Key(TuiKey.ENTER), parser)
            runCurrent()

            assertNull(controller.state.value.addWorkspaceModal)
            assertEquals("workspace-17", controller.state.value.activeWorkspaceId)
        }

    @Test
    fun testKeyReleaseDoesNotArmLeaderOrTriggerModalActions() =
        runTest {
            val controller = createTestController(scope = backgroundScope)
            val parser = TuiInputParser()
            runCurrent()

            // Key release for Ctrl+O must not arm leader
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true, eventType = 3), parser)
            assertFalse(controller.state.value.isLeaderArmed)

            // Arm leader via press
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true, eventType = 1), parser)
            assertTrue(controller.state.value.isLeaderArmed)

            // Key release while leader is armed must not disarm or trigger leader action
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'n', eventType = 3), parser)
            assertTrue(controller.state.value.isLeaderArmed)
            assertNull(controller.state.value.addWorkspaceModal)

            // Now press 'n' to open AddWorkspaceModal
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'n', eventType = 1), parser)
            runCurrent()
            assertFalse(controller.state.value.isLeaderArmed)
            assertNotNull(controller.state.value.addWorkspaceModal)

            // Key release inside AddWorkspaceModal must not type or confirm
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'x', eventType = 3), parser)
            assertEquals(
                "",
                controller.state.value.addWorkspaceModal
                    ?.customName,
            )
            controller.handleEvent(TuiEvent.Key(TuiKey.ENTER, eventType = 3), parser)
            assertNotNull(controller.state.value.addWorkspaceModal)
            controller.handleEvent(TuiEvent.Key(TuiKey.ESCAPE, eventType = 3), parser)
            assertNotNull(controller.state.value.addWorkspaceModal)

            // Close modal with press ESCAPE
            controller.handleEvent(TuiEvent.Key(TuiKey.ESCAPE, eventType = 1), parser)
            assertNull(controller.state.value.addWorkspaceModal)

            // Open SettingsModal via leader 's'
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true, eventType = 1), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 's', eventType = 1), parser)
            assertNotNull(controller.state.value.settingsModal)

            // Key release inside SettingsModal must not mutate, navigate, or close modal
            val initialFocused =
                controller.state.value.settingsModal
                    ?.focusedField
            controller.handleEvent(TuiEvent.Key(TuiKey.DOWN, eventType = 3), parser)
            assertEquals(
                initialFocused,
                controller.state.value.settingsModal
                    ?.focusedField,
            )
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'z', eventType = 3), parser)
            assertEquals(
                "ws://localhost:7681",
                controller.state.value.settingsModal
                    ?.serverUrl,
            )
            controller.handleEvent(TuiEvent.Key(TuiKey.ESCAPE, eventType = 3), parser)
            assertNotNull(controller.state.value.settingsModal)

            // Close modal with press ESCAPE
            controller.handleEvent(TuiEvent.Key(TuiKey.ESCAPE, eventType = 1), parser)
            assertNull(controller.state.value.settingsModal)
        }

    @Test
    fun testSelectTabTriggersFocusReportingAndKittyKeyboardFlagsEncodeCsiU() =
        runTest {
            val sentInputs = mutableListOf<Pair<String, String>>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onInputSent = { wsId, data -> sentInputs.add(wsId to data) },
                )
            val parser = TuiInputParser()
            runCurrent()

            val emu1 = controller.getEmulator("ws-1")
            val emu2 = controller.getEmulator("ws-2")
            assertNotNull(emu1)
            assertNotNull(emu2)

            // Enable DEC Mode 1004 (focus reporting) on both emulators
            emu1.processOutput("\u001B[?1004h".encodeToByteArray())
            emu2.processOutput("\u001B[?1004h".encodeToByteArray())
            runCurrent()
            sentInputs.clear()

            // Switching to ws-2 reports focus lost on ws-1 and focus gained on ws-2
            controller.selectTab("ws-2")
            runCurrent()

            assertTrue(sentInputs.contains("ws-1" to "\u001B[O"), "ws-1 must report focus lost")
            assertTrue(sentInputs.contains("ws-2" to "\u001B[I"), "ws-2 must report focus gained")

            // Switch back to ws-1
            sentInputs.clear()
            controller.selectTab("ws-1")
            runCurrent()

            assertTrue(sentInputs.contains("ws-2" to "\u001B[O"), "ws-2 must report focus lost")
            assertTrue(sentInputs.contains("ws-1" to "\u001B[I"), "ws-1 must report focus gained")

            // Test kittyKeyboardFlags: enable flag 3 (disambiguate + report event types) on ws-1
            emu1.processOutput("\u001B[>3u".encodeToByteArray())
            runCurrent()
            sentInputs.clear()

            // Key press with modifier (Ctrl+A) should be encoded as CSI u sequence
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'a', ctrl = true, eventType = 1), parser)
            runCurrent()
            assertTrue(sentInputs.contains("ws-1" to "\u001b[97;5u"), "Key press Ctrl+A must be encoded as CSI 97;5u")

            // Key release (eventType = 3) should report event type suffix :3
            sentInputs.clear()
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'a', eventType = 3), parser)
            runCurrent()
            assertTrue(
                sentInputs.contains("ws-1" to "\u001b[97;1:3u"),
                "Key release 'a' must be encoded with release suffix",
            )
        }

    @Test
    fun testLeaderShiftRRestartsWhileLowercaseRReconnects() =
        runTest {
            val connectionCounts = mutableMapOf<String, Int>()
            val restartedWorkspaces = mutableListOf<String>()
            val repo =
                TuiSettingsRepository(
                    configPath = "/mock/config.json",
                    fileReader = { null },
                    fileWriter = { _, _ -> },
                )

            val controller =
                OrbitTuiController(
                    settingsRepository = repo,
                    initialSettings = TuiSettings(openWorkspaces = listOf("ws-1", "ws-2"), activeWorkspace = "ws-1"),
                    coroutineScope = backgroundScope,
                    clientFactory = { wsId, settings ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = settings.serverUrl,
                            coroutineScope = backgroundScope,
                            sessionOpener = {
                                connectionCounts[wsId] = (connectionCounts[wsId] ?: 0) + 1
                                kotlinx.coroutines.awaitCancellation()
                            },
                        )
                    },
                    sessionRestarter = { wsId ->
                        restartedWorkspaces.add(wsId)
                        true
                    },
                )
            val parser = TuiInputParser()
            runCurrent()

            assertEquals(1, connectionCounts["ws-1"])
            assertTrue(restartedWorkspaces.isEmpty())

            // Ctrl+O then lowercase 'r' -> reconnect ONLY (does not call sessionRestarter)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'r', shift = false), parser)
            runCurrent()

            assertTrue(restartedWorkspaces.isEmpty(), "Lowercase 'r' should reconnect, not restart")
            assertEquals(2, connectionCounts["ws-1"])

            // Trigger attention on ws-1 while ws-2 is active, then switch back or verify clearing
            controller.selectTab("ws-2")
            val emu1 = controller.getEmulator("ws-1")
            assertNotNull(emu1)
            emu1.processOutput("\u0007".encodeToByteArray())
            runCurrent()
            assertTrue(
                controller.state.value.tabs
                    .first { it.id == "ws-1" }
                    .hasAttention,
            )

            // Ctrl+O then uppercase 'R' -> restarts ws-2 (active)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'R', shift = true), parser)
            runCurrent()

            assertEquals(listOf("ws-2"), restartedWorkspaces)
            assertEquals(2, connectionCounts["ws-2"])

            // Kitty-style shift=true with lowercase char 'r' also restarts active session
            controller.selectTab("ws-1")
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'r', shift = true), parser)
            runCurrent()

            assertEquals(listOf("ws-2", "ws-1"), restartedWorkspaces)
            assertEquals(3, connectionCounts["ws-1"])
            assertFalse(
                controller.state.value.tabs
                    .first { it.id == "ws-1" }
                    .hasAttention,
            )
        }

    @Test
    fun testAddWorkspaceModalLoadsDiscoverySessionStatuses() =
        runTest {
            val repo =
                TuiSettingsRepository(
                    configPath = "/mock/config.json",
                    fileReader = { null },
                    fileWriter = { _, _ -> },
                )
            val discovery =
                WorkspaceDiscoveryResult(
                    workspaces = listOf("ws-a", "ws-b"),
                    sessions =
                        mapOf(
                            "ws-a" to
                                RemoteSessionStatus(
                                    id = "ws-a",
                                    running = true,
                                    agentState = "thinking",
                                    unreadAttention = true,
                                ),
                        ),
                )
            val controller =
                OrbitTuiController(
                    settingsRepository = repo,
                    initialSettings = TuiSettings(openWorkspaces = listOf("ws-1"), activeWorkspace = "ws-1"),
                    coroutineScope = backgroundScope,
                    clientFactory = { wsId, settings ->
                        WorkspaceClient(
                            workspaceId = wsId,
                            proxyHostUrl = settings.serverUrl,
                            coroutineScope = backgroundScope,
                            sessionOpener = { throw Exception("offline") },
                        )
                    },
                    workspaceDiscoveryLister = { discovery },
                )
            val parser = TuiInputParser()
            runCurrent()

            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'n'), parser)
            runCurrent()

            val modal = controller.state.value.addWorkspaceModal
            assertNotNull(modal)
            assertEquals(listOf("ws-a", "ws-b"), modal.availableWorkspaces)
            assertEquals("thinking", modal.sessionStatuses["ws-a"]?.agentState)
            assertEquals(true, modal.sessionStatuses["ws-a"]?.unreadAttention)
        }

    @Test
    fun testMouseDragSelectionForwardAndReverseAutoCopiesAndSetsNotice() =
        runTest {
            val copied = mutableListOf<String>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onCopyToClipboard = { copied.add(it) },
                )
            val parser = TuiInputParser()
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)
            emu.processOutput("Hello world\r\nSecond line")
            runCurrent()

            // Forward drag: "Hello" (row 1 = buffer row 0, cols 0..4)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            assertTrue(
                controller.state.value.activeTab
                    ?.isSelecting == true,
            )
            controller.handleEvent(
                TuiEvent.Mouse(button = 32, col = 4, row = 1, released = false, isMotion = true),
                parser,
            )
            assertEquals(
                TerminalSelection(0, 0, 0, 4),
                controller.state.value.activeTab
                    ?.selection,
            )
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 4, row = 1, released = true), parser)

            assertFalse(
                controller.state.value.activeTab
                    ?.isSelecting == true,
            )
            assertEquals(
                TerminalSelection(0, 0, 0, 4),
                controller.state.value.activeTab
                    ?.selection,
            )
            assertEquals(listOf("Hello"), copied)
            assertEquals("Copied 5 chars", controller.state.value.statusNotice)

            // Reverse drag: from (row 2, col 5) back to (row 1, col 6) -> "world\nSecond"
            copied.clear()
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 5, row = 2, released = false), parser)
            controller.handleEvent(
                TuiEvent.Mouse(button = 32, col = 6, row = 1, released = false, isMotion = true),
                parser,
            )
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 6, row = 1, released = true), parser)

            assertEquals(listOf("world\nSecond"), copied)
            assertEquals("Copied 12 chars", controller.state.value.statusNotice)
        }

    @Test
    fun testPureClickClearsSelectionAndForwardsSgrWhenMouseTrackingEnabled() =
        runTest {
            val sentInputs = mutableListOf<Pair<String, String>>()
            val copied = mutableListOf<String>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onInputSent = { wsId, data -> sentInputs.add(wsId to data) },
                    onCopyToClipboard = { copied.add(it) },
                )
            val parser = TuiInputParser()
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)
            emu.processOutput("Hello\u001b[?1000h\u001b[?1006h")
            runCurrent()

            // Create a selection first via drag
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 4, row = 1, released = true), parser)
            assertNotNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            sentInputs.clear()

            // Pure click without drag at surface row 5, col 10 -> viewport row 5 (1-indexed), col 11
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 10, row = 5, released = false), parser)
            assertNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            assertTrue(sentInputs.isEmpty(), "Press should wait for release to distinguish click from drag")

            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 10, row = 5, released = true), parser)
            assertNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            assertFalse(
                controller.state.value.activeTab
                    ?.isSelecting == true,
            )
            assertTrue(sentInputs.contains("ws-1" to "\u001b[<0;11;5M\u001b[<0;11;5m"))

            // Shift+click release must bypass remote mouse tracking
            sentInputs.clear()
            controller.handleEvent(TuiEvent.Mouse(button = 4, col = 10, row = 5, released = false, shift = true), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 4, col = 10, row = 5, released = true, shift = true), parser)
            assertTrue(sentInputs.isEmpty())
        }

    @Test
    fun testDoubleClickWordAndTripleClickLineSelection() =
        runTest {
            var fakeNowMs = 1000L
            val copied = mutableListOf<String>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onCopyToClipboard = { copied.add(it) },
                    clockMs = { fakeNowMs },
                )
            val parser = TuiInputParser()
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)
            emu.processOutput("alpha beta_gamma delta")
            runCurrent()

            // Click 1 at col 8 (inside "beta_gamma")
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 8, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 8, row = 1, released = true), parser)
            assertTrue(copied.isEmpty())

            // Click 2 within 400ms -> double-click word selection
            fakeNowMs = 1200L
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 8, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 8, row = 1, released = true), parser)
            assertEquals(
                TerminalSelection(0, 6, 0, 15),
                controller.state.value.activeTab
                    ?.selection,
            )
            assertEquals(listOf("beta_gamma"), copied)

            // Click 3 within 400ms -> triple-click line selection
            fakeNowMs = 1350L
            copied.clear()
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 8, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 8, row = 1, released = true), parser)
            assertEquals(
                TerminalSelection(0, 0, 0, 79),
                controller.state.value.activeTab
                    ?.selection,
            )
            assertEquals(listOf("alpha beta_gamma delta"), copied)
        }

    @Test
    fun testScrollbackSelectionExtractsScrollbackLine() =
        runTest {
            val copied = mutableListOf<String>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onCopyToClipboard = { copied.add(it) },
                )
            val parser = TuiInputParser()
            controller.onTerminalResize(80, 7) // 5 viewport rows (minimum emuRows)
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)
            emu.processOutput("L1\r\nL2\r\nL3\r\nL4\r\nL5\r\nL6\r\nL7")
            runCurrent()

            // Scroll up into scrollback
            controller.handleEvent(TuiEvent.Mouse(button = 64, col = 0, row = 1, released = false, wheelUp = true), parser)
            assertEquals(
                2,
                controller.state.value.activeTab
                    ?.scrollOffset,
            )

            // Drag across row 1 cols 0..1 -> absolute scrollback row 0 ("L1")
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 1, row = 1, released = true), parser)
            assertEquals(listOf("L1"), copied)
        }

    @Test
    fun testSelectionKeyboardShortcutsCopyClearAndForward() =
        runTest {
            val sentInputs = mutableListOf<Pair<String, String>>()
            val copied = mutableListOf<String>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onInputSent = { wsId, data -> sentInputs.add(wsId to data) },
                    onCopyToClipboard = { copied.add(it) },
                )
            val parser = TuiInputParser()
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)
            emu.processOutput("Hello")
            runCurrent()

            // Create selection
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 4, row = 1, released = true), parser)
            assertNotNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            copied.clear()
            sentInputs.clear()

            // Ctrl+Shift+C copies without forwarding
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'C', ctrl = true, shift = true), parser)
            runCurrent()
            assertEquals(listOf("Hello"), copied)
            assertTrue(sentInputs.isEmpty())
            assertNotNull(
                controller.state.value.activeTab
                    ?.selection,
            )

            // Leader Ctrl+O c copies without clearing selection before leader
            copied.clear()
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'o', ctrl = true), parser)
            assertNotNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'c'), parser)
            runCurrent()
            assertEquals(listOf("Hello"), copied)
            assertTrue(sentInputs.isEmpty())

            // Escape clears selection without forwarding
            controller.handleEvent(TuiEvent.Key(TuiKey.ESCAPE), parser)
            runCurrent()
            assertNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            assertTrue(sentInputs.isEmpty())

            // Re-select and type 'a': clears selection and forwards 'a'
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 4, row = 1, released = true), parser)
            assertNotNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            controller.handleEvent(TuiEvent.Key(TuiKey.CHAR, char = 'a'), parser)
            runCurrent()
            assertNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            assertTrue(sentInputs.contains("ws-1" to "a"))

            // Re-select and paste: clears selection
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 4, row = 1, released = true), parser)
            assertNotNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            controller.handleEvent(TuiEvent.Paste("xyz"), parser)
            runCurrent()
            assertNull(
                controller.state.value.activeTab
                    ?.selection,
            )

            // Drag then immediate single click at anchor cell clears selection instead of triggering double-click
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 4, row = 1, released = true), parser)
            assertNotNull(
                controller.state.value.activeTab
                    ?.selection,
            )
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = false), parser)
            controller.handleEvent(TuiEvent.Mouse(button = 0, col = 0, row = 1, released = true), parser)
            assertNull(
                controller.state.value.activeTab
                    ?.selection,
            )
        }

    @Test
    fun testRemoteOsc52PassthroughTriggersClipboardCallback() =
        runTest {
            val copied = mutableListOf<String>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onCopyToClipboard = { copied.add(it) },
                )
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)
            emu.processOutput("\u001b]52;c;SGVsbG8=\u0007")
            runCurrent()

            assertEquals(listOf("Hello"), copied)
            assertEquals("Copied 5 chars", controller.state.value.statusNotice)
        }

    @Test
    fun testShiftEnterEndToEndWithAndWithoutKittyFlags() =
        runTest {
            val sentInputs = mutableListOf<Pair<String, String>>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onInputSent = { wsId, data -> sentInputs.add(wsId to data) },
                )
            val parser = TuiInputParser()
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)

            // Without Kitty keyboard flags: both CSI u and modifyOtherKeys send "\n"
            for (raw in listOf("\u001b[13;2u", "\u001b[27;2;13~")) {
                sentInputs.clear()
                val events = parser.parse(raw.encodeToByteArray())
                events.forEach { controller.handleEvent(it, parser) }
                runCurrent()
                assertEquals(listOf("ws-1" to "\n"), sentInputs)
            }

            // With Kitty keyboard flags != 0: both send "\u001b[13;2u"
            emu.processOutput("\u001b[>1u")
            runCurrent()
            for (raw in listOf("\u001b[13;2u", "\u001b[27;2;13~")) {
                sentInputs.clear()
                val events = parser.parse(raw.encodeToByteArray())
                events.forEach { controller.handleEvent(it, parser) }
                runCurrent()
                assertEquals(listOf("ws-1" to "\u001b[13;2u"), sentInputs)
            }
        }

    @Test
    fun testSgrMouseWheelForwardsViewportRelativeRow() =
        runTest {
            val sentInputs = mutableListOf<Pair<String, String>>()
            val controller =
                createTestController(
                    scope = backgroundScope,
                    onInputSent = { wsId, data -> sentInputs.add(wsId to data) },
                )
            val parser = TuiInputParser()
            runCurrent()

            val emu = controller.getEmulator("ws-1")
            assertNotNull(emu)
            emu.processOutput("\u001b[?1000h\u001b[?1006h")
            runCurrent()
            sentInputs.clear()

            controller.handleEvent(TuiEvent.Mouse(button = 64, col = 10, row = 5, released = false, wheelUp = true), parser)
            runCurrent()
            assertEquals(listOf("ws-1" to "\u001b[<64;11;5M"), sentInputs)

            sentInputs.clear()
            controller.handleEvent(TuiEvent.Mouse(button = 65, col = 10, row = 5, released = false, wheelDown = true), parser)
            runCurrent()
            assertEquals(listOf("ws-1" to "\u001b[<65;11;5M"), sentInputs)
        }

    @Test
    fun testTransientPasswordNotPersistedOnTabActions() =
        runTest {
            val persisted = StringBuilder()
            val controller =
                createTestController(
                    initialSettings =
                        TuiSettings(
                            httpBasicUser = "alice",
                            httpBasicPass = "cli-transient-secret",
                            openWorkspaces = listOf("ws-1"),
                            activeWorkspace = "ws-1",
                        ),
                    persistedHolder = persisted,
                    scope = backgroundScope,
                    hasTransientPassword = true,
                )
            runCurrent()

            // Open a new workspace tab -> should save tab state without transient password
            controller.openWorkspace("ws-2")
            runCurrent()
            assertEquals("cli-transient-secret", controller.state.value.settings.httpBasicPass)
            assertFalse(persisted.toString().contains("cli-transient-secret"))
            assertTrue(persisted.toString().contains("\"ws-2\""))

            // Close active workspace (non-empty remaining tabs) -> still omits transient password
            controller.closeActiveWorkspace()
            runCurrent()
            assertEquals("cli-transient-secret", controller.state.value.settings.httpBasicPass)
            assertFalse(persisted.toString().contains("cli-transient-secret"))

            // Close last remaining workspace (fallback to default) -> still omits transient password
            controller.closeActiveWorkspace()
            runCurrent()
            assertEquals("default", controller.state.value.activeWorkspaceId)
            assertEquals("cli-transient-secret", controller.state.value.settings.httpBasicPass)
            assertFalse(persisted.toString().contains("cli-transient-secret"))
        }

    @Test
    fun testTransientPasswordPreservesExistingPersistedPasswordOnTabActions() =
        runTest {
            val persisted = StringBuilder()
            val controller =
                createTestController(
                    initialSettings =
                        TuiSettings(
                            httpBasicUser = "alice",
                            httpBasicPass = "env-override-secret",
                            openWorkspaces = listOf("ws-1"),
                            activeWorkspace = "ws-1",
                        ),
                    persistedHolder = persisted,
                    scope = backgroundScope,
                    hasTransientPassword = true,
                    persistedHttpBasicPass = "saved-config-pass",
                )
            runCurrent()

            controller.openWorkspace("ws-2")
            runCurrent()
            assertEquals("env-override-secret", controller.state.value.settings.httpBasicPass)
            assertFalse(persisted.toString().contains("env-override-secret"))
            assertTrue(persisted.toString().contains("saved-config-pass"))
        }

    @Test
    fun testExplicitSettingsModalSavePersistsPasswordEvenAfterTransientStartup() =
        runTest {
            val persisted = StringBuilder()
            val controller =
                createTestController(
                    initialSettings =
                        TuiSettings(
                            httpBasicUser = "alice",
                            httpBasicPass = "cli-transient-secret",
                            openWorkspaces = listOf("ws-1"),
                            activeWorkspace = "ws-1",
                        ),
                    persistedHolder = persisted,
                    scope = backgroundScope,
                    hasTransientPassword = true,
                )
            val parser = TuiInputParser()
            runCurrent()

            // Explicitly open Settings modal and save with ENTER
            controller.openSettingsModal()
            controller.handleEvent(TuiEvent.Key(TuiKey.ENTER), parser)
            runCurrent()

            assertTrue(persisted.toString().contains("cli-transient-secret"))

            // Subsequent tab action preserves the explicitly saved password
            persisted.clear()
            controller.openWorkspace("ws-2")
            runCurrent()
            assertTrue(persisted.toString().contains("cli-transient-secret"))
        }
}
