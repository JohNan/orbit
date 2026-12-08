package com.johnan.orbit.tui.ui

import com.johnan.orbit.tui.config.ThemeOption
import com.johnan.orbit.tui.network.RemoteSessionStatus
import com.johnan.orbit.tui.state.AddWorkspaceModalState
import com.johnan.orbit.tui.state.ConnectionStatus
import com.johnan.orbit.tui.state.OrbitTuiState
import com.johnan.orbit.tui.state.SettingsField
import com.johnan.orbit.tui.state.SettingsModalState
import com.johnan.orbit.tui.state.TabBarClickAction
import com.johnan.orbit.tui.state.computeAddWorkspaceVisibleRows
import com.johnan.terminal.core.CursorShape
import com.johnan.terminal.core.KITTY_PLACEHOLDER_CODEPOINT
import com.johnan.terminal.core.TerminalPalette
import com.johnan.terminal.tui.TuiCellStyle
import com.johnan.terminal.tui.TuiSurface

/**
 * Layout item on Row 0 for hit-testing mouse clicks.
 */
internal data class TabBarItem(
    val action: TabBarClickAction,
    val startCol: Int,
    val endCol: Int,
)

/**
 * Computed window of visible tabs for horizontal scrolling on Row 0.
 */
internal data class TabWindow(
    val firstIdx: Int,
    val lastIdx: Int,
    val hasLeftOverflow: Boolean,
    val hasRightOverflow: Boolean,
    val activeTabTruncatedName: String? = null,
)

/**
 * Calculates the width in columns of a tab item on the tab bar.
 */
internal fun tabLabelWidth(
    tab: com.johnan.orbit.tui.state.WorkspaceTabState,
    customName: String? = null,
): Int {
    val name = customName ?: tab.name
    val attentionLen = if (tab.hasAttention) 2 else 0
    return 4 + attentionLen + name.length
}

/**
 * Formats an input field value with tail-scrolling when focused and truncation with ellipsis when unfocused.
 */
internal fun formatInputField(
    prefix: String,
    value: String,
    isFocused: Boolean,
    maxWidth: Int,
): String {
    val safeMax = maxWidth.coerceAtLeast(1)
    val cursor = if (isFocused) "_" else ""
    val full = "$prefix$value$cursor"
    if (full.length <= safeMax) return full
    if (isFocused) {
        val availableForTail = (safeMax - prefix.length - cursor.length - 1).coerceAtLeast(0)
        return if (availableForTail > 0 && prefix.length + 1 + cursor.length <= safeMax) {
            prefix + "…" + value.takeLast(availableForTail) + cursor
        } else {
            full.takeLast(safeMax)
        }
    } else {
        return if (safeMax > 1) full.take(safeMax - 1) + "…" else full.take(safeMax)
    }
}

/**
 * Computes the contiguous visible slice of tabs around the active tab that fits on Row 0.
 */
