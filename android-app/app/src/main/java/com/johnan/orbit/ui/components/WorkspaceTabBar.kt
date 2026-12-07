package com.johnan.orbit.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.johnan.orbit.ui.AgentState
import com.johnan.orbit.ui.ConnectionStatus
import com.johnan.orbit.ui.WorkspaceTab
import com.johnan.orbit.ui.theme.AccentBlue
import com.johnan.orbit.ui.theme.AccentCyan
import com.johnan.orbit.ui.theme.AccentGreen
import com.johnan.orbit.ui.theme.AccentPurple
import com.johnan.orbit.ui.theme.BackgroundDark
import com.johnan.orbit.ui.theme.BorderDark
import com.johnan.orbit.ui.theme.StatusGreen
import com.johnan.orbit.ui.theme.StatusOrange
import com.johnan.orbit.ui.theme.StatusRed
import com.johnan.orbit.ui.theme.SurfaceDark
import com.johnan.orbit.ui.theme.SurfaceVariantDark
import com.johnan.orbit.ui.theme.TextPrimaryDark
import com.johnan.orbit.ui.theme.TextSecondaryDark
import com.johnan.terminal.core.SelectionState

/**
 * Single-row Top Tab Bar for workspace navigation.
 * Complies with mobile viewport rules: stays strictly on a single row.
 */
@Composable
fun WorkspaceTabBar(
    workspaces: List<WorkspaceTab>,
    activeWorkspaceId: String?,
    onSelectWorkspace: (String) -> Unit,
    onCloseWorkspace: (String) -> Unit,
    onReconnectWorkspace: (String) -> Unit,
    onAddWorkspaceClick: () -> Unit,
    onToggleSidebar: () -> Unit,
    onOpenSettings: () -> Unit,
    onEnterCopyMode: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .height(44.dp),
        color = SurfaceDark,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Sidebar Toggle Button (Hamburger)
            IconButton(
                onClick = onToggleSidebar,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Menu,
                    contentDescription = "Toggle Sidebar",
                    tint = TextSecondaryDark,
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            // Scrollable Tab List
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .horizontalScroll(scrollState),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                workspaces.forEach { tab ->
                    val isActive = tab.id == activeWorkspaceId
                    WorkspaceTabItem(
                        tab = tab,
                        isActive = isActive,
                        onSelect = { onSelectWorkspace(tab.id) },
                        onClose = { onCloseWorkspace(tab.id) },
                        onReconnect = { onReconnectWorkspace(tab.id) },
                    )
                }

                // Add Workspace '+' button
                IconButton(
                    onClick = onAddWorkspaceClick,
                    modifier =
                        Modifier
                            .size(32.dp)
                            .align(Alignment.CenterVertically),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Open Workspace",
                        tint = TextSecondaryDark,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(4.dp))

            if (activeWorkspaceId != null) {
                IconButton(
                    onClick = onEnterCopyMode,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy Mode",
                        tint = TextSecondaryDark,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Settings gear button
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Settings",
                    tint = TextSecondaryDark,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Pure helper mapping the active [SelectionState] phase to a short instructional prompt.
 */
fun selectionPhaseInstruction(selectionState: SelectionState): String =
    when (selectionState) {
        is SelectionState.CopyModeActive -> "Tap to set Start Point"
        is SelectionState.StartCursorPlaced -> "Tap to set End · Long-press to adjust Start"
        is SelectionState.StartCursorDragging -> "Adjusting Start Point…"
        is SelectionState.EndCursorDragging -> "Adjusting End Point…"
        is SelectionState.SelectionComplete -> "Refine End Point or Copy"
        SelectionState.None -> ""
    }

/**
 * Replacement top bar displayed during terminal Copy Mode.
 * Maintains exact 44.dp height to prevent terminal viewport resize / SIGWINCH.
 */
@Composable
fun CopyModeTopBar(
    selectionState: SelectionState,
    onExitCopyMode: () -> Unit,
    onSelectVisible: () -> Unit,
    onSelectAll: () -> Unit,
    onCopySelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .height(44.dp),
        color = SurfaceVariantDark,
        tonalElevation = 2.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onExitCopyMode,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Exit Copy Mode",
                        tint = TextPrimaryDark,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                ) {
                    Text(
                        text = "Selecting Text",
                        color = TextPrimaryDark,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = selectionPhaseInstruction(selectionState),
                        color = AccentBlue,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(
                    onClick = onSelectVisible,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.CropFree,
                        contentDescription = "Select Visible",
                        tint = TextPrimaryDark,
                        modifier = Modifier.size(18.dp),
                    )
                }

                IconButton(
                    onClick = onSelectAll,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.SelectAll,
                        contentDescription = "Select All",
                        tint = TextPrimaryDark,
                        modifier = Modifier.size(18.dp),
                    )
                }

                if (selectionState is SelectionState.SelectionComplete) {
                    IconButton(
                        onClick = onCopySelection,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy Selection",
                            tint = AccentGreen,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = AccentBlue,
            )
        }
    }
}

@Composable
private fun WorkspaceTabItem(
    tab: WorkspaceTab,
    isActive: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backgroundColor = if (isActive) BackgroundDark else SurfaceVariantDark
    val textColor = if (isActive) AccentBlue else TextPrimaryDark
    val borderModifier =
        if (isActive) {
            Modifier.border(
                width = 1.dp,
                color = BorderDark,
                shape = RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp),
            )
        } else {
            Modifier.border(
                width = 1.dp,
                color = Color.Transparent,
                shape = RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp),
            )
        }

    Row(
        modifier =
            modifier
                .height(38.dp)
                .widthIn(min = 100.dp, max = 220.dp)
                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                .background(backgroundColor)
                .then(borderModifier)
                .clickable(onClick = onSelect)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // Connection & live agent state indicator
        TabStatusIndicator(status = tab.status, agentState = tab.agentState)

        Spacer(modifier = Modifier.width(6.dp))

        // Tab Title (Workspace name)
        Text(
            text = tab.name,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        if (tab.status == ConnectionStatus.CONNECTED && tab.agentState != null && tab.agentState != AgentState.IDLE) {
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = tab.agentState.shortLabel,
                color = agentStateColor(tab.agentState),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }

        if (tab.hasAttention && !isActive && tab.agentState != AgentState.WAITING) {
            Spacer(modifier = Modifier.width(4.dp))
            AttentionDot()
        }

        Spacer(modifier = Modifier.width(4.dp))

        // Reconnect action or Close button
        if (tab.status == ConnectionStatus.FAILED || tab.status == ConnectionStatus.DISCONNECTED) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = "Reconnect",
                tint = StatusOrange,
                modifier =
                    Modifier
                        .size(16.dp)
                        .clickable(onClick = onReconnect),
            )
        } else {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Close Tab",
                tint = TextSecondaryDark,
                modifier =
                    Modifier
                        .size(14.dp)
                        .clickable(onClick = onClose),
            )
        }
    }
}

