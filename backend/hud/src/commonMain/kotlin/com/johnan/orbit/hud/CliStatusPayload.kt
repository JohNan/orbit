package com.johnan.orbit.hud

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

@Serializable
data class CliStatusPayload(
    val cwd: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("conversation_title") val conversationTitle: String? = null,
    @SerialName("transcript_path") val transcriptPath: String? = null,
    val model: ModelInfo? = null,
    val workspace: WorkspaceInfo? = null,
    val version: String? = null,
    @SerialName("context_window") val contextWindow: ContextWindowInfo? = null,
    @SerialName("exceeds_200k_tokens") val exceeds200kTokens: Boolean? = null,
    val agent: AgentInfo? = null,
    val product: String? = null,
    val quota: Map<String, QuotaBucket?>? = null,
    @SerialName("agent_state") val agentState: String? = null,
    val vcs: VcsInfo? = null,
    @SerialName("cycle_mode") val cycleMode: String? = null,
    val sandbox: SandboxInfo? = null,
    val subagents: List<SubagentInfo?>? = null,
    @SerialName("artifact_count") val artifactCount: Double? = null,
    @SerialName("plan_tier") val planTier: String? = null,
    val email: String? = null,
    @SerialName("pending_input_count") val pendingInputCount: Double? = null,
    @SerialName("tool_confirmation_pending") val toolConfirmationPending: Boolean? = null,
    @SerialName("task_count") val taskCount: Double? = null,
    @SerialName("terminal_width") val terminalWidth: Double? = null,
    val vim: VimInfo? = null,
    val cost: CostInfo? = null,
)

@Serializable
data class ModelInfo(
    val id: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    val effort: String? = null,
)

@Serializable
data class WorkspaceInfo(
    @SerialName("current_dir") val currentDir: String? = null,
    @SerialName("project_dir") val projectDir: String? = null,
)

@Serializable
data class ContextWindowInfo(
    @SerialName("total_input_tokens") val totalInputTokens: Double? = null,
    @SerialName("total_output_tokens") val totalOutputTokens: Double? = null,
    @SerialName("context_window_size") val contextWindowSize: Double? = null,
    @SerialName("used_percentage") val usedPercentage: Double? = null,
    @SerialName("remaining_percentage") val remainingPercentage: Double? = null,
    @SerialName("current_usage") val currentUsage: CurrentUsageInfo? = null,
)

@Serializable
data class CurrentUsageInfo(
    @SerialName("input_tokens") val inputTokens: Double? = null,
    @SerialName("output_tokens") val outputTokens: Double? = null,
    @SerialName("cache_creation_input_tokens") val cacheCreationInputTokens: Double? = null,
    @SerialName("cache_read_input_tokens") val cacheReadInputTokens: Double? = null,
)

@Serializable
data class AgentInfo(
    val name: String? = null,
)

@Serializable
data class QuotaBucket(
    @SerialName("remaining_fraction") val remainingFraction: Double? = null,
    @SerialName("remaining_amount") val remainingAmount: Double? = null,
    @SerialName("reset_time") val resetTime: String? = null,
    @SerialName("reset_in_seconds") val resetInSeconds: Double? = null,
    val disabled: Boolean? = null,
)

@Serializable
data class VcsInfo(
    val type: String? = null,
    val branch: String? = null,
    val dirty: Boolean? = null,
)

@Serializable
data class SandboxInfo(
    val enabled: Boolean? = null,
)

@Serializable
data class SubagentInfo(
    val name: String? = null,
    val role: String? = null,
    val status: String? = null,
)

@Serializable
data class VimInfo(
    val mode: String? = null,
)

@Serializable
data class CostInfo(
    @SerialName("total_usd") val totalUsd: Double? = null,
    @SerialName("subagent_usd") val subagentUsd: Double? = null,
    val estimated: Boolean? = null,
)

object PayloadParser {
    val json: Json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            explicitNulls = false
        }

    fun parseElement(raw: String): JsonObject? {
        if (raw.isBlank()) return null
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    }

    fun decode(obj: JsonObject): CliStatusPayload? = runCatching { json.decodeFromJsonElement<CliStatusPayload>(obj) }.getOrNull()

    fun parse(raw: String): CliStatusPayload? = parseElement(raw)?.let(::decode)
}
