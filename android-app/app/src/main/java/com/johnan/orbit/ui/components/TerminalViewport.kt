package com.johnan.orbit.ui.components

import android.app.Activity
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.johnan.orbit.R
import com.johnan.orbit.ui.AgyUiSettings
import com.johnan.orbit.ui.ConnectionStatus
import com.johnan.orbit.ui.WorkspaceTab
import com.johnan.orbit.ui.theme.AccentGreen
import com.johnan.orbit.ui.theme.BackgroundDark
import com.johnan.orbit.ui.theme.BorderDark
import com.johnan.orbit.ui.theme.SurfaceDark
import com.johnan.orbit.ui.theme.SurfaceVariantDark
import com.johnan.orbit.ui.theme.TextPrimaryDark
import com.johnan.orbit.ui.theme.TextSecondaryDark
import com.johnan.orbit.util.copyToClipboard
import com.johnan.orbit.util.getTextFromClipboard
import com.johnan.terminal.core.ArrowDirection
import com.johnan.terminal.core.KITTY_PLACEHOLDER_CODEPOINT
import com.johnan.terminal.core.KittyKeyboardProtocol
import com.johnan.terminal.core.PromptMark
import com.johnan.terminal.core.PromptMarkType
import com.johnan.terminal.core.ScreenBuffer
import com.johnan.terminal.core.SelectionState
import com.johnan.terminal.core.TerminalColorScheme
import com.johnan.terminal.core.TerminalScreenState
import com.johnan.terminal.core.TerminalSelection
import com.johnan.terminal.ui.ModifierKeyState
import com.johnan.terminal.ui.SelectionController
import com.johnan.terminal.ui.TerminalRenderer
import com.johnan.terminal.ui.TerminalUiConfig
import com.johnan.terminal.ui.terminalUiConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val EmptyTerminalStateFlow: StateFlow<TerminalScreenState?> = MutableStateFlow(null)

private val TerminalFontFamily =
    FontFamily(
        Font(R.font.jetbrains_mono_nerd_font_mono_regular, FontWeight.Normal),
        Font(R.font.jetbrains_mono_nerd_font_mono_bold, FontWeight.Bold),
    )

/**
 * Pure helper converting scrolled terminal content coordinates into clamped viewport coordinates
 * for anchoring the long-press context menu.
 */
fun calculateContextMenuViewportOffset(
    menuOffset: Offset,
    scrollOffsetPx: Int,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
): Offset {
    val x = menuOffset.x.coerceIn(0f, viewportWidthPx.coerceAtLeast(0f))
    val y = (menuOffset.y - scrollOffsetPx).coerceIn(0f, viewportHeightPx.coerceAtLeast(0f))
    return Offset(x, y)
}