internal fun computeVisibleTabWindow(
    state: OrbitTuiState,
    totalCols: Int,
): TabWindow {
    if (state.tabs.isEmpty()) {
        return TabWindow(
            firstIdx = 0,
            lastIdx = -1,
            hasLeftOverflow = false,
            hasRightOverflow = false,
        )
    }

    val allTabsWidth = state.tabs.sumOf { tabLabelWidth(it) }
    val fixedWidth = 7 + 10 // Logo " ORBIT " (7) + Buttons " [+]  [⚙] " (10)
    if (fixedWidth + allTabsWidth <= totalCols) {
        return TabWindow(
            firstIdx = 0,
            lastIdx = state.tabs.lastIndex,
            hasLeftOverflow = false,
            hasRightOverflow = false,
        )
    }

    val activeIdx = state.tabs.indexOfFirst { it.id == state.activeWorkspaceId }.coerceIn(0, state.tabs.lastIndex)
    var firstIdx = activeIdx
    var lastIdx = activeIdx

    fun overhead(
        f: Int,
        l: Int,
    ): Int = 7 + (if (f > 0) 2 else 0) + (if (l < state.tabs.lastIndex) 2 else 0) + 10

    fun fits(
        f: Int,
        l: Int,
    ): Boolean {
        val tabsWidth = (f..l).sumOf { tabLabelWidth(state.tabs[it]) }
        return tabsWidth + overhead(f, l) <= totalCols
    }

    // Expand outward alternating left and right
    var tryLeft = true
    while (firstIdx > 0 || lastIdx < state.tabs.lastIndex) {
        var expanded = false
        val canLeft = firstIdx > 0
        val canRight = lastIdx < state.tabs.lastIndex

        val attempts = if (tryLeft) listOf(true, false) else listOf(false, true)
        for (goLeft in attempts) {
            if (goLeft && canLeft && fits(firstIdx - 1, lastIdx)) {
                firstIdx--
                expanded = true
                tryLeft = false
                break
            } else if (!goLeft && canRight && fits(firstIdx, lastIdx + 1)) {
                lastIdx++
                expanded = true
                tryLeft = true
                break
            }
        }
        if (!expanded) break
    }

    // Check if even the active tab alone doesn't fit
    var truncatedName: String? = null
    val currentOverhead = overhead(firstIdx, lastIdx)
    val availableForActive = totalCols - currentOverhead
    val activeTab = state.tabs[activeIdx]
    val activeFullWidth = tabLabelWidth(activeTab)

    if (firstIdx == lastIdx && activeFullWidth > availableForActive) {
        val fixedNonName = 4 + (if (activeTab.hasAttention) 2 else 0)
        val maxNameLen = (availableForActive - fixedNonName).coerceAtLeast(1)
        truncatedName =
            if (activeTab.name.length > maxNameLen) {
                if (maxNameLen > 1) activeTab.name.take(maxNameLen - 1) + "…" else activeTab.name.take(maxNameLen)
            } else {
                activeTab.name
            }
    }

    return TabWindow(
        firstIdx = firstIdx,
        lastIdx = lastIdx,
        hasLeftOverflow = firstIdx > 0,
        hasRightOverflow = lastIdx < state.tabs.lastIndex,
        activeTabTruncatedName = truncatedName,
    )
}

/**
 * Computes bounding columns for all clickable items on Row 0.
 */
internal fun computeTabBarItems(
    state: OrbitTuiState,
    totalCols: Int = state.terminalCols,
): List<TabBarItem> {
    val items = mutableListOf<TabBarItem>()
    // " ORBIT " logo takes 7 columns: 0..6
    var col = 7

    if (state.tabs.isEmpty()) {
        val addStart = col
        items.add(TabBarItem(TabBarClickAction.OpenAddModal, addStart, addStart + 4))
        col += 5
        val setStart = col
        items.add(TabBarItem(TabBarClickAction.OpenSettingsModal, setStart, setStart + 4))
        return items
    }

    val window = computeVisibleTabWindow(state, totalCols)

    if (window.hasLeftOverflow) {
        items.add(
            TabBarItem(
                TabBarClickAction.SelectTab(state.tabs[window.firstIdx - 1].id),
                col,
                col + 1,
            ),
        )
        col += 2
    }

    val activeIdx = state.tabs.indexOfFirst { it.id == state.activeWorkspaceId }
    for (idx in window.firstIdx..window.lastIdx) {
        val tab = state.tabs[idx]
        val start = col
        val tabName =
            if (idx == activeIdx && window.activeTabTruncatedName != null) {
                window.activeTabTruncatedName
            } else {
                tab.name
            }
        val width = tabLabelWidth(tab, tabName)
        val end = start + width - 1
        items.add(TabBarItem(TabBarClickAction.SelectTab(tab.id), start, end))
        col = end + 1
    }

    if (window.hasRightOverflow) {
        items.add(
            TabBarItem(
                TabBarClickAction.SelectTab(state.tabs[window.lastIdx + 1].id),
                col,
                col + 1,
            ),
        )
        col += 2
    }

    // " [+] " takes 5 columns
    val addStart = col
    val addEnd = addStart + 4
    items.add(TabBarItem(TabBarClickAction.OpenAddModal, addStart, addEnd))
    col = addEnd + 1

    // " [⚙] " takes 5 columns
    val setStart = col
    val setEnd = setStart + 4
    items.add(TabBarItem(TabBarClickAction.OpenSettingsModal, setStart, setEnd))

    return items
}

/**
 * Resolves a Row 0 mouse click column to a [TabBarClickAction], or null if unhandled.
 */
