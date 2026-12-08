package com.johnan.orbit.tui.ui

import com.johnan.orbit.tui.config.ThemeOption
import com.johnan.orbit.tui.network.RemoteSessionStatus
import com.johnan.orbit.tui.state.AddWorkspaceModalState
import com.johnan.orbit.tui.state.ConnectionStatus
import com.johnan.orbit.tui.state.OrbitTuiState
import com.johnan.orbit.tui.state.SettingsField
import com.johnan.orbit.tui.state.SettingsModalState
import com.johnan.orbit.tui.state.TabBarClickAction
import com.johnan.orbit.tui.state.WorkspaceTabState
import com.johnan.orbit.tui.state.computeAddWorkspaceVisibleRows
import com.johnan.terminal.core.CursorShape
import com.johnan.terminal.core.KITTY_PLACEHOLDER_CODEPOINT
import com.johnan.terminal.core.TerminalCell
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalSelection
import com.johnan.terminal.tui.TuiSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OrbitTuiScreenTest {
    @Test
    fun testRenderTabBar() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val state =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(id = "ws-1", name = "workspace-1", status = ConnectionStatus.CONNECTED),
                        WorkspaceTabState(id = "ws-2", name = "workspace-2", status = ConnectionStatus.CONNECTING),
                    ),
                activeWorkspaceId = "ws-1",
            )

        OrbitTuiScreen.render(state, surface)
        val row0 = surface.extractRowText(0)

        assertTrue(row0.contains("ORBIT"))
        assertTrue(row0.contains("workspace-1"))
        assertTrue(row0.contains("workspace-2"))
        assertTrue(row0.contains("[+]"))
        assertTrue(row0.contains("[⚙]"))
    }

    @Test
    fun testRenderAttentionIndicator() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val state =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(id = "ws-1", name = "alpha", status = ConnectionStatus.CONNECTED, hasAttention = false),
                        WorkspaceTabState(id = "ws-2", name = "beta", status = ConnectionStatus.CONNECTED, hasAttention = true),
                    ),
                activeWorkspaceId = "ws-1",
            )

        OrbitTuiScreen.render(state, surface)
        val row0 = surface.extractRowText(0)

        assertTrue(row0.contains("! beta"))
    }

    @Test
    fun testRenderStatusBarNormalAndLeaderArmed() {
        val surface = TuiSurface(rows = 24, cols = 80)

        // Normal mode
        val normalState = OrbitTuiState(isLeaderArmed = false)
        OrbitTuiScreen.render(normalState, surface)
        val normalStatus = surface.extractRowText(23)
        assertTrue(normalStatus.contains("Ctrl+O: Menu"))

        // Leader armed mode
        val leaderState = OrbitTuiState(isLeaderArmed = true)
        OrbitTuiScreen.render(leaderState, surface)
        val leaderStatus = surface.extractRowText(23)
        assertTrue(leaderStatus.contains("LEADER (Ctrl+O)"))
    }

    @Test
    fun testRenderConnectingAndFailedStatusBox() {
        val surface = TuiSurface(rows = 24, cols = 80)

        // Connecting status
        val connectingState =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(id = "def", name = "def", status = ConnectionStatus.CONNECTING),
                    ),
                activeWorkspaceId = "def",
            )
        OrbitTuiScreen.render(connectingState, surface)
        val row2 = surface.extractRowText(2)
        val row3 = surface.extractRowText(3)
        assertTrue(row2.contains("Status") || row3.contains("Connecting"))

        // Failed status
        val failedState =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(id = "def", name = "def", status = ConnectionStatus.FAILED),
                    ),
                activeWorkspaceId = "def",
            )
        OrbitTuiScreen.render(failedState, surface)
        val row3Failed = surface.extractRowText(3)
        assertTrue(row3Failed.contains("Connection Failed"))
    }

    @Test
    fun testRenderAddWorkspaceModal() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val state =
            OrbitTuiState(
                addWorkspaceModal =
                    AddWorkspaceModalState(
                        customName = "project-x",
                        availableWorkspaces = listOf("repo1", "repo2"),
                    ),
            )

        OrbitTuiScreen.render(state, surface)

        var foundTitle = false
        var foundCustom = false
        var foundRepo1 = false
        for (r in 0 until 24) {
            val text = surface.extractRowText(r)
            if (text.contains("Add Workspace")) foundTitle = true
            if (text.contains("project-x")) foundCustom = true
            if (text.contains("repo1")) foundRepo1 = true
        }

        assertTrue(foundTitle)
        assertTrue(foundCustom)
        assertTrue(foundRepo1)
    }

    @Test
    fun testRenderSettingsModal() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val state =
            OrbitTuiState(
                settingsModal =
                    SettingsModalState(
                        serverUrl = "ws://test-server:9000",
                        basicUser = "alice",
                        basicPass = "secret123",
                        theme = ThemeOption.NORD,
                        focusedField = SettingsField.SERVER_URL,
                    ),
            )

        OrbitTuiScreen.render(state, surface)

        var foundTitle = false
        var foundUrl = false
        var foundUser = false
        var foundMaskedPass = false
        var foundTheme = false

        for (r in 0 until 24) {
            val text = surface.extractRowText(r)
            if (text.contains("Settings")) foundTitle = true
            if (text.contains("ws://test-server:9000")) foundUrl = true
            if (text.contains("alice")) foundUser = true
            if (text.contains("*********")) foundMaskedPass = true // 9 asterisks for secret123
            if (text.contains("Nord")) foundTheme = true
        }

        assertTrue(foundTitle)
        assertTrue(foundUrl)
        assertTrue(foundUser)
        assertTrue(foundMaskedPass)
        assertTrue(foundTheme)
    }

    @Test
    fun testResolveTabBarClick() {
        val state =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(id = "ws-first", name = "ws-first"),
                    ),
                activeWorkspaceId = "ws-first",
            )

        val items = computeTabBarItems(state)
        assertTrue(items.isNotEmpty())

        val firstTabItem = items.find { it.action is TabBarClickAction.SelectTab }
        assertNotNull(firstTabItem)
        val action = resolveTabBarClick(state, firstTabItem.startCol + 1, 80)
        assertIs<TabBarClickAction.SelectTab>(action)
        assertEquals("ws-first", action.workspaceId)

        val addItem = items.find { it.action is TabBarClickAction.OpenAddModal }
        assertNotNull(addItem)
        val addAction = resolveTabBarClick(state, addItem.startCol + 1, 80)
        assertEquals(TabBarClickAction.OpenAddModal, addAction)

        val settingsItem = items.find { it.action is TabBarClickAction.OpenSettingsModal }
        assertNotNull(settingsItem)
        val settingsAction = resolveTabBarClick(state, settingsItem.startCol + 1, 80)
        assertEquals(TabBarClickAction.OpenSettingsModal, settingsAction)
    }

    @Test
    fun testRenderAddWorkspaceModalScrollsToSelectedWorkspaceBeneathFold() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val workspaces = (1..16).map { "workspace-$it" } + listOf("water-valve-which-has-a-really-extremely-long-name-that-would-overflow")
        val state =
            OrbitTuiState(
                addWorkspaceModal =
                    AddWorkspaceModalState(
                        selectedIndex = 17,
                        availableWorkspaces = workspaces,
                    ),
            )

        OrbitTuiScreen.render(state, surface)

        var found17thWorkspace = false
        var foundPositionIndicator = false
        var rightBorderIntact = true

        val modalWidth = 56.coerceAtMost(surface.cols - 4).coerceAtLeast(20)
        val visibleRows = computeAddWorkspaceVisibleRows(surface.rows, workspaces.size)
        val modalHeight = (8 + visibleRows).coerceAtMost(surface.rows - 4)
        val modalRow = ((surface.rows - modalHeight) / 2).coerceAtLeast(1)
        val modalCol = ((surface.cols - modalWidth) / 2).coerceAtLeast(1)
        val rightBorderCol = modalCol + modalWidth - 1

        for (r in 0 until surface.rows) {
            val text = surface.extractRowText(r)
            if (text.contains("→ water-valve")) found17thWorkspace = true
            if (text.contains("17/17")) foundPositionIndicator = true
            if (r in (modalRow + 1) until (modalRow + modalHeight - 1)) {
                if (surface.getChar(r, rightBorderCol) != '│') {
                    rightBorderIntact = false
                }
            }
        }

        assertTrue(found17thWorkspace, "Selected 17th workspace should be rendered")
        assertTrue(foundPositionIndicator, "Position indicator 17/17 should be rendered")
        assertTrue(rightBorderIntact, "Right border │ should remain intact")
    }

    @Test
    fun testRenderTabBarHorizontalOverflowKeepsActiveTabAndButtonsVisible() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val tabs =
            (0..9).map { idx ->
                WorkspaceTabState(
                    id = "ws-$idx",
                    name = "ws-$idx",
                    status = ConnectionStatus.CONNECTED,
                )
            }
        val state =
            OrbitTuiState(
                tabs = tabs,
                activeWorkspaceId = "ws-9",
                terminalCols = 80,
            )

        OrbitTuiScreen.render(state, surface)
        val row0 = surface.extractRowText(0)

        assertTrue(row0.contains("ws-9"), "Active tab ws-9 should be rendered on Row 0")
        assertTrue(row0.contains("[+]"), "[+] button should be rendered on Row 0")
        assertTrue(row0.contains("[⚙]"), "[⚙] button should be rendered on Row 0")

        val items = computeTabBarItems(state, 80)
        val activeItem = items.find { it.action == TabBarClickAction.SelectTab("ws-9") }
        assertNotNull(activeItem, "Active tab ws-9 must have a clickable TabBarItem")
        assertEquals(TabBarClickAction.SelectTab("ws-9"), resolveTabBarClick(state, activeItem.startCol + 1, 80))

        val addItem = items.find { it.action is TabBarClickAction.OpenAddModal }
        assertNotNull(addItem, "[+] button must have a clickable TabBarItem")
        assertEquals(TabBarClickAction.OpenAddModal, resolveTabBarClick(state, addItem.startCol + 1, 80))

        val setItem = items.find { it.action is TabBarClickAction.OpenSettingsModal }
        assertNotNull(setItem, "[⚙] button must have a clickable TabBarItem")
        assertEquals(TabBarClickAction.OpenSettingsModal, resolveTabBarClick(state, setItem.startCol + 1, 80))
    }

    @Test
    fun testRenderSettingsModalLongUrlTailScrollsWithinBorder() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val longUrl = "wss://proxy-gateway-central-internal-cluster.staging.orbit.example.com/long/nested/path/to/ws"
        assertTrue(longUrl.length >= 90, "URL length should be >= 90 for this test")
        val state =
            OrbitTuiState(
                settingsModal =
                    SettingsModalState(
                        serverUrl = longUrl,
                        focusedField = SettingsField.SERVER_URL,
                    ),
            )

        OrbitTuiScreen.render(state, surface)

        val modalWidth = 62.coerceAtMost(surface.cols - 4).coerceAtLeast(24)
        val modalHeight = 15.coerceAtMost(surface.rows - 4).coerceAtLeast(8)
        val modalRow = ((surface.rows - modalHeight) / 2).coerceAtLeast(1)
        val modalCol = ((surface.cols - modalWidth) / 2).coerceAtLeast(1)
        val rightBorderCol = modalCol + modalWidth - 1

        val fieldRow = modalRow + 2
        val rowText = surface.extractRowText(fieldRow)

        assertTrue(rowText.contains("to/ws_"), "Trailing characters + cursor should be rendered in focused URL row: $rowText")
        assertEquals('│', surface.getChar(fieldRow, rightBorderCol), "Right border │ should remain intact")
    }

    @Test
    fun testRenderViewportSanitizesKittyPlaceholderCells() {
        val surface = TuiSurface(rows = 6, cols = 10)
        val placeholderCell = TerminalCell.createCodepoint(codepoint = KITTY_PLACEHOLDER_CODEPOINT, width = 1)
        val row0 =
            arrayOf(
                TerminalCell(char = '<'),
                placeholderCell,
                placeholderCell,
                TerminalCell(char = '>'),
            )
        val screenState =
            TerminalScreenState(
                rows = listOf(row0),
                cols = 10,
                terminalRows = 4,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = false,
                scrollback = emptyList(),
            )
        val state =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(
                            id = "ws-1",
                            name = "ws-1",
                            status = ConnectionStatus.CONNECTED,
                            terminalState = screenState,
                        ),
                    ),
                activeWorkspaceId = "ws-1",
            )

        OrbitTuiScreen.render(state, surface)

        // Viewport starts at surface row 1
        assertEquals('<', surface.getChar(1, 0))
        assertEquals(' ', surface.getChar(1, 1))
        assertEquals(' ', surface.getChar(1, 2))
        assertEquals('>', surface.getChar(1, 3))
        assertEquals(' '.code, surface.getCodepoint(1, 1))
        assertEquals(' '.code, surface.getCodepoint(1, 2))
    }

    @Test
    fun testCurrentWorkingDirectoryRenderedInStatusBar() {
        val surface = TuiSurface(rows = 24, cols = 120)
        val screenState =
            TerminalScreenState(
                rows = emptyList(),
                cols = 120,
                terminalRows = 22,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
                currentWorkingDirectory = "/home/user/project",
            )
        val state =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(
                            id = "ws-1",
                            name = "ws-1",
                            status = ConnectionStatus.CONNECTED,
                            terminalState = screenState,
                        ),
                    ),
                activeWorkspaceId = "ws-1",
                terminalCols = 120,
            )

        OrbitTuiScreen.render(state, surface)
        val statusText = surface.extractRowText(23)
        assertTrue(statusText.contains("/home/user/project"), "Status bar should contain currentWorkingDirectory")
    }

    @Test
    fun testDynamicPaletteOverridesAppliedWhenBlittingViewport() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val cell = TerminalCell(char = 'X')
        val row0 = arrayOf(cell)
        val screenState =
            TerminalScreenState(
                rows = listOf(row0),
                cols = 80,
                terminalRows = 22,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
                dynamicForegroundRgb = 0x112233,
                dynamicBackgroundRgb = 0x445566,
            )
        val state =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(
                            id = "ws-1",
                            name = "ws-1",
                            status = ConnectionStatus.CONNECTED,
                            terminalState = screenState,
                        ),
                    ),
                activeWorkspaceId = "ws-1",
            )

        OrbitTuiScreen.render(state, surface)
        assertEquals(0x112233, surface.getFgRgb(1, 0), "Dynamic foreground override should be applied to cell (1, 0)")
        assertEquals(0x445566, surface.getBgRgb(1, 0), "Dynamic background override should be applied to cell (1, 0)")
    }

    @Test
    fun testCursorShapeAnsiSequences() {
        assertEquals("\u001b[2 q", OrbitTuiScreen.cursorShapeAnsi(CursorShape.BLOCK))
        assertEquals("\u001b[4 q", OrbitTuiScreen.cursorShapeAnsi(CursorShape.UNDERLINE))
        assertEquals("\u001b[6 q", OrbitTuiScreen.cursorShapeAnsi(CursorShape.BEAM))
    }

    @Test
    fun testRenderAddWorkspaceModalWithDetachedSessionStatuses() {
        val surface = TuiSurface(rows = 24, cols = 80)
        val state =
            OrbitTuiState(
                addWorkspaceModal =
                    AddWorkspaceModalState(
                        availableWorkspaces = listOf("alpha", "beta", "gamma"),
                        sessionStatuses =
                            mapOf(
                                "alpha" to
                                    RemoteSessionStatus(
                                        id = "alpha",
                                        running = true,
                                        agentState = "waiting",
                                        waitingConfirmation = true,
                                        unreadAttention = true,
                                    ),
                                "beta" to
                                    RemoteSessionStatus(
                                        id = "beta",
                                        running = true,
                                        agentState = "thinking",
                                    ),
                                "gamma" to
                                    RemoteSessionStatus(
                                        id = "gamma",
                                        running = false,
                                        agentState = "error",
                                    ),
                            ),
                    ),
            )

        OrbitTuiScreen.render(state, surface)

        var foundAlphaWaiting = false
        var foundBetaThinking = false
        var foundGammaNoRunningBadge = false
        for (r in 0 until 24) {
            val text = surface.extractRowText(r)
            if (text.contains("alpha [waiting!]")) foundAlphaWaiting = true
            if (text.contains("beta [thinking]")) foundBetaThinking = true
            if (text.contains("gamma") && !text.contains("[error]")) foundGammaNoRunningBadge = true
        }

        assertTrue(foundAlphaWaiting, "Detached running waiting session should render [waiting!] badge")
        assertTrue(foundBetaThinking, "Detached running thinking session should render [thinking] badge")
        assertTrue(foundGammaNoRunningBadge, "Stopped session should not render detached running badge")
    }

    @Test
    fun testRenderStatusBarLeaderShowsRestartAndReconnect() {
        val wideSurface = TuiSurface(rows = 24, cols = 120)
        val compactSurface = TuiSurface(rows = 24, cols = 80)
        val leaderState = OrbitTuiState(isLeaderArmed = true)

        OrbitTuiScreen.render(leaderState, wideSurface)
        val wideRow = wideSurface.extractRowText(23)
        assertTrue(wideRow.contains("[r] Reconnect"))
        assertTrue(wideRow.contains("[R] Restart"))

        OrbitTuiScreen.render(leaderState, compactSurface)
        val compactRow = compactSurface.extractRowText(23)
        assertTrue(compactRow.contains("[r] Reconnect"))
        assertTrue(compactRow.contains("[R] Restart"))
    }

    @Test
    fun testRenderViewportOverlaysSelectionHighlight() {
        val surface = TuiSurface(rows = 6, cols = 20)
        val row0 = "Hello World".map { TerminalCell(char = it) }.toTypedArray()
        val screenState =
            TerminalScreenState(
                rows = listOf(row0),
                cols = 20,
                terminalRows = 4,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = false,
                scrollback = emptyList(),
            )
        val state =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(
                            id = "ws-1",
                            name = "ws-1",
                            status = ConnectionStatus.CONNECTED,
                            terminalState = screenState,
                            selection = TerminalSelection(0, 0, 0, 4),
                        ),
                    ),
                activeWorkspaceId = "ws-1",
                terminalCols = 20,
                terminalRows = 6,
            )

        OrbitTuiScreen.render(state, surface)

        for (c in 0..4) {
            assertEquals(0xFFFFFF, surface.getFgRgb(1, c))
            assertEquals(0x3730A3, surface.getBgRgb(1, c))
        }
        assertTrue(surface.getBgRgb(1, 6) != 0x3730A3)
    }

    @Test
    fun testRenderStatusBarShowsStatusNoticeAndSelectionHint() {
        val surface = TuiSurface(rows = 24, cols = 120)
        val noticeState =
            OrbitTuiState(
                statusNotice = "Copied 5 chars",
                terminalCols = 120,
                terminalRows = 24,
            )

        OrbitTuiScreen.render(noticeState, surface)
        val noticeRow = surface.extractRowText(23)
        val expectedNotice = " ✓ Copied 5 chars "
        assertTrue(noticeRow.contains(expectedNotice))
        val noticeStart = noticeRow.indexOf(expectedNotice)
        assertEquals(0xFFFFFF, surface.getFgRgb(23, noticeStart + 1))
        assertEquals(0x059669, surface.getBgRgb(23, noticeStart + 1))

        val selectionState =
            OrbitTuiState(
                tabs =
                    listOf(
                        WorkspaceTabState(
                            id = "ws-1",
                            name = "ws-1",
                            status = ConnectionStatus.CONNECTED,
                            selection = TerminalSelection(0, 0, 0, 4),
                        ),
                    ),
                activeWorkspaceId = "ws-1",
                terminalCols = 120,
                terminalRows = 24,
            )

        OrbitTuiScreen.render(selectionState, surface)
        val selRow = surface.extractRowText(23)
        val expectedHint = " Selection: Ctrl+Shift+C copy | Esc clear "
        assertTrue(selRow.contains(expectedHint))
        val hintStart = selRow.indexOf(expectedHint)
        assertEquals(0xE0E7FF, surface.getFgRgb(23, hintStart + 1))
        assertEquals(0x3730A3, surface.getBgRgb(23, hintStart + 1))

        // Standard 80-column terminal must still render transient copy notice
        val narrowSurface = TuiSurface(rows = 24, cols = 80)
        val narrowNoticeState =
            OrbitTuiState(
                statusNotice = "Copied 5 chars",
                terminalCols = 80,
                terminalRows = 24,
            )
        OrbitTuiScreen.render(narrowNoticeState, narrowSurface)
        assertTrue(narrowSurface.extractRowText(23).contains(expectedNotice))
    }
}