/**
 * Terminal Viewport hosting TerminalRenderer and the Mobile Key Toolbar
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TerminalViewport(
    activeTab: WorkspaceTab?,
    settings: AgyUiSettings,
    onInput: (String) -> Unit,
    onPaste: (String) -> Unit = onInput,
    onArrowKey: (ArrowDirection, Boolean) -> Unit,
    onExtractLastCommandOutput: () -> String? = { null },
    onOpenSettings: () -> Unit,
    onRestartSession: () -> Unit = {},
    onReconnect: () -> Unit = {},
    onResize: (cols: Int, rows: Int) -> Unit = { _, _ -> },
    onCellMeasured: (widthPx: Int, heightPx: Int) -> Unit = { _, _ -> },
    activeTerminalStateFlow: StateFlow<TerminalScreenState?> = EmptyTerminalStateFlow,
    selectionState: SelectionState = SelectionState.None,
    scrollState: ScrollState = rememberScrollState(),
    onEnterCopyMode: () -> Unit = {},
    onExitCopyMode: () -> Unit = {},
    onPlaceStartCursor: (Int, Int) -> Unit = { _, _ -> },
    onSelectionSingleTap: (Int, Int) -> Unit = { _, _ -> },
    onStartDraggingStartCursor: (Int, Int) -> Unit = { _, _ -> },
    onUpdateStartCursor: (Int, Int) -> Unit = { _, _ -> },
    onFinalizeStartCursor: () -> Unit = {},
    onStartDraggingEndCursor: (Int, Int) -> Unit = { _, _ -> },
    onUpdateEndCursor: (Int, Int) -> Unit = { _, _ -> },
    onFinalizeEndCursor: () -> Unit = {},
    onStartDirectSelection: (Int, Int) -> Unit = { _, _ -> },
    onSelectRange: (Int, Int, Int, Int) -> Unit = { _, _, _, _ -> },
    onCopySelection: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (activeTab == null) {
        // Empty state when no workspaces are open
        Box(
            modifier =
                modifier
                    .fillMaxSize()
                    .background(BackgroundDark),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "No workspace open",
                    color = TextSecondaryDark,
                    fontSize = 14.sp,
                )
                Text(
                    text = "Tap '+' in the header or sidebar to open a workspace",
                    color = TextSecondaryDark,
                    fontSize = 12.sp,
                )
            }
        }
        return
    }

    val focusRequester = remember { FocusRequester() }
    var modifierState by remember { mutableStateOf(ModifierKeyState()) }
    var requestKeyboardToggle by remember { mutableStateOf<(() -> Unit)?>(null) }
    var contextMenuData by remember { mutableStateOf<Triple<Offset, Int, Int>?>(null) }
    LaunchedEffect(activeTab.id) {
        contextMenuData = null
    }
    var pendingPasteText by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val uriHandler = LocalUriHandler.current

    val terminalColorScheme =
        remember(settings.theme) {
            settings.theme.toTerminalColorScheme()
        }

    val handlePaste: (String) -> Unit = { clipText ->
        if (clipText.isEmpty()) {
            Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
        } else if (clipText.contains('\n') || clipText.contains('\r')) {
            pendingPasteText = clipText
        } else {
            onPaste(clipText)
        }
    }

    val toggleSoftKeyboard: () -> Unit = {
        val activity = context as? Activity ?: (context as? ContextWrapper)?.baseContext as? Activity
        if (activity != null) {
            val insetsController = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            val isImeVisible =
                ViewCompat
                    .getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true

            if (isImeVisible) {
                insetsController.hide(WindowInsetsCompat.Type.ime())
            } else {
                requestKeyboardToggle?.invoke()
                focusRequester.requestFocus()
                insetsController.show(WindowInsetsCompat.Type.ime())
            }
        } else {
            requestKeyboardToggle?.invoke() ?: focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    // Paste Confirmation Dialog for multi-line pastes
    pendingPasteText?.let { textToPaste ->
        PasteConfirmDialog(
            textToPaste = textToPaste,
            onConfirm = { text ->
                pendingPasteText = null
                if (text.isNotEmpty()) {
                    onPaste(text)
                }
            },
            onDismiss = {
                pendingPasteText = null
            },
        )
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(BackgroundDark),
    ) {
        // Terminal Renderer Canvas
        BoxWithConstraints(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
        ) {
            // Track IME visibility to stabilize row calculations against soft keyboard layout switches
            val isImeVisible = WindowInsets.isImeVisible
            var stabilizedRows by remember { mutableStateOf<Int?>(null) }

            // Clear stabilized rows when the software keyboard is fully dismissed
            LaunchedEffect(isImeVisible) {
                if (!isImeVisible) {
                    stabilizedRows = null
                }
            }

            val textMeasurer = rememberTextMeasurer()
            val baseTextStyle =
                remember(settings.fontSize) {
                    TextStyle(
                        fontFamily = TerminalFontFamily,
                        fontSize = settings.fontSize.sp,
                    )
                }
            val cellMeasure =
                remember(settings.fontSize, textMeasurer, density) {
                    textMeasurer.measure("W", baseTextStyle)
                }
            val cellWidth = cellMeasure.size.width.toFloat()
            val cellHeight = cellMeasure.size.height.toFloat()

            val availableWidthPx = with(density) { maxWidth.toPx() }
            val availableHeightPx = with(density) { maxHeight.toPx() }

            val rawCalculatedCols = if (cellWidth > 0) (availableWidthPx / cellWidth).toInt().coerceAtLeast(10) else 80
            val rawCalculatedRows = if (cellHeight > 0) (availableHeightPx / cellHeight).toInt().coerceAtLeast(5) else 24

            val calculatedCols = rawCalculatedCols

            // Update stabilized rows inside LaunchedEffect to prevent mutating state during composition.
            // Minor fluctuations (< 5 rows) during layout switches (e.g. ABC <-> symbols) are absorbed to avoid SIGWINCH.
            LaunchedEffect(isImeVisible, rawCalculatedRows) {
                if (isImeVisible) {
                    val current = stabilizedRows
                    if (current == null || kotlin.math.abs(current - rawCalculatedRows) >= 5) {
                        stabilizedRows = rawCalculatedRows
                    }
                }
            }

            val calculatedRows =
                if (isImeVisible && stabilizedRows != null) {
                    stabilizedRows!!
                } else {
                    rawCalculatedRows
                }

            LaunchedEffect(activeTab.id, calculatedCols, calculatedRows, selectionState.isCopyModeActive()) {
                if (calculatedCols > 0 && calculatedRows > 0 && !selectionState.isCopyModeActive()) {
                    onResize(calculatedCols, calculatedRows)
                }
            }

            val uiConfig =
                remember(settings.fontSize, terminalColorScheme) {
                    terminalUiConfig {
                        typography {
                            fontSize = settings.fontSize.sp
                            fontFamily = TerminalFontFamily
                        }
                        colorScheme = terminalColorScheme
                        gestures {
                            touchScrollSendsWheelOnly = true
                            enableMouseDirectSelection = true
                            suppressSoftKeyboardForMouse = true
                            mouseWheelLinesPerStep = 3
                        }
                    }
                }

            val selectionController =
                remember(
                    onStartDirectSelection,
                    onUpdateEndCursor,
                    onFinalizeEndCursor,
                    onExitCopyMode,
                    onSelectRange,
                    haptic,
                    keyboardController,
                ) {
                    SelectionController(
                        onStartDirectTouchSelection = { row, col ->
                            if (contextMenuData == null) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                keyboardController?.hide()
                                onStartDirectSelection(row, col)
                            }
                        },
                        onUpdateEndCursor = { row, col ->
                            if (contextMenuData == null) {
                                onUpdateEndCursor(row, col)
                            }
                        },
                        onFinalizeEndCursorAndCopy = {
                            if (contextMenuData == null) {
                                onFinalizeEndCursor()
                            }
                        },
                        onClearSelection = onExitCopyMode,
                        onSelectRange = onSelectRange,
                    )
                }

            TerminalRendererHost(
                activeTerminalStateFlow = activeTerminalStateFlow,
                uiConfig = uiConfig,
                scrollState = scrollState,
                onInput = onInput,
                onArrowKey = onArrowKey,
                onUrlClick = { rawUrl ->
                    if (selectionState !is SelectionState.None) {
                        return@TerminalRendererHost
                    }
                    val normalizedUrl =
                        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
                            rawUrl
                        } else {
                            "https://$rawUrl"
                        }
                    try {
                        uriHandler.openUri(normalizedUrl)
                    } catch (_: Exception) {
                    }
                },
                focusRequester = focusRequester,
                colorScheme = terminalColorScheme,
                fontSize = settings.fontSize,
                modifierState = modifierState,
                onModifierStateChange = { modifierState = it },
                onKeyboardToggleAvailable = { toggleFn ->
                    requestKeyboardToggle = toggleFn
                },
                onCellMeasured = onCellMeasured,
                selectionState = selectionState,
                selectionController = selectionController,
                onSingleTap = onSelectionSingleTap,
                onStartDraggingStartCursor = { row, col ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onStartDraggingStartCursor(row, col)
                },
                onUpdateStartCursor = onUpdateStartCursor,
                onFinalizeStartCursor = onFinalizeStartCursor,
                onStartDraggingEndCursor = { row, col ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onStartDraggingEndCursor(row, col)
                },
                onUpdateEndCursor = onUpdateEndCursor,
                onFinalizeEndCursorAndCopy = onFinalizeEndCursor,
                onExitCopyMode = onExitCopyMode,
                onLongPress = { offset, row, col ->
                    if (selectionState is SelectionState.None) {
                        contextMenuData = Triple(offset, row, col)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Long-press Context Menu
            contextMenuData?.let { (menuOffset, row, col) ->
                val viewportOffset =
                    calculateContextMenuViewportOffset(
                        menuOffset = menuOffset,
                        scrollOffsetPx = scrollState.value,
                        viewportWidthPx = availableWidthPx,
                        viewportHeightPx = availableHeightPx,
                    )
                val offsetX = with(density) { viewportOffset.x.toDp() }
                val offsetY = with(density) { viewportOffset.y.toDp() }
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(start = offsetX, top = offsetY),
                ) {
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { contextMenuData = null },
                        properties = PopupProperties(focusable = false),
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (selectionState is SelectionState.SelectionComplete) {
                                        "Copy Selection"
                                    } else {
                                        "Select Text (Copy Mode)"
                                    },
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Selection Mode",
                                )
                            },
                            onClick = {
                                contextMenuData = null
                                if (selectionState is SelectionState.SelectionComplete) {
                                    onCopySelection()
                                } else {
                                    onEnterCopyMode()
                                    onPlaceStartCursor(row, col)
                                    keyboardController?.hide()
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Paste") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.ContentPaste,
                                    contentDescription = "Paste",
                                )
                            },
                            onClick = {
                                contextMenuData = null
                                handlePaste(getTextFromClipboard(context).orEmpty())
                            },
                        )
                        val currentTermState = activeTerminalStateFlow.value
                        if (currentTermState?.promptMarks?.any { it.type == PromptMarkType.OUTPUT_START } == true) {
                            DropdownMenuItem(
                                text = { Text("Copy Last Command Output") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy Last Command Output",
                                    )
                                },
                                onClick = {
                                    contextMenuData = null
                                    val output =
                                        onExtractLastCommandOutput()
                                            ?: extractLastCommandOutputFromState(currentTermState)
                                    if (!output.isNullOrEmpty() &&
                                        copyToClipboard(context, "Command Output", output, isSensitive = true)
                                    ) {
                                        Toast.makeText(context, "Command output copied", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Clear Screen") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.ClearAll,
                                    contentDescription = "Clear Screen",
                                )
                            },
                            onClick = {
                                contextMenuData = null
                                onInput("\u000c")
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Restart Agent Session") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Restart Agent Session",
                                )
                            },
                            onClick = {
                                contextMenuData = null
                                onRestartSession()
                            },
                        )
                    }
                }
            }

            // Connection Status Overlay
            if (activeTab.status != ConnectionStatus.CONNECTED) {
                val statusText =
                    when (activeTab.status) {
                        ConnectionStatus.CONNECTING -> "Connecting..."
                        ConnectionStatus.RECONNECTING -> "Reconnecting... · Tap to reconnect"
                        ConnectionStatus.FAILED -> {
                            "Connection Failed: ${activeTab.connectionError ?: "Unknown Error"} · Tap to reconnect"
                        }
                        ConnectionStatus.DISCONNECTED -> "Disconnected · Tap to reconnect"
                        ConnectionStatus.CONNECTED -> ""
                    }

                if (statusText.isNotEmpty()) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(16.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                                .border(1.dp, BorderDark, RoundedCornerShape(6.dp))
                                .clickable(onClick = onReconnect)
                                .padding(12.dp),
                    ) {
                        Text(
                            text = statusText,
                            color = Color(0xFFFF6B6B),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        // Mobile Quick Toolbar / KeyBar (hidden during Copy Mode without resizing PTY)
        if (!selectionState.isCopyModeActive()) {
            val kittyKeyboardFlags by remember(activeTerminalStateFlow) {
                activeTerminalStateFlow
                    .map { it?.kittyKeyboardFlags ?: 0 }
                    .distinctUntilChanged()
            }.collectAsState(initial = activeTerminalStateFlow.value?.kittyKeyboardFlags ?: 0)

            MobileToolbar(
                modifierState = modifierState,
                onModifierChange = { modifierState = it },
                onSendKey = onInput,
                onInput = onInput,
                onArrowKey = onArrowKey,
                onPaste = {
                    handlePaste(getTextFromClipboard(context).orEmpty())
                },
                onToggleKeyboard = toggleSoftKeyboard,
                kittyKeyboardFlags = kittyKeyboardFlags,
            )
        }
    }
}

@Composable
private fun TerminalRendererHost(
    activeTerminalStateFlow: StateFlow<TerminalScreenState?>,
    uiConfig: TerminalUiConfig,
    scrollState: ScrollState,
    onInput: (String) -> Unit,
    onArrowKey: (ArrowDirection, Boolean) -> Unit,
    onUrlClick: (String) -> Unit,
    focusRequester: FocusRequester,
    colorScheme: TerminalColorScheme,
    fontSize: Float,
    modifierState: ModifierKeyState,
    onModifierStateChange: (ModifierKeyState) -> Unit,
    onKeyboardToggleAvailable: (() -> Unit) -> Unit,
    onCellMeasured: (Int, Int) -> Unit,
    selectionState: SelectionState,
    selectionController: SelectionController,
    onSingleTap: (Int, Int) -> Unit,
    onStartDraggingStartCursor: (Int, Int) -> Unit,
    onUpdateStartCursor: (Int, Int) -> Unit,
    onFinalizeStartCursor: () -> Unit,
    onStartDraggingEndCursor: (Int, Int) -> Unit,
    onUpdateEndCursor: (Int, Int) -> Unit,
    onFinalizeEndCursorAndCopy: () -> Unit,
    onExitCopyMode: () -> Unit,
    onLongPress: (Offset, Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val terminalState by activeTerminalStateFlow.collectAsState()
    val fallbackState = remember { TerminalScreenState.from(ScreenBuffer(24, 80)) }

    TerminalRenderer(
        modifier = modifier,
        terminalState = terminalState ?: fallbackState,
        config = uiConfig,
        scrollState = scrollState,
        onInput = onInput,
        onArrowKey = onArrowKey,
        onUrlClick = onUrlClick,
        onLog = {},
        focusRequester = focusRequester,
        colorScheme = colorScheme,
        fontSize = fontSize,
        modifierKeyState = modifierState,
        onModifierStateChange = onModifierStateChange,
        onKeyboardToggleAvailable = onKeyboardToggleAvailable,
        onTerminalResize = { _, _ -> },
        onCellMeasured = { widthPx, heightPx ->
            onCellMeasured(widthPx.toInt(), heightPx.toInt())
        },
        selectionState = selectionState,
        selectionController = selectionController,
        onSingleTap = onSingleTap,
        onStartDraggingStartCursor = onStartDraggingStartCursor,
        onUpdateStartCursor = onUpdateStartCursor,
        onFinalizeStartCursor = onFinalizeStartCursor,
        onStartDraggingEndCursor = onStartDraggingEndCursor,
        onUpdateEndCursor = onUpdateEndCursor,
        onFinalizeEndCursorAndCopy = onFinalizeEndCursorAndCopy,
        onExitCopyMode = onExitCopyMode,
        onLongPress = onLongPress,
    )
}

/**
 * Mobile Toolbar providing quick ESC, TAB, Ctrl, Alt, Arrow, and Nav keys.
 */