fun resolveTabBarClick(
    state: OrbitTuiState,
    col: Int,
    totalCols: Int = state.terminalCols,
): TabBarClickAction? {
    val items = computeTabBarItems(state, totalCols)
    return items.firstOrNull { col in it.startCol..it.endCol }?.action
}

/**
 * Compositor object rendering [OrbitTuiState] onto a [TuiSurface].
 */
object OrbitTuiScreen {
    fun cursorShapeAnsi(shape: CursorShape): String =
        when (shape) {
            CursorShape.BLOCK -> "\u001b[2 q"
            CursorShape.UNDERLINE -> "\u001b[4 q"
            CursorShape.BEAM -> "\u001b[6 q"
        }

    fun render(
        state: OrbitTuiState,
        surface: TuiSurface,
    ) {
        val basePalette = ThemeOption.fromId(state.settings.theme).toTerminalPalette()
        val activeTermState = state.activeTab?.terminalState
        val effectivePalette =
            if (activeTermState?.dynamicForegroundRgb != null || activeTermState?.dynamicBackgroundRgb != null) {
                basePalette.copy(
                    foreground = activeTermState.dynamicForegroundRgb ?: basePalette.foreground,
                    background = activeTermState.dynamicBackgroundRgb ?: basePalette.background,
                )
            } else {
                basePalette
            }

        // 0. Clear entire surface to theme background
        surface.clear(fgRgb = effectivePalette.foreground, bgRgb = effectivePalette.background)

        // 1. Render Row 0: Top Tab Bar
        renderTabBar(state, surface, effectivePalette.background)

        // 2. Render Rows 1 .. surface.rows - 2: Terminal Viewport
        renderViewport(state, surface, effectivePalette)

        // 3. Render Row surface.rows - 1: Bottom Status & Shortcut Bar
        renderStatusBar(state, surface)

        // 4. Modal Overlays
        state.addWorkspaceModal?.let { renderAddWorkspaceModal(it, surface) }
        state.settingsModal?.let { renderSettingsModal(it, surface) }
    }

    private fun renderTabBar(
        state: OrbitTuiState,
        surface: TuiSurface,
        defaultBg: Int,
    ) {
        val barBg = 0x0F172A
        surface.fillRect(0, 0, 1, surface.cols, ' ', 0x94A3B8, barBg)

        // Draw " ORBIT " logo badge
        surface.drawText(0, 0, " ORBIT ", fgRgb = 0xFFFFFF, bgRgb = 0x6366F1, style = TuiCellStyle.BOLD)

        var col = 7
        if (state.tabs.isNotEmpty()) {
            val window = computeVisibleTabWindow(state, surface.cols)

            if (window.hasLeftOverflow) {
                surface.drawText(0, col, "‹ ", fgRgb = 0x94A3B8, bgRgb = barBg, style = TuiCellStyle.BOLD)
                col += 2
            }

            val activeIdx = state.tabs.indexOfFirst { it.id == state.activeWorkspaceId }
            for (idx in window.firstIdx..window.lastIdx) {
                val tab = state.tabs[idx]
                val isActive = tab.id == state.activeWorkspaceId
                val tabBg = if (isActive) defaultBg else barBg
                val tabFg = if (isActive) 0xFFFFFF else 0x94A3B8
                val tabStyle = if (isActive) TuiCellStyle.BOLD else TuiCellStyle.NONE

                val statusDot =
                    when (tab.status) {
                        ConnectionStatus.CONNECTED -> "●"
                        ConnectionStatus.CONNECTING -> "◌"
                        ConnectionStatus.DISCONNECTED, ConnectionStatus.FAILED -> "✖"
                    }
                val statusColor =
                    when (tab.status) {
                        ConnectionStatus.CONNECTED -> 0x10B981
                        ConnectionStatus.CONNECTING -> 0xF59E0B
                        ConnectionStatus.DISCONNECTED, ConnectionStatus.FAILED -> 0xEF4444
                    }

                val tabName =
                    if (idx == activeIdx && window.activeTabTruncatedName != null) {
                        window.activeTabTruncatedName
                    } else {
                        tab.name
                    }

                // Space
                surface.setCell(0, col++, ' ', tabFg, tabBg, tabStyle)

                // Status dot
                surface.setCell(0, col++, statusDot[0], statusColor, tabBg, TuiCellStyle.BOLD)
                surface.setCell(0, col++, ' ', tabFg, tabBg, tabStyle)

                // Attention badge
                if (tab.hasAttention) {
                    surface.drawText(0, col, "! ", fgRgb = 0xF59E0B, bgRgb = tabBg, style = TuiCellStyle.BOLD or TuiCellStyle.BLINK)
                    col += 2
                }

                // Tab Name
                surface.drawText(0, col, tabName, fgRgb = tabFg, bgRgb = tabBg, style = tabStyle)
                col += tabName.length

                // Trailing space
                surface.setCell(0, col++, ' ', tabFg, tabBg, tabStyle)
            }

            if (window.hasRightOverflow) {
                surface.drawText(0, col, " ›", fgRgb = 0x94A3B8, bgRgb = barBg, style = TuiCellStyle.BOLD)
                col += 2
            }
        }

        // Draw Add button " [+] "
        surface.drawText(0, col, " [+] ", fgRgb = 0x38BDF8, bgRgb = barBg, style = TuiCellStyle.BOLD)
        col += 5

        // Draw Settings button " [⚙] "
        surface.drawText(0, col, " [⚙] ", fgRgb = 0x94A3B8, bgRgb = barBg, style = TuiCellStyle.BOLD)
    }

