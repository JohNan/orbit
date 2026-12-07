package com.johnan.orbit.ui.components

import androidx.compose.ui.geometry.Offset
import com.johnan.orbit.ui.calculateFirstVisibleRow
import com.johnan.terminal.core.ArrowDirection
import com.johnan.terminal.core.KITTY_PLACEHOLDER_CODEPOINT
import com.johnan.terminal.core.KittyKeyboardProtocol
import com.johnan.terminal.core.PromptMark
import com.johnan.terminal.core.PromptMarkType
import com.johnan.terminal.core.SelectionState
import com.johnan.terminal.core.TerminalCell
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalSelection
import com.johnan.terminal.core.TerminalSelectionLogic
import com.johnan.terminal.ui.ModifierKeyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalViewportTest {
    private fun makeRow(
        text: String,
        wideSpacerIndices: Set<Int> = emptySet(),
    ): Array<TerminalCell> =
        Array(text.length) { i ->
            TerminalCell(
                char = text[i],
                isWideSpacer = i in wideSpacerIndices,
            )
        }

    @Test
    fun testExtractSelectedTextEmptyState() {
        val state =
            TerminalScreenState(
                rows = emptyList(),
                cols = 80,
                terminalRows = 24,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = false,
                scrollback = emptyList(),
            )
        val selection = TerminalSelection(0, 0, 1, 10)
        assertEquals("", extractSelectedText(selection, state))
    }

    @Test
    fun testExtractSelectedTextAcrossScrollbackAndRows() {
        val scrollbackRow0 = makeRow("scrollback line 0    ")
        val scrollbackRow1 = makeRow("scrollback line 1    ")
        val visibleRow0 = makeRow("visible row 0        ")
        val visibleRow1 = makeRow("visible row 1        ")

        val state =
            TerminalScreenState(
                rows = listOf(visibleRow0, visibleRow1),
                cols = 21,
                terminalRows = 2,
                cursorRow = 1,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = listOf(scrollbackRow0, scrollbackRow1),
            )

        // Select from scrollback row 1 col 11 through visible row 0 col 12
        // Total rows = 4 (indices 0, 1 in scrollback, 2, 3 in visible rows)
        val selection =
            TerminalSelection(
                startRow = 1,
                startCol = 11,
                endRow = 2,
                endCol = 12,
            )

        val result = extractSelectedText(selection, state)
        val expected = "line 1\nvisible row 0"
        assertEquals(expected, result)
    }

    @Test
    fun testExtractSelectedTextWideSpacerSkipping() {
        // Wide char '你' occupies 2 cells: col 0 has '你', col 1 has wide spacer
        val row =
            arrayOf(
                TerminalCell(char = '你', isWideSpacer = false),
                TerminalCell(char = ' ', isWideSpacer = true),
                TerminalCell(char = '好', isWideSpacer = false),
                TerminalCell(char = ' ', isWideSpacer = true),
                TerminalCell(char = '!', isWideSpacer = false),
            )

        val state =
            TerminalScreenState(
                rows = listOf(row),
                cols = 5,
                terminalRows = 1,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
            )

        val selection =
            TerminalSelection(
                startRow = 0,
                startCol = 0,
                endRow = 0,
                endCol = 4,
            )

        assertEquals("你好!", extractSelectedText(selection, state))
    }

    @Test
    fun testExtractSelectedTextNullCharToSpaceAndTrimEnd() {
        val row =
            arrayOf(
                TerminalCell(char = 'H'),
                TerminalCell(char = 'i'),
                TerminalCell(char = '\u0000'),
                TerminalCell(char = '\u0000'),
            )

        val state =
            TerminalScreenState(
                rows = listOf(row),
                cols = 4,
                terminalRows = 1,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
            )

        val selection =
            TerminalSelection(
                startRow = 0,
                startCol = 0,
                endRow = 0,
                endCol = 3,
            )

        // Trailing spaces/null chars are trimmed
        assertEquals("Hi", extractSelectedText(selection, state))
    }

    @Test
    fun testExtractSelectedTextReversedSelection() {
        val row0 = makeRow("First line  ")
        val row1 = makeRow("Second line ")

        val state =
            TerminalScreenState(
                rows = listOf(row0, row1),
                cols = 12,
                terminalRows = 2,
                cursorRow = 1,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
            )

        // Backwards selection: start is after end
        val selection =
            TerminalSelection(
                startRow = 1,
                startCol = 5,
                endRow = 0,
                endCol = 0,
            )

        val expected = "First line\nSecond"
        assertEquals(expected, extractSelectedText(selection, state))
    }

    @Test
    fun testExtractSelectedTextSupplementaryCodepoint() {
        // Nerd Font supplementary codepoint (e.g., 0xF024B = Material Design folder icon)
        val nerdIconCell = TerminalCell.createCodepoint(codepoint = 0xF024B, width = 1)
        val row =
            arrayOf(
                nerdIconCell,
                TerminalCell(char = ' '),
                TerminalCell(char = 's'),
                TerminalCell(char = 'r'),
                TerminalCell(char = 'c'),
            )

        val state =
            TerminalScreenState(
                rows = listOf(row),
                cols = 5,
                terminalRows = 1,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
            )

        val selection =
            TerminalSelection(
                startRow = 0,
                startCol = 0,
                endRow = 0,
                endCol = 4,
            )

        assertEquals("${nerdIconCell.glyphString()} src", extractSelectedText(selection, state))
    }

    @Test
    fun testExtractSelectedTextKittyPlaceholderReplacedWithSpace() {
        val placeholderCell = TerminalCell.createCodepoint(codepoint = KITTY_PLACEHOLDER_CODEPOINT, width = 1)
        val row =
            arrayOf(
                TerminalCell(char = '['),
                placeholderCell,
                placeholderCell,
                TerminalCell(char = ']'),
            )

        val state =
            TerminalScreenState(
                rows = listOf(row),
                cols = 4,
                terminalRows = 1,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
            )

        val selection =
            TerminalSelection(
                startRow = 0,
                startCol = 0,
                endRow = 0,
                endCol = 3,
            )

        assertEquals("[  ]", extractSelectedText(selection, state))
    }

    @Test
    fun testExtractVisibleScreenTextKittyPlaceholderReplacedWithSpace() {
        val placeholderCell = TerminalCell.createCodepoint(codepoint = KITTY_PLACEHOLDER_CODEPOINT, width = 1)
        val row =
            arrayOf(
                TerminalCell(char = 'i'),
                TerminalCell(char = 'm'),
                TerminalCell(char = 'g'),
                TerminalCell(char = ':'),
                placeholderCell,
                TerminalCell(char = '!'),
            )

        val state =
            TerminalScreenState(
                rows = listOf(row),
                cols = 6,
                terminalRows = 1,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
            )

        assertEquals("img: !", extractVisibleScreenText(state))
    }

    @Test
    fun testEncodeToolbarSpecialKey() {
        // ESC without modifiers or flags
        assertEquals("\u001B", encodeToolbarSpecialKey(27, ModifierKeyState()))
        // ESC with Alt
        assertEquals("\u001B\u001B", encodeToolbarSpecialKey(27, ModifierKeyState(altPressed = true)))
        // ESC with Kitty keyboard disambiguate flag
        assertEquals(
            "\u001B[27u",
            encodeToolbarSpecialKey(
                27,
                ModifierKeyState(),
                KittyKeyboardProtocol.DISAMBIGUATE_ESCAPE_CODES,
            ),
        )

        // TAB without modifiers
        assertEquals("\t", encodeToolbarSpecialKey(9, ModifierKeyState()))
        // TAB with Shift (backtab without flags)
        assertEquals("\u001B[Z", encodeToolbarSpecialKey(9, ModifierKeyState(shiftPressed = true)))
        // TAB with Shift and Kitty flag
        assertEquals(
            "\u001B[9;2u",
            encodeToolbarSpecialKey(
                9,
                ModifierKeyState(shiftPressed = true),
                KittyKeyboardProtocol.DISAMBIGUATE_ESCAPE_CODES,
            ),
        )

        // Enter without modifiers or flags
        assertEquals("\r", encodeToolbarSpecialKey(13, ModifierKeyState()))
        // Enter with Shift (fallback newline without flags)
        assertEquals("\n", encodeToolbarSpecialKey(13, ModifierKeyState(shiftPressed = true)))
        // Enter with Shift and Kitty flag
        assertEquals(
            "\u001B[13;2u",
            encodeToolbarSpecialKey(
                13,
                ModifierKeyState(shiftPressed = true),
                KittyKeyboardProtocol.DISAMBIGUATE_ESCAPE_CODES,
            ),
        )
        // Enter with Ctrl and Kitty flag
        assertEquals(
            "\u001B[13;5u",
            encodeToolbarSpecialKey(
                13,
                ModifierKeyState(ctrlPressed = true),
                KittyKeyboardProtocol.DISAMBIGUATE_ESCAPE_CODES,
            ),
        )
    }

    @Test
    fun testEncodeToolbarNavKey() {
        // Home
        assertEquals("\u001B[H", encodeToolbarNavKey('H', ModifierKeyState()))
        assertEquals("\u001B[1;2H", encodeToolbarNavKey('H', ModifierKeyState(shiftPressed = true)))
        assertEquals("\u001B[1;3H", encodeToolbarNavKey('H', ModifierKeyState(altPressed = true)))
        assertEquals("\u001B[1;5H", encodeToolbarNavKey('H', ModifierKeyState(ctrlPressed = true)))
        assertEquals(
            "\u001B[1;6H",
            encodeToolbarNavKey('H', ModifierKeyState(shiftPressed = true, ctrlPressed = true)),
        )

        // End
        assertEquals("\u001B[F", encodeToolbarNavKey('F', ModifierKeyState()))
        assertEquals("\u001B[1;2F", encodeToolbarNavKey('F', ModifierKeyState(shiftPressed = true)))
        assertEquals("\u001B[1;3F", encodeToolbarNavKey('F', ModifierKeyState(altPressed = true)))
        assertEquals("\u001B[1;5F", encodeToolbarNavKey('F', ModifierKeyState(ctrlPressed = true)))
    }

    @Test
    fun testEncodeArrowKeySequence() {
        // Basic cursor keys
        assertEquals("\u001B[A", encodeArrowKeySequence(ArrowDirection.UP))
        assertEquals("\u001B[B", encodeArrowKeySequence(ArrowDirection.DOWN))
        assertEquals("\u001B[C", encodeArrowKeySequence(ArrowDirection.RIGHT))
        assertEquals("\u001B[D", encodeArrowKeySequence(ArrowDirection.LEFT))

        // Application cursor keys (when mod == 1)
        assertEquals("\u001BOA", encodeArrowKeySequence(ArrowDirection.UP, applicationCursorKeys = true))
        assertEquals("\u001BOB", encodeArrowKeySequence(ArrowDirection.DOWN, applicationCursorKeys = true))

        // Modifiers override application cursor mode
        // Shift (mod 2)
        assertEquals("\u001B[1;2A", encodeArrowKeySequence(ArrowDirection.UP, shift = true))
        assertEquals(
            "\u001B[1;2A",
            encodeArrowKeySequence(ArrowDirection.UP, shift = true, applicationCursorKeys = true),
        )
        // Alt (mod 3)
        assertEquals("\u001B[1;3B", encodeArrowKeySequence(ArrowDirection.DOWN, alt = true))
        // Shift + Alt (mod 4)
        assertEquals("\u001B[1;4C", encodeArrowKeySequence(ArrowDirection.RIGHT, shift = true, alt = true))
        // Ctrl (mod 5)
        assertEquals("\u001B[1;5D", encodeArrowKeySequence(ArrowDirection.LEFT, ctrl = true))
        // Shift + Ctrl (mod 6)
        assertEquals("\u001B[1;6A", encodeArrowKeySequence(ArrowDirection.UP, shift = true, ctrl = true))
        // Alt + Ctrl (mod 7)
        assertEquals("\u001B[1;7B", encodeArrowKeySequence(ArrowDirection.DOWN, alt = true, ctrl = true))
        // Shift + Alt + Ctrl (mod 8)
        assertEquals(
            "\u001B[1;8C",
            encodeArrowKeySequence(ArrowDirection.RIGHT, shift = true, alt = true, ctrl = true),
        )
    }

    @Test
    fun testExtractLastCommandOutputFromState() {
        val row0 = makeRow("user@orbit:~$ echo hello ")
        val row1 = makeRow("hello                     ")
        val row2 = makeRow("user@orbit:~$             ")

        val state =
            TerminalScreenState(
                rows = listOf(row0, row1, row2),
                cols = 26,
                terminalRows = 3,
                cursorRow = 2,
                cursorCol = 14,
                cursorVisible = true,
                scrollback = emptyList(),
                promptMarks =
                    listOf(
                        PromptMark(PromptMarkType.PROMPT_START, absLine = 0, col = 0),
                        PromptMark(PromptMarkType.COMMAND_START, absLine = 0, col = 14),
                        PromptMark(PromptMarkType.OUTPUT_START, absLine = 1, col = 0),
                        PromptMark(PromptMarkType.COMMAND_FINISHED, absLine = 1, col = 5, exitCode = 0),
                        PromptMark(PromptMarkType.PROMPT_START, absLine = 2, col = 0),
                    ),
            )

        val output = extractLastCommandOutputFromState(state)
        assertEquals("hello", output)
    }

    @Test
    fun testExtractLastCommandOutputFromStateNoOutputReturnsNull() {
        val state =
            TerminalScreenState(
                rows = listOf(makeRow("user@orbit:~$ ")),
                cols = 14,
                terminalRows = 1,
                cursorRow = 0,
                cursorCol = 14,
                cursorVisible = true,
                scrollback = emptyList(),
            )
        assertEquals(null, extractLastCommandOutputFromState(state))
    }

    @Test
    fun testCalculateFirstVisibleRow() {
        assertEquals(0, calculateFirstVisibleRow(scrollValue = 100, maxScrollValue = 0, totalRows = 50, visibleRows = 24))
        assertEquals(0, calculateFirstVisibleRow(scrollValue = 100, maxScrollValue = 200, totalRows = 20, visibleRows = 24))
        assertEquals(0, calculateFirstVisibleRow(scrollValue = 100, maxScrollValue = 200, totalRows = 24, visibleRows = 24))
        assertEquals(0, calculateFirstVisibleRow(scrollValue = 0, maxScrollValue = 1000, totalRows = 100, visibleRows = 24))
        assertEquals(38, calculateFirstVisibleRow(scrollValue = 500, maxScrollValue = 1000, totalRows = 100, visibleRows = 24))
        assertEquals(76, calculateFirstVisibleRow(scrollValue = 1000, maxScrollValue = 1000, totalRows = 100, visibleRows = 24))
        assertEquals(76, calculateFirstVisibleRow(scrollValue = 1500, maxScrollValue = 1000, totalRows = 100, visibleRows = 24))
        assertEquals(9, calculateFirstVisibleRow(scrollValue = 100, maxScrollValue = 100, totalRows = 10, visibleRows = 0))
    }

    @Test
    fun testSelectionPhaseInstructionAllVariants() {
        assertEquals("", selectionPhaseInstruction(SelectionState.None))
        assertEquals("Tap to set Start Point", selectionPhaseInstruction(SelectionState.CopyModeActive))

        val startPlaced = TerminalSelectionLogic.onSingleTap(SelectionState.CopyModeActive, 1, 2)
        assertTrue(startPlaced is SelectionState.StartCursorPlaced)
        assertEquals("Tap to set End · Long-press to adjust Start", selectionPhaseInstruction(startPlaced))

        val startDragging = TerminalSelectionLogic.startDraggingStartCursor(startPlaced, 1, 3)
        assertTrue(startDragging is SelectionState.StartCursorDragging)
        assertEquals("Adjusting Start Point…", selectionPhaseInstruction(startDragging))

        val endDragging = SelectionState.EndCursorDragging(startRow = 1, startCol = 2, endRow = 2, endCol = 5)
        assertEquals("Adjusting End Point…", selectionPhaseInstruction(endDragging))

        val complete = SelectionState.SelectionComplete(TerminalSelection(1, 2, 2, 5))
        assertEquals("Refine End Point or Copy", selectionPhaseInstruction(complete))
    }

    @Test
    fun testTerminalSelectionLogicFindWordBoundsSelectWordAndSelectLine() {
        val row0 = makeRow("hello world_123  ")
        val row1 = makeRow("  second line    ")
        val state =
            TerminalScreenState(
                rows = listOf(row0, row1),
                cols = 17,
                terminalRows = 2,
                cursorRow = 0,
                cursorCol = 0,
                cursorVisible = true,
                scrollback = emptyList(),
            )

        assertEquals(0..4, TerminalSelectionLogic.findWordBounds(row0, 2))
        assertEquals(6..14, TerminalSelectionLogic.findWordBounds(row0, 8))
        assertEquals(5..5, TerminalSelectionLogic.findWordBounds(row0, 5))

        val wordState = TerminalSelectionLogic.selectWord(0, 8, row0)
        assertTrue(wordState is SelectionState.SelectionComplete)
        val wordSel = (wordState as SelectionState.SelectionComplete).selection
        assertEquals(TerminalSelection(0, 6, 0, 14), wordSel)
        assertEquals("world_123", extractSelectedText(wordSel, state))

        val lineState = TerminalSelectionLogic.selectLine(1, state.cols)
        assertTrue(lineState is SelectionState.SelectionComplete)
        val lineSel = (lineState as SelectionState.SelectionComplete).selection
        assertEquals(1, lineSel.startRow)
        assertEquals(0, lineSel.startCol)
        assertEquals(1, lineSel.endRow)
        assertEquals("  second line", extractSelectedText(lineSel, state))
    }

    @Test
    fun testCalculateContextMenuViewportOffset() {
        // Zero scrollback preserves offset inside viewport bounds
        assertEquals(
            Offset(120f, 340f),
            calculateContextMenuViewportOffset(
                menuOffset = Offset(120f, 340f),
                scrollOffsetPx = 0,
                viewportWidthPx = 800f,
                viewportHeightPx = 1200f,
            ),
        )

        // Subtracts scrollback pixel offset from scrolled content coordinates
        assertEquals(
            Offset(250f, 200f),
            calculateContextMenuViewportOffset(
                menuOffset = Offset(250f, 1200f),
                scrollOffsetPx = 1000,
                viewportWidthPx = 800f,
                viewportHeightPx = 600f,
            ),
        )

        // Clamps negative and out-of-bounds coordinates to viewport bounds
        assertEquals(
            Offset(0f, 0f),
            calculateContextMenuViewportOffset(
                menuOffset = Offset(-10f, 100f),
                scrollOffsetPx = 300,
                viewportWidthPx = 800f,
                viewportHeightPx = 600f,
            ),
        )
        assertEquals(
            Offset(800f, 600f),
            calculateContextMenuViewportOffset(
                menuOffset = Offset(950f, 1800f),
                scrollOffsetPx = 500,
                viewportWidthPx = 800f,
                viewportHeightPx = 600f,
            ),
        )
    }
}