@Composable
private fun MobileToolbar(
    modifierState: ModifierKeyState,
    onModifierChange: (ModifierKeyState) -> Unit,
    onSendKey: (String) -> Unit,
    onInput: (String) -> Unit,
    onArrowKey: (ArrowDirection, Boolean) -> Unit,
    onPaste: () -> Unit,
    onToggleKeyboard: () -> Unit,
    modifier: Modifier = Modifier,
    kittyKeyboardFlags: Int = 0,
) {
    var showSlashCommands by remember { mutableStateOf(false) }

    val resetModifiersIfActive: () -> Unit = {
        if (modifierState.hasActiveModifier()) {
            onModifierChange(ModifierKeyState())
        }
    }

    val handleArrowClick: (ArrowDirection) -> Unit = { direction ->
        if (modifierState.ctrlPressed || modifierState.altPressed) {
            val seq =
                encodeArrowKeySequence(
                    direction = direction,
                    shift = modifierState.shiftPressed,
                    alt = modifierState.altPressed,
                    ctrl = modifierState.ctrlPressed,
                )
            onSendKey(seq)
        } else {
            onArrowKey(direction, modifierState.shiftPressed)
        }
        resetModifiersIfActive()
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = SurfaceDark,
        tonalElevation = 4.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, BorderDark),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Row 1: ESC, Alt, Shift, Home, Up, End
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToolKeyButton(
                    label = "ESC",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSendKey(encodeToolbarSpecialKey(27, modifierState, kittyKeyboardFlags))
                        resetModifiersIfActive()
                    },
                )
                ToolKeyButton(
                    label = "Alt",
                    modifier = Modifier.weight(1f),
                    isToggle = true,
                    isPressed = modifierState.altPressed,
                    onClick = { onModifierChange(modifierState.copy(altPressed = !modifierState.altPressed)) },
                )
                ToolKeyButton(
                    label = "Shift",
                    modifier = Modifier.weight(1f),
                    isToggle = true,
                    isPressed = modifierState.shiftPressed,
                    onClick = { onModifierChange(modifierState.copy(shiftPressed = !modifierState.shiftPressed)) },
                )
                ToolKeyButton(
                    label = "Home",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSendKey(encodeToolbarNavKey('H', modifierState))
                        resetModifiersIfActive()
                    },
                )
                ToolKeyButton(
                    label = "▲",
                    modifier = Modifier.weight(1f),
                    onClick = { handleArrowClick(ArrowDirection.UP) },
                )
                ToolKeyButton(
                    label = "End",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSendKey(encodeToolbarNavKey('F', modifierState))
                        resetModifiersIfActive()
                    },
                )
            }

            // Row 2: TAB, Ctrl, /, Left, Down, Right
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToolKeyButton(
                    label = "TAB",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSendKey(encodeToolbarSpecialKey(9, modifierState, kittyKeyboardFlags))
                        resetModifiersIfActive()
                    },
                )
                ToolKeyButton(
                    label = "Ctrl",
                    modifier = Modifier.weight(1f),
                    isToggle = true,
                    isPressed = modifierState.ctrlPressed,
                    onClick = { onModifierChange(modifierState.copy(ctrlPressed = !modifierState.ctrlPressed)) },
                )

                Box(modifier = Modifier.weight(1f)) {
                    ToolKeyButton(
                        label = "/",
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { showSlashCommands = true },
                    )
                    DropdownMenu(
                        expanded = showSlashCommands,
                        onDismissRequest = { showSlashCommands = false },
                        properties = PopupProperties(focusable = false),
                        modifier = Modifier.background(SurfaceDark),
                    ) {
                        val commands = listOf("/model ", "/resume ", "/effort ", "/plan ", "/review ", "/implement ", "/goal ")
                        commands.forEach { cmd ->
                            DropdownMenuItem(
                                text = { Text(cmd, color = TextPrimaryDark, fontFamily = FontFamily.Monospace) },
                                onClick = {
                                    onInput(cmd)
                                    showSlashCommands = false
                                    resetModifiersIfActive()
                                },
                            )
                        }
                    }
                }

                ToolKeyButton(
                    label = "◀",
                    modifier = Modifier.weight(1f),
                    onClick = { handleArrowClick(ArrowDirection.LEFT) },
                )
                ToolKeyButton(
                    label = "▼",
                    modifier = Modifier.weight(1f),
                    onClick = { handleArrowClick(ArrowDirection.DOWN) },
                )
                ToolKeyButton(
                    label = "▶",
                    modifier = Modifier.weight(1f),
                    onClick = { handleArrowClick(ArrowDirection.RIGHT) },
                )
            }

            // Row 3: ↵, Paste, Keyboard
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToolKeyButton(
                    label = "↵",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSendKey(encodeToolbarSpecialKey(13, modifierState, kittyKeyboardFlags))
                        resetModifiersIfActive()
                    },
                )
                ToolKeyButton(
                    label = "📋",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onPaste()
                        resetModifiersIfActive()
                    },
                )
                ToolKeyButton(
                    label = "⌨",
                    modifier = Modifier.weight(1f),
                    isPrimary = true,
                    onClick = onToggleKeyboard,
                )
            }
        }
    }
}