    private fun renderViewport(
        state: OrbitTuiState,
        surface: TuiSurface,
        palette: TerminalPalette,
    ) {
        val activeTab = state.activeTab ?: return
        val viewportHeight = (surface.rows - 2).coerceAtLeast(1)

        surface.blitScreenState(
            state = activeTab.terminalState,
            destRow = 1,
            destCol = 0,
            height = viewportHeight,
            width = surface.cols,
            palette = palette,
            scrollOffset = activeTab.scrollOffset,
        )

        // Sanitize Kitty Unicode placeholder codepoints (U+10EEEE) to spaces on the text grid
        val endViewportRow = minOf(surface.rows - 1, 1 + viewportHeight)
        for (r in 1 until endViewportRow) {
            for (c in 0 until surface.cols) {
                if (surface.getCodepoint(r, c) == KITTY_PLACEHOLDER_CODEPOINT) {
                    surface.setCell(
                        row = r,
                        col = c,
                        char = ' ',
                        fgRgb = surface.getFgRgb(r, c),
                        bgRgb = surface.getBgRgb(r, c),
                        style = surface.getStyle(r, c),
                    )
                }
            }
        }

        // Overlay active text selection highlight
        val selection = activeTab.selection
        if (selection != null) {
            val startLine = maxOf(0, activeTab.terminalState.scrollback.size - activeTab.scrollOffset)
            for (r in 1 until endViewportRow) {
                val absRow = startLine + (r - 1)
                for (c in 0 until surface.cols) {
                    if (selection.contains(absRow, c)) {
                        val cp = surface.getCodepoint(r, c)
                        surface.setCell(
                            row = r,
                            col = c,
                            char = if (cp == 0) ' ' else surface.getChar(r, c),
                            fgRgb = 0xFFFFFF,
                            bgRgb = 0x3730A3,
                            style = surface.getStyle(r, c),
                            codepoint = cp,
                            underlineRgb = surface.getUnderlineRgb(r, c),
                            hyperlinkUrl = surface.getHyperlink(r, c),
                            extraCluster = if (cp == 0) null else surface.getExtraCluster(r, c),
                            kittyPlaceholderInfo = surface.getKittyPlaceholderInfo(r, c),
                        )
                    }
                }
            }
        }

        // Show compact connection status overlay when not connected
        if (activeTab.status != ConnectionStatus.CONNECTED) {
            val statusText =
                when (activeTab.status) {
                    ConnectionStatus.CONNECTING -> " Connecting... "
                    ConnectionStatus.DISCONNECTED -> " Disconnected - Ctrl+O r to retry "
                    ConnectionStatus.FAILED -> " Connection Failed - Ctrl+O r to retry "
                    ConnectionStatus.CONNECTED -> ""
                }

            val errText = activeTab.connectionError?.takeIf { it.isNotBlank() }?.let { " $it " }
            val contentWidth = maxOf(statusText.length, errText?.length ?: 0)
            val boxWidth = (contentWidth + 4).coerceAtMost(surface.cols - 2)
            val boxHeight = if (errText != null) 4 else 3
            val boxCol = (surface.cols - boxWidth - 2).coerceAtLeast(1)
            val boxRow = 2
            val borderFg = if (activeTab.status == ConnectionStatus.CONNECTING && errText == null) 0xF59E0B else 0xEF4444

            surface.drawBox(
                row = boxRow,
                col = boxCol,
                height = boxHeight,
                width = boxWidth,
                title = "Status",
                borderFgRgb = borderFg,
                bgRgb = palette.background,
                titleFgRgb = borderFg,
            )
            surface.drawText(
                row = boxRow + 1,
                col = boxCol + 2,
                text = statusText,
                fgRgb = borderFg,
                bgRgb = palette.background,
                style = TuiCellStyle.BOLD,
                maxWidth = boxWidth - 4,
            )
            if (errText != null) {
                surface.drawText(
                    row = boxRow + 2,
                    col = boxCol + 2,
                    text = errText,
                    fgRgb = 0xF87171,
                    bgRgb = palette.background,
                    style = TuiCellStyle.NONE,
                    maxWidth = boxWidth - 4,
                )
            }
        }
    }

