package com.johnan.orbit.server.http

import kotlinx.serialization.Serializable

/**
 * Status snapshot for an active or exited workspace session.
 */
@Serializable
data class RemoteSessionStatus(
    val id: String,
    val running: Boolean,
    val pid: Int? = null,
    val cols: Int = 80,
    val rows: Int = 24,
    val attachedClients: Int = 0,
    val title: String? = null,
    val agentState: String? = null,
    val waitingConfirmation: Boolean = false,
    val unreadAttention: Boolean = false,
    val lastActivityEpochMs: Long = 0L,
    val cwd: String? = null,
    val exitCode: Int? = null,
)

@Serializable
data class WorkspacesResponse(
    val workspaces: List<String>,
    val sessions: List<RemoteSessionStatus> = emptyList(),
)

@Serializable
data class SessionsResponse(
    val sessions: List<RemoteSessionStatus>,
)

@Serializable
data class AgentStatusResponse(
    val agyAuth: Boolean,
)

@Serializable
data class OkResponse(
    val ok: Boolean = true,
    val id: String? = null,
)

@Serializable
data class HealthResponse(
    val ok: Boolean = true,
    val sessions: Int = 0,
)

@Serializable
data class ErrorResponse(
    val error: String,
)