@Composable
private fun ToolKeyButton(
    label: String,
    modifier: Modifier = Modifier,
    isToggle: Boolean = false,
    isPressed: Boolean = false,
    isPrimary: Boolean = false,
    onClick: () -> Unit,
) {
    val bg =
        when {
            isToggle && isPressed -> AccentGreen
            isPrimary -> AccentGreen
            else -> SurfaceVariantDark
        }

    val contentColor =
        when {
            isToggle && isPressed -> Color.White
            isPrimary -> Color.White
            else -> TextPrimaryDark
        }

    val borderColor =
        when {
            isToggle && isPressed -> AccentGreen
            isPrimary -> AccentGreen
            else -> BorderDark
        }

    Box(
        modifier =
            modifier
                .height(36.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(bg)
                .border(1.dp, borderColor, RoundedCornerShape(4.dp))
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

private fun StringBuilder.appendExtractableCell(cell: com.johnan.terminal.core.TerminalCell) {
    if (cell.isWideSpacer) return
    val glyph =
        if (cell.codepoint == 0 || cell.codepoint == KITTY_PLACEHOLDER_CODEPOINT) {
            " "
        } else {
            cell.glyphString()
        }
    append(glyph)
}

/**
 * Extracts non-empty visible text rows from the terminal screen state.
 */
fun extractVisibleScreenText(state: TerminalScreenState): String {
    val lines =
        state.rows.map { row ->
            val sb = StringBuilder()
            for (cell in row) {
                sb.appendExtractableCell(cell)
            }
            sb.toString().trimEnd()
        }
    var lastNonEmpty = lines.size - 1
    while (lastNonEmpty >= 0 && lines[lastNonEmpty].isEmpty()) {
        lastNonEmpty--
    }
    return if (lastNonEmpty >= 0) {
        lines.subList(0, lastNonEmpty + 1).joinToString("\n")
    } else {
        ""
    }
}

/**
 * Extracts selected text from the terminal screen state based on start and end row/col coordinates.
 */
fun extractSelectedText(
    selection: TerminalSelection,
    state: TerminalScreenState,
): String {
    val scrollbackSize = state.scrollback.size
    val totalRows = scrollbackSize + state.rows.size
    if (totalRows == 0) return ""

    val (startR, startC, endR, endC) =
        if (selection.startRow < selection.endRow ||
            (selection.startRow == selection.endRow && selection.startCol <= selection.endCol)
        ) {
            listOf(selection.startRow, selection.startCol, selection.endRow, selection.endCol)
        } else {
            listOf(selection.endRow, selection.endCol, selection.startRow, selection.startCol)
        }

    val clampedStartR = startR.coerceIn(0, totalRows - 1)
    val clampedEndR = endR.coerceIn(0, totalRows - 1)

    val lines = ArrayList<String>(clampedEndR - clampedStartR + 1)
    for (r in clampedStartR..clampedEndR) {
        val rowCells = if (r < scrollbackSize) state.scrollback[r] else state.rows[r - scrollbackSize]
        if (rowCells.isEmpty()) {
            lines.add("")
            continue
        }
        val cStart = if (r == startR) startC.coerceIn(0, rowCells.size - 1) else 0
        val cEnd = if (r == endR) endC.coerceIn(0, rowCells.size - 1) else (rowCells.size - 1)
        val lineSb = StringBuilder()
        for (c in cStart..cEnd) {
            lineSb.appendExtractableCell(rowCells[c])
        }
        lines.add(lineSb.toString().trimEnd())
    }
    return lines.joinToString("\n")
}

fun ModifierKeyState.hasActiveModifier(): Boolean = ctrlPressed || altPressed || shiftPressed

/**
 * Encodes special toolbar keys (ESC, TAB, Enter) according to Kitty Keyboard Protocol and active modifiers.
 */
fun encodeToolbarSpecialKey(
    codepoint: Int,
    modifierState: ModifierKeyState,
    kittyKeyboardFlags: Int = 0,
): String {
    val mods =
        (if (modifierState.shiftPressed) KittyKeyboardProtocol.MODIFIER_SHIFT else 0) or
            (if (modifierState.altPressed) KittyKeyboardProtocol.MODIFIER_ALT else 0) or
            (if (modifierState.ctrlPressed) KittyKeyboardProtocol.MODIFIER_CTRL else 0)

    if (codepoint == 13 && mods == KittyKeyboardProtocol.MODIFIER_SHIFT && kittyKeyboardFlags == 0) {
        return "\n"
    }
    return KittyKeyboardProtocol.encodeKeyEvent(
        codepoint = codepoint,
        modifiers = mods,
        flags = kittyKeyboardFlags,
    )
}

/**
 * Encodes navigation keys (Home, End) with modifier support.
 */
fun encodeToolbarNavKey(
    finalChar: Char,
    modifierState: ModifierKeyState,
): String {
    val mod =
        1 +
            (if (modifierState.shiftPressed) 1 else 0) +
            (if (modifierState.altPressed) 2 else 0) +
            (if (modifierState.ctrlPressed) 4 else 0)
    return if (mod > 1) "\u001B[1;${mod}$finalChar" else "\u001B[$finalChar"
}

/**
 * Encodes arrow key escape sequences supporting modifiers and application cursor keys mode.
 */
fun encodeArrowKeySequence(
    direction: ArrowDirection,
    shift: Boolean = false,
    alt: Boolean = false,
    ctrl: Boolean = false,
    applicationCursorKeys: Boolean = false,
): String {
    val mod = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
    val finalChar =
        when (direction) {
            ArrowDirection.UP -> 'A'
            ArrowDirection.DOWN -> 'B'
            ArrowDirection.RIGHT -> 'C'
            ArrowDirection.LEFT -> 'D'
        }
    return if (mod > 1) {
        "\u001B[1;${mod}$finalChar"
    } else if (applicationCursorKeys) {
        "\u001BO$finalChar"
    } else {
        "\u001B[$finalChar"
    }
}

/**
 * Pure helper to extract the last command output from a [TerminalScreenState] using [PromptMarkType.OUTPUT_START].
 */
fun extractLastCommandOutputFromState(state: TerminalScreenState): String? {
    val lastOutputIdx = state.promptMarks.indexOfLast { it.type == PromptMarkType.OUTPUT_START }
    if (lastOutputIdx < 0) return null
    val startMark = state.promptMarks[lastOutputIdx]
    var endMark: PromptMark? = null
    for (i in (lastOutputIdx + 1) until state.promptMarks.size) {
        if (state.promptMarks[i].type == PromptMarkType.COMMAND_FINISHED ||
            state.promptMarks[i].type == PromptMarkType.PROMPT_START
        ) {
            endMark = state.promptMarks[i]
            break
        }
    }
    val totalLines = state.scrollback.size + state.rows.size
    if (totalLines == 0) return null
    val startLine = startMark.absLine.coerceIn(0, totalLines - 1)
    val endLine = (endMark?.absLine ?: (state.scrollback.size + state.cursorRow)).coerceIn(startLine, totalLines - 1)
    val startCol = startMark.col
    val endCol = endMark?.col ?: state.cursorCol

    val lines = ArrayList<String>()
    for (absIdx in startLine..endLine) {
        val rowCells =
            if (absIdx < state.scrollback.size) {
                state.scrollback[absIdx]
            } else {
                state.rows[absIdx - state.scrollback.size]
            }
        val fromCol = if (absIdx == startLine) startCol.coerceIn(0, rowCells.size) else 0
        val toCol = if (absIdx == endLine) endCol.coerceIn(fromCol, rowCells.size) else rowCells.size
        val sb = StringBuilder()
        for (c in fromCol until toCol) {
            sb.appendExtractableCell(rowCells[c])
        }
        lines.add(sb.toString().trimEnd())
    }
    while (lines.isNotEmpty() && lines.first().isEmpty()) {
        lines.removeAt(0)
    }
    while (lines.isNotEmpty() && lines.last().isEmpty()) {
        lines.removeAt(lines.lastIndex)
    }
    return lines.joinToString("\n")
}