    private fun renderStatusBar(
        state: OrbitTuiState,
        surface: TuiSurface,
    ) {
        val statusRow = surface.rows - 1

        if (state.isLeaderArmed) {
            val fullLeaderText =
                " LEADER (Ctrl+O): [n] New Tab  [t/p/1-9] Switch  [x] Close  " +
                    "[s] Settings  [r] Reconnect  [R] Restart  [q] Quit "
            val compactLeaderText =
                " LEADER (Ctrl+O): [n]New [t/p]Tab [x]Del [r] Reconnect [R] Restart [q]Quit"
            val leaderText = if (surface.cols >= fullLeaderText.length) fullLeaderText else compactLeaderText
            surface.fillRect(statusRow, 0, 1, surface.cols, ' ', 0x000000, 0xF59E0B)
            surface.drawText(statusRow, 0, leaderText, fgRgb = 0x000000, bgRgb = 0xF59E0B, style = TuiCellStyle.BOLD)
        } else {
            surface.fillRect(statusRow, 0, 1, surface.cols, ' ', 0x94A3B8, 0x0F172A)
            val shortcuts = " Ctrl+O: Menu | [n] New | [t] Next | [s] Settings | [q] Quit "
            surface.drawText(statusRow, 0, shortcuts, fgRgb = 0xE2E8F0, bgRgb = 0x0F172A)

            val availableRightWidth = surface.cols - shortcuts.length - 4
            val noticeText = state.statusNotice?.let { " ✓ $it " }
            val selectionHint = " Selection: Ctrl+Shift+C copy | Esc clear "
            when {
                noticeText != null && surface.cols >= noticeText.length + 2 -> {
                    val rightCol = (surface.cols - noticeText.length - 1).coerceAtLeast(0)
                    surface.drawText(
                        statusRow,
                        rightCol,
                        noticeText,
                        fgRgb = 0xFFFFFF,
                        bgRgb = 0x059669,
                        style = TuiCellStyle.BOLD,
                    )
                }
                noticeText == null && state.activeTab?.selection != null && availableRightWidth >= selectionHint.length -> {
                    val rightCol = surface.cols - selectionHint.length - 2
                    surface.drawText(
                        statusRow,
                        rightCol,
                        selectionHint,
                        fgRgb = 0xE0E7FF,
                        bgRgb = 0x3730A3,
                        style = TuiCellStyle.BOLD,
                    )
                }
                else -> {
                    val cwd =
                        state.activeTab
                            ?.terminalState
                            ?.currentWorkingDirectory
                            ?.takeIf { it.isNotBlank() }
                    val fullSummary =
                        if (cwd != null) {
                            "$cwd | ${state.settings.serverUrl} | ${state.settings.theme}"
                        } else {
                            "${state.settings.serverUrl} | ${state.settings.theme}"
                        }
                    val rightSummary =
                        when {
                            fullSummary.length <= availableRightWidth -> fullSummary
                            cwd != null && cwd.length <= availableRightWidth -> cwd
                            cwd != null && availableRightWidth > 1 -> "…" + cwd.takeLast(availableRightWidth - 1)
                            else -> null
                        }
                    if (rightSummary != null) {
                        val rightCol = surface.cols - rightSummary.length - 2
                        surface.drawText(statusRow, rightCol, rightSummary, fgRgb = 0x64748B, bgRgb = 0x0F172A)
                    }
                }
            }
        }
    }