@Composable
fun AttentionDot(modifier: Modifier = Modifier) {
    val infiniteTransition = rememberInfiniteTransition(label = "attentionPulse")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1.0f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(500),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "attentionAlpha",
    )

    Box(
        modifier =
            modifier
                .size(8.dp)
                .alpha(alpha)
                .clip(CircleShape)
                .background(StatusOrange),
    )
}

@Composable
fun TabStatusIndicator(
    status: ConnectionStatus,
    agentState: AgentState?,
    modifier: Modifier = Modifier,
) {
    if (status != ConnectionStatus.CONNECTED || agentState == null) {
        ConnectionStatusDot(status = status, modifier = modifier)
        return
    }

    when (agentState) {
        AgentState.WORKING, AgentState.TOOL_USE -> {
            CircularProgressIndicator(
                modifier = modifier.size(10.dp),
                strokeWidth = 1.6.dp,
                color = AccentCyan,
            )
        }
        AgentState.THINKING, AgentState.REVIEWING -> {
            CircularProgressIndicator(
                modifier = modifier.size(10.dp),
                strokeWidth = 1.6.dp,
                color = AccentPurple,
            )
        }
        AgentState.STARTING -> {
            CircularProgressIndicator(
                modifier = modifier.size(10.dp),
                strokeWidth = 1.6.dp,
                color = StatusOrange,
            )
        }
        AgentState.WAITING -> {
            AttentionDot(modifier = modifier)
        }
        AgentState.ERROR -> {
            Box(
                modifier =
                    modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(StatusRed),
            )
        }
        AgentState.IDLE -> {
            Box(
                modifier =
                    modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(StatusGreen),
            )
        }
    }
}

fun agentStateColor(agentState: AgentState): Color =
    when (agentState) {
        AgentState.WORKING, AgentState.TOOL_USE -> AccentCyan
        AgentState.THINKING, AgentState.REVIEWING -> AccentPurple
        AgentState.WAITING, AgentState.STARTING -> StatusOrange
        AgentState.ERROR -> StatusRed
        AgentState.IDLE -> StatusGreen
    }

@Composable
fun ConnectionStatusDot(
    status: ConnectionStatus,
    modifier: Modifier = Modifier,
) {
    val isConnecting = status == ConnectionStatus.CONNECTING || status == ConnectionStatus.RECONNECTING
    val currentAlpha =
        if (isConnecting) {
            val infiniteTransition = rememberInfiniteTransition(label = "pulse")
            val alpha by infiniteTransition.animateFloat(
                initialValue = 0.4f,
                targetValue = 1.0f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(800),
                        repeatMode = RepeatMode.Reverse,
                    ),
                label = "pulseAlpha",
            )
            alpha
        } else {
            1.0f
        }

    val color =
        when (status) {
            ConnectionStatus.CONNECTED -> StatusGreen
            ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> StatusOrange
            ConnectionStatus.DISCONNECTED, ConnectionStatus.FAILED -> StatusRed
        }

    Box(
        modifier =
            modifier
                .size(7.dp)
                .alpha(currentAlpha)
                .clip(CircleShape)
                .background(color),
    )
}
