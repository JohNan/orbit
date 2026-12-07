package com.johnan.orbit.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.johnan.orbit.ui.components.AddWorkspaceModal
import com.johnan.orbit.ui.components.CopyModeTopBar
import com.johnan.orbit.ui.components.SettingsModal
import com.johnan.orbit.ui.components.TerminalViewport
import com.johnan.orbit.ui.components.WorkspaceSidebar
import com.johnan.orbit.ui.components.WorkspaceTabBar
import com.johnan.orbit.ui.theme.AgyTheme
import com.johnan.orbit.ui.theme.BackgroundDark
import com.johnan.orbit.util.copyToClipboard
import com.johnan.terminal.core.TerminalScreenState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.androidx.compose.koinViewModel

private val EmptyTerminalStateFlow: StateFlow<TerminalScreenState?> = MutableStateFlow(null)

/**
 * Pure helper calculating the first visible row index from the current scroll offset.
 */
fun calculateFirstVisibleRow(
    scrollValue: Int,
    maxScrollValue: Int,
    totalRows: Int,
    visibleRows: Int,
): Int {
    val safeVisibleRows = visibleRows.coerceAtLeast(1)
    val maxFirstRow = (totalRows - safeVisibleRows).coerceAtLeast(0)
    if (maxScrollValue <= 0 || maxFirstRow == 0) return 0
    return ((scrollValue.toFloat() / maxScrollValue) * maxFirstRow).toInt().coerceIn(0, maxFirstRow)
}

/**
 * Main Stateful Application Entry Point for Antigravity (agy) Android UI.
 */