    private data class SettingsFieldDescriptor(
        val field: SettingsField,
        val label: String,
        val value: String,
        val isInputField: Boolean,
    )

    private fun renderAddWorkspaceModal(
        modal: AddWorkspaceModalState,
        surface: TuiSurface,
    ) {
        val visibleRows = computeAddWorkspaceVisibleRows(surface.rows, modal.availableWorkspaces.size)
        val modalWidth = 56.coerceAtMost(surface.cols - 4).coerceAtLeast(20)
        val modalHeight = (8 + visibleRows).coerceAtMost(surface.rows - 4)
        val modalRow = ((surface.rows - modalHeight) / 2).coerceAtLeast(1)
        val modalCol = ((surface.cols - modalWidth) / 2).coerceAtLeast(1)
        val contentMaxWidth = (modalWidth - 6).coerceAtLeast(1)

        surface.drawBox(
            row = modalRow,
            col = modalCol,
            height = modalHeight,
            width = modalWidth,
            title = "Add Workspace",
            borderFgRgb = 0x6366F1,
            bgRgb = 0x090D16,
            titleFgRgb = 0x818CF8,
        )

        val isCustomSelected = modal.selectedIndex == 0
        val customPrompt = formatInputField("> Custom: ", modal.customName, isCustomSelected, contentMaxWidth)
        surface.drawText(
            row = modalRow + 3,
            col = modalCol + 3,
            text = customPrompt,
            fgRgb = if (isCustomSelected) 0xFFFFFF else 0x94A3B8,
            bgRgb = if (isCustomSelected) 0x1E293B else 0x090D16,
            style = if (isCustomSelected) TuiCellStyle.BOLD else TuiCellStyle.NONE,
            maxWidth = contentMaxWidth,
        )

        val r = modalRow + 5
        if (modal.isLoading) {
            surface.drawText(
                row = r,
                col = modalCol + 3,
                text = "Discovering workspaces...",
                fgRgb = 0xF59E0B,
                bgRgb = 0x090D16,
                maxWidth = contentMaxWidth,
            )
        } else if (modal.availableWorkspaces.isEmpty()) {
            surface.drawText(
                row = r,
                col = modalCol + 3,
                text = "(No remote workspaces discovered)",
                fgRgb = 0x64748B,
                bgRgb = 0x090D16,
                maxWidth = contentMaxWidth,
            )
        } else {
            val total = modal.availableWorkspaces.size
            val maxOffset = (total - visibleRows).coerceAtLeast(0)
            var windowStart = modal.scrollOffset.coerceIn(0, maxOffset)
            if (modal.selectedIndex >= 1) {
                val wsIdx = (modal.selectedIndex - 1).coerceIn(0, total - 1)
                if (wsIdx < windowStart) {
                    windowStart = wsIdx
                } else if (wsIdx >= windowStart + visibleRows) {
                    windowStart = (wsIdx - visibleRows + 1).coerceIn(0, maxOffset)
                }
            }

            if (total > visibleRows) {
                val upArrow = if (windowStart > 0) "▲" else " "
                val downArrow = if (windowStart + visibleRows < total) "▼" else " "
                val posText = if (modal.selectedIndex >= 1) "${modal.selectedIndex}/$total" else "1..$visibleRows of $total"
                val headerText = "Workspaces ($posText) $upArrow$downArrow"
                surface.drawText(
                    row = modalRow + 4,
                    col = modalCol + 3,
                    text = headerText,
                    fgRgb = 0x64748B,
                    bgRgb = 0x090D16,
                    maxWidth = contentMaxWidth,
                )
            }

            val listMaxWidth = if (total > visibleRows) (contentMaxWidth - 2).coerceAtLeast(1) else contentMaxWidth
            val count = minOf(visibleRows, total - windowStart)
            for (i in 0 until count) {
                val actualIdx = windowStart + i
                val ws = modal.availableWorkspaces[actualIdx]
                val isSelected = modal.selectedIndex == actualIdx + 1
                val prefix = if (isSelected) "→ " else "  "
                val sessionStatus = modal.sessionStatuses[ws]
                val statusSuffix = formatDetachedSessionSuffix(sessionStatus)
                val rowFg = if (isSelected) 0xFFFFFF else 0xE2E8F0
                val rowBg = if (isSelected) 0x1E293B else 0x090D16
                val rowStyle = if (isSelected) TuiCellStyle.BOLD else TuiCellStyle.NONE
                val (namePart, suffixPart) =
                    if (statusSuffix.isEmpty()) {
                        val rawText = "$prefix$ws"
                        val displayText =
                            if (rawText.length > listMaxWidth && listMaxWidth > 1) {
                                rawText.take(listMaxWidth - 1) + "…"
                            } else {
                                rawText.take(listMaxWidth)
                            }
                        displayText to ""
                    } else {
                        val full = "$prefix$ws$statusSuffix"
                        if (full.length <= listMaxWidth) {
                            "$prefix$ws" to statusSuffix
                        } else if (listMaxWidth > prefix.length + statusSuffix.length + 2) {
                            val maxWsLen = listMaxWidth - prefix.length - statusSuffix.length
                            val truncatedWs = ws.take(maxWsLen - 1) + "…"
                            "$prefix$truncatedWs" to statusSuffix
                        } else {
                            val displayText =
                                if (listMaxWidth > 1) full.take(listMaxWidth - 1) + "…" else full.take(listMaxWidth)
                            displayText to ""
                        }
                    }
                surface.drawText(
                    row = modalRow + 5 + i,
                    col = modalCol + 3,
                    text = namePart,
                    fgRgb = rowFg,
                    bgRgb = rowBg,
                    style = rowStyle,
                    maxWidth = listMaxWidth,
                )
                if (suffixPart.isNotEmpty()) {
                    surface.drawText(
                        row = modalRow + 5 + i,
                        col = modalCol + 3 + namePart.length,
                        text = suffixPart,
                        fgRgb = detachedSessionColor(sessionStatus),
                        bgRgb = rowBg,
                        style = rowStyle,
                        maxWidth = (listMaxWidth - namePart.length).coerceAtLeast(0),
                    )
                }
            }

            if (total > visibleRows) {
                val scrollCol = modalCol + modalWidth - 3
                val thumbRowOffset =
                    if (maxOffset > 0) {
                        ((windowStart.toFloat() / maxOffset) * (visibleRows - 1)).toInt().coerceIn(0, visibleRows - 1)
                    } else {
                        0
                    }
                for (rowIdx in 0 until visibleRows) {
                    val isThumb = rowIdx == thumbRowOffset
                    val ch = if (isThumb) '█' else '│'
                    val fg = if (isThumb) 0x818CF8 else 0x334155
                    surface.setCell(modalRow + 5 + rowIdx, scrollCol, ch, fg, 0x090D16)
                }
            }
        }

        val footer = "[Enter] Open  [Esc] Cancel"
        surface.drawText(
            row = modalRow + modalHeight - 2,
            col = modalCol + 3,
            text = footer,
            fgRgb = 0x64748B,
            bgRgb = 0x090D16,
            maxWidth = contentMaxWidth,
        )
    }

    internal fun formatDetachedSessionSuffix(status: RemoteSessionStatus?): String {
        if (status == null || !status.running) return ""
        val normalized =
            status.agentState
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
        val stateLabel =
            when (normalized) {
                "idle", "ready" -> "idle"
                "thinking" -> "thinking"
                "working", "running" -> "working"
                "tool_use", "tool" -> "tool"
                "reviewing" -> "review"
                "waiting", "blocked" -> "waiting"
                "starting", "initializing", "authenticating" -> "starting"
                "error" -> "error"
                null -> if (status.waitingConfirmation) "waiting" else "running"
                else -> normalized
            }
        val attentionMark = if (status.unreadAttention || status.waitingConfirmation) "!" else ""
        return " [$stateLabel$attentionMark]"
    }

    private fun detachedSessionColor(status: RemoteSessionStatus?): Int {
        if (status == null || !status.running) return 0x64748B
        if (status.unreadAttention || status.waitingConfirmation) return 0xF59E0B
        return when (status.agentState?.trim()?.lowercase()) {
            "waiting", "blocked", "starting", "initializing", "authenticating" -> 0xF59E0B
            "error" -> 0xEF4444
            "working", "running", "tool_use", "tool" -> 0x38BDF8
            "thinking", "reviewing" -> 0xA78BFA
            else -> 0x10B981
        }
    }