@Composable
fun AgyApp(
    viewModel: AgyViewModel = koinViewModel(),
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    LaunchedEffect(viewModel) {
        viewModel.clipboardEvents.collect { text ->
            if (copyToClipboard(context, "Terminal Selection", text, isSensitive = true)) {
                Toast.makeText(context, "Copied to clipboard from terminal", Toast.LENGTH_SHORT).show()
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> viewModel.onAppBackgrounded()
                    Lifecycle.Event.ON_START -> viewModel.onAppForegrounded()
                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    AgyAppContent(
        uiState = uiState,
        activeTerminalStateFlow = viewModel.activeTerminalState,
        onSelectWorkspace = { viewModel.selectWorkspace(it) },
        onCloseWorkspace = { viewModel.closeWorkspace(it) },
        onReconnectWorkspace = { viewModel.reconnectWorkspace(it) },
        onRestartWorkspace = { viewModel.restartWorkspaceSession(it) },
        onOpenWorkspace = { name -> viewModel.openWorkspace(name) },
        onSendInput = { id, text -> viewModel.sendInput(id, text) },
        onPaste = { id, text -> viewModel.paste(id, text) },
        onSendArrowKey = { id, direction, isShift -> viewModel.sendArrowKey(id, direction, isShift) },
        onResize = { id, cols, rows -> viewModel.resizeTerminal(id, cols, rows) },
        onCellMeasured = { widthPx, heightPx -> viewModel.updateCellDimensions(widthPx, heightPx) },
        onExtractLastCommandOutput = { id -> viewModel.extractLastCommandOutput(id) },
        onUpdateServerUrl = { viewModel.updateServerUrl(it) },
        onUpdateHttpBasicCredentials = { user, pass -> viewModel.updateHttpBasicCredentials(user, pass) },
        onUpdateConnectionSettings = viewModel::updateConnectionSettings,
        onUpdateTheme = { viewModel.updateTheme(it) },
        onUpdateFontSize = { viewModel.updateFontSize(it) },
        onUpdateNotificationsEnabled = { viewModel.updateNotificationsEnabled(it) },
        onUpdateBackgroundMonitorEnabled = viewModel::updateBackgroundMonitorEnabled,
        onSetSettingsOpen = { viewModel.setSettingsOpen(it) },
        onSetAddWorkspaceOpen = { viewModel.setAddWorkspaceOpen(it) },
        onSetSidebarOpen = { viewModel.setSidebarOpen(it) },
        onRefreshAvailableWorkspaces = { viewModel.refreshAvailableWorkspaces() },
        onEnterCopyMode = { viewModel.enterCopyMode() },
        onExitCopyMode = { viewModel.exitCopyMode() },
        onPlaceStartCursor = { row, col -> viewModel.placeStartCursor(row, col) },
        onSelectionSingleTap = { row, col -> viewModel.onSelectionSingleTap(row, col) },
        onStartDraggingStartCursor = { row, col -> viewModel.startDraggingStartCursor(row, col) },
        onUpdateStartCursor = { row, col -> viewModel.updateStartCursor(row, col) },
        onFinalizeStartCursor = { viewModel.finalizeStartCursor() },
        onStartDraggingEndCursor = { row, col -> viewModel.startDraggingEndCursor(row, col) },
        onUpdateEndCursor = { row, col -> viewModel.updateEndCursor(row, col) },
        onFinalizeEndCursor = { viewModel.finalizeEndCursor() },
        onStartDirectSelection = { row, col -> viewModel.startDirectSelection(row, col) },
        onSelectRange = { startRow, startCol, endRow, endCol ->
            viewModel.selectRange(startRow, startCol, endRow, endCol)
        },
        onSelectVisible = { firstVisibleRow, visibleRowCount ->
            viewModel.selectVisible(firstVisibleRow, visibleRowCount)
        },
        onSelectAll = { viewModel.selectAll() },
        onExtractSelectedText = { viewModel.extractSelectedText() },
        modifier = modifier,
    )
}

/**
 * Stateless UI Container for Antigravity (agy) Android UI.
 */
@Composable
fun AgyAppContent(
    uiState: AgyUiState,
    onSelectWorkspace: (String) -> Unit,
    onCloseWorkspace: (String) -> Unit,
    onReconnectWorkspace: (String) -> Unit,
    onOpenWorkspace: (String) -> Unit,
    onSendInput: (String, String) -> Unit,
    onPaste: (String, String) -> Unit,
    onSendArrowKey: (String, com.johnan.terminal.core.ArrowDirection, Boolean) -> Unit,
    onResize: (String, Int, Int) -> Unit,
    onCellMeasured: (Int, Int) -> Unit = { _, _ -> },
    onExtractLastCommandOutput: (String) -> String? = { null },
    onUpdateServerUrl: (String) -> Unit,
    onUpdateHttpBasicCredentials: (String, String) -> Unit,
    onUpdateTheme: (ThemeOption) -> Unit,
    onUpdateFontSize: (Float) -> Unit,
    onUpdateNotificationsEnabled: (Boolean) -> Unit,
    onSetSettingsOpen: (Boolean) -> Unit,
    onSetAddWorkspaceOpen: (Boolean) -> Unit,
    onSetSidebarOpen: (Boolean) -> Unit,
    onRefreshAvailableWorkspaces: () -> Unit,
    activeTerminalStateFlow: StateFlow<TerminalScreenState?> = EmptyTerminalStateFlow,
    onUpdateConnectionSettings: (String, String, String) -> Unit = { u, usr, p ->
        onUpdateServerUrl(u)
        onUpdateHttpBasicCredentials(usr, p)
    },
    onUpdateBackgroundMonitorEnabled: (Boolean) -> Unit = {},
    onRestartWorkspace: (String) -> Unit = {},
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
    onSelectVisible: (Int, Int) -> Unit = { _, _ -> },
    onSelectAll: () -> Unit = {},
    onExtractSelectedText: () -> String? = { null },
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = uiState.selectionState.isCopyModeActive()) {
        onExitCopyMode()
    }

    val terminalScrollState = remember(uiState.activeWorkspaceId) { ScrollState(0) }
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val handleCopySelection: () -> Unit = {
        val text = onExtractSelectedText()
        if (!text.isNullOrEmpty() && copyToClipboard(context, "Terminal Selection", text, isSensitive = true)) {
            Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            onExitCopyMode()
        }
    }

    val handleEnterCopyMode: () -> Unit = {
        keyboardController?.hide()
        onEnterCopyMode()
    }

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .background(BackgroundDark)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        topBar = {
            if (uiState.selectionState.isCopyModeActive()) {
                CopyModeTopBar(
                    selectionState = uiState.selectionState,
                    onExitCopyMode = onExitCopyMode,
                    onSelectVisible = {
                        val termState = activeTerminalStateFlow.value
                        if (termState != null) {
                            val firstVisible =
                                calculateFirstVisibleRow(
                                    scrollValue = terminalScrollState.value,
                                    maxScrollValue = terminalScrollState.maxValue,
                                    totalRows = termState.scrollback.size + termState.rows.size,
                                    visibleRows = termState.terminalRows,
                                )
                            onSelectVisible(firstVisible, termState.terminalRows.coerceAtLeast(1))
                        }
                    },
                    onSelectAll = onSelectAll,
                    onCopySelection = handleCopySelection,
                )
            } else {
                WorkspaceTabBar(
                    workspaces = uiState.workspaces,
                    activeWorkspaceId = uiState.activeWorkspaceId,
                    onSelectWorkspace = onSelectWorkspace,
                    onCloseWorkspace = onCloseWorkspace,
                    onReconnectWorkspace = onReconnectWorkspace,
                    onAddWorkspaceClick = { onSetAddWorkspaceOpen(true) },
                    onToggleSidebar = { onSetSidebarOpen(!uiState.isSidebarOpen) },
                    onOpenSettings = { onSetSettingsOpen(true) },
                    onEnterCopyMode = handleEnterCopyMode,
                )
            }
        },
        containerColor = BackgroundDark,
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            // Main Terminal Area
            TerminalViewport(
                activeTab = uiState.activeWorkspace,
                activeTerminalStateFlow = activeTerminalStateFlow,
                settings = uiState.settings,
                onInput = { text ->
                    uiState.activeWorkspace?.id?.let { id ->
                        onSendInput(id, text)
                    }
                },
                onPaste = { text ->
                    uiState.activeWorkspace?.id?.let { id ->
                        onPaste(id, text)
                    }
                },
                onArrowKey = { direction, isShift ->
                    uiState.activeWorkspace?.id?.let { id ->
                        onSendArrowKey(id, direction, isShift)
                    }
                },
                onExtractLastCommandOutput = {
                    uiState.activeWorkspace?.id?.let(onExtractLastCommandOutput)
                },
                onResize = { cols, rows ->
                    uiState.activeWorkspace?.id?.let { id ->
                        onResize(id, cols, rows)
                    }
                },
                onCellMeasured = onCellMeasured,
                onOpenSettings = { onSetSettingsOpen(true) },
                onRestartSession = {
                    uiState.activeWorkspace?.id?.let(onRestartWorkspace)
                },
                onReconnect = {
                    uiState.activeWorkspace?.id?.let(onReconnectWorkspace)
                },
                selectionState = uiState.selectionState,
                scrollState = terminalScrollState,
                onEnterCopyMode = handleEnterCopyMode,
                onExitCopyMode = onExitCopyMode,
                onPlaceStartCursor = onPlaceStartCursor,
                onSelectionSingleTap = onSelectionSingleTap,
                onStartDraggingStartCursor = onStartDraggingStartCursor,
                onUpdateStartCursor = onUpdateStartCursor,
                onFinalizeStartCursor = onFinalizeStartCursor,
                onStartDraggingEndCursor = onStartDraggingEndCursor,
                onUpdateEndCursor = onUpdateEndCursor,
                onFinalizeEndCursor = onFinalizeEndCursor,
                onStartDirectSelection = onStartDirectSelection,
                onSelectRange = onSelectRange,
                onCopySelection = handleCopySelection,
                modifier = Modifier.fillMaxSize(),
            )

            // Sidebar Dimming Scrim
            if (uiState.isSidebarOpen) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.5f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSetSidebarOpen(false) },
                            ),
                )
            }

            // Slide-in Workspace Sidebar
            AnimatedVisibility(
                visible = uiState.isSidebarOpen,
                enter = slideInHorizontally(initialOffsetX = { -it }),
                exit = slideOutHorizontally(targetOffsetX = { -it }),
            ) {
                WorkspaceSidebar(
                    isOpen = true,
                    openTabs = uiState.workspaces,
                    activeWorkspaceId = uiState.activeWorkspaceId,
                    availableWorkspaces = uiState.availableWorkspaces,
                    isLoadingAvailable = uiState.isLoadingWorkspaces,
                    onSelectWorkspace = onSelectWorkspace,
                    onOpenWorkspace = onOpenWorkspace,
                    onCloseSidebar = { onSetSidebarOpen(false) },
                    onRefreshAvailable = onRefreshAvailableWorkspaces,
                    onAddWorkspaceClick = {
                        onSetSidebarOpen(false)
                        onSetAddWorkspaceOpen(true)
                    },
                    remoteSessions = uiState.remoteSessions,
                    onRestartWorkspace = onRestartWorkspace,
                )
            }
        }
    }

    // Settings Modal
    SettingsModal(
        isOpen = uiState.isSettingsOpen,
        settings = uiState.settings,
        onClose = { onSetSettingsOpen(false) },
        onServerUrlChange = onUpdateServerUrl,
        onHttpBasicAuthChange = onUpdateHttpBasicCredentials,
        onConnectionSettingsChange = onUpdateConnectionSettings,
        onThemeChange = onUpdateTheme,
        onFontSizeChange = onUpdateFontSize,
        onNotificationsToggle = onUpdateNotificationsEnabled,
        onBackgroundMonitorToggle = onUpdateBackgroundMonitorEnabled,
    )

    // Add Workspace Modal
    AddWorkspaceModal(
        isOpen = uiState.isAddWorkspaceOpen,
        availableWorkspaces = uiState.availableWorkspaces,
        isLoading = uiState.isLoadingWorkspaces,
        onClose = { onSetAddWorkspaceOpen(false) },
        onOpenWorkspace = onOpenWorkspace,
    )
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
fun AgyAppPreview() {
    AgyTheme {
        AgyAppContent(
            uiState =
                AgyUiState(
                    workspaces =
                        listOf(
                            WorkspaceTab(id = "default", name = "default", isDefault = true),
                        ),
                    activeWorkspaceId = "default",
                ),
            onSelectWorkspace = {},
            onCloseWorkspace = {},
            onReconnectWorkspace = {},
            onOpenWorkspace = {},
            onSendInput = { _, _ -> },
            onPaste = { _, _ -> },
            onSendArrowKey = { _, _, _ -> },
            onResize = { _, _, _ -> },
            onUpdateServerUrl = {},
            onUpdateHttpBasicCredentials = { _, _ -> },
            onUpdateTheme = {},
            onUpdateFontSize = {},
            onUpdateNotificationsEnabled = {},
            onSetSettingsOpen = {},
            onSetAddWorkspaceOpen = {},
            onSetSidebarOpen = {},
            onRefreshAvailableWorkspaces = {},
        )
    }
}