    private fun renderSettingsModal(
        modal: SettingsModalState,
        surface: TuiSurface,
    ) {
        val modalWidth = 62.coerceAtMost(surface.cols - 4).coerceAtLeast(24)
        val modalHeight = 15.coerceAtMost(surface.rows - 4).coerceAtLeast(8)
        val modalRow = ((surface.rows - modalHeight) / 2).coerceAtLeast(1)
        val modalCol = ((surface.cols - modalWidth) / 2).coerceAtLeast(1)
        val contentMaxWidth = (modalWidth - 6).coerceAtLeast(1)

        surface.drawBox(
            row = modalRow,
            col = modalCol,
            height = modalHeight,
            width = modalWidth,
            title = "Settings",
            borderFgRgb = 0x10B981,
            bgRgb = 0x090D16,
            titleFgRgb = 0x34D399,
        )

        val maskedPass = "*".repeat(modal.basicPass.length)
        val fields =
            listOf(
                SettingsFieldDescriptor(SettingsField.SERVER_URL, "Server URL ", modal.serverUrl, isInputField = true),
                SettingsFieldDescriptor(SettingsField.BASIC_USER, "Basic User ", modal.basicUser, isInputField = true),
                SettingsFieldDescriptor(SettingsField.BASIC_PASS, "Basic Pass ", maskedPass, isInputField = true),
                SettingsFieldDescriptor(SettingsField.THEME, "Theme      ", "< ${modal.theme.displayName} >", isInputField = false),
            )

        fun drawField(
            r: Int,
            desc: SettingsFieldDescriptor,
        ) {
            val isFocused = modal.focusedField == desc.field
            val text =
                if (desc.isInputField) {
                    formatInputField("${desc.label}: ", desc.value, isFocused, contentMaxWidth)
                } else {
                    val raw = "${desc.label}: ${desc.value}"
                    if (raw.length > contentMaxWidth && contentMaxWidth > 1) {
                        raw.take(contentMaxWidth - 1) + "…"
                    } else {
                        raw.take(contentMaxWidth)
                    }
                }
            surface.drawText(
                row = r,
                col = modalCol + 3,
                text = text,
                fgRgb = if (isFocused) 0xFFFFFF else 0x94A3B8,
                bgRgb = if (isFocused) 0x1E293B else 0x090D16,
                style = if (isFocused) TuiCellStyle.BOLD else TuiCellStyle.NONE,
                maxWidth = contentMaxWidth,
            )
        }

        if (modalHeight >= 15) {
            fields.forEachIndexed { index, desc ->
                drawField(modalRow + 2 + (index * 2), desc)
            }
        } else {
            val availableBodyRows = (modalHeight - 4).coerceAtLeast(1)
            val visibleCount = minOf(availableBodyRows, fields.size)
            val focusedIndex = modal.focusedField.ordinal
            val maxStart = (fields.size - visibleCount).coerceAtLeast(0)
            val start = (focusedIndex - visibleCount / 2).coerceIn(0, maxStart)

            for (i in 0 until visibleCount) {
                drawField(modalRow + 2 + i, fields[start + i])
            }
        }

        val footer = "[Tab/Arrows] Navigate  [Enter] Save  [Esc] Cancel"
        val safeFooter =
            if (footer.length > contentMaxWidth && contentMaxWidth > 1) {
                footer.take(contentMaxWidth - 1) + "…"
            } else {
                footer.take(contentMaxWidth)
            }
        surface.drawText(
            row = modalRow + modalHeight - 2,
            col = modalCol + 3,
            text = safeFooter,
            fgRgb = 0x64748B,
            bgRgb = 0x090D16,
            maxWidth = contentMaxWidth,
        )
    }
}
