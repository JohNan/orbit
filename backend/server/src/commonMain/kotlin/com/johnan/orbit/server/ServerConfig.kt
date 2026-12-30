package com.johnan.orbit.server

/**
 * Controls per-workspace rootless Podman storage isolation.
 */
enum class PodmanIsolationMode {
    AUTO,
    ENABLED,
    DISABLED,
}

/**
 * Runtime configuration for Orbit Server loaded from environment variables or defaults.
 */
data class ServerConfig(
    val port: Int = 7681,
    val compatApiPort: Int = 7682,
    val host: String = "0.0.0.0",
    val workspaceRoot: String = "/workspace",
    val homeDir: String = "/home/ubuntu",
    val agyBinary: String = "/home/ubuntu/.local/bin/agy",
    val personaDir: String = "/opt/persona",
    val ghOrgName: String? = null,
    val ghTokenOrg: String? = null,
    val ghTokenPersonal: String? = null,
    val ghOrgTokens: Map<String, String> = emptyMap(),
    val geminiApiKey: String? = null,
    val maxLogPayloadBytes: Int = 64 * 1024,
    val orphanCleanupIntervalMs: Long = 60_000L,
    val maxWsFrameBytes: Long = DEFAULT_MAX_WS_FRAME_BYTES,
    val authToken: String? = null,
    val corsOrigin: String = DEFAULT_CORS_ORIGIN,
    val maxScrollback: Int = DEFAULT_MAX_SCROLLBACK,
    val maxImageMemoryBytes: Int = DEFAULT_MAX_IMAGE_MEMORY_BYTES,
    val wsCompressionEnabled: Boolean = DEFAULT_WS_COMPRESSION_ENABLED,
    val deltaRingBufferBytes: Int = DEFAULT_DELTA_RING_BUFFER_BYTES,
    val maxSessions: Int = DEFAULT_MAX_SESSIONS,
    val sessionIdleTimeoutMs: Long = DEFAULT_SESSION_IDLE_TIMEOUT_MS,
    val addDirs: List<String>? = null,
    val podmanIsolation: PodmanIsolationMode = PodmanIsolationMode.AUTO,
) {
    fun effectiveAddDirs(): List<String> = addDirs ?: listOf(DEFAULT_ADDONS_DIR, personaDir).filter { it.isNotBlank() }.distinct()

    fun gitHubAuthSummary(): String {
        val orgTokenTargets = if (ghOrgTokens.isEmpty()) "<unset>" else ghOrgTokens.keys.joinToString(",")
        return "Orbit GitHub auth config: org=${ghOrgName ?: "<unset>"}, " +
            "orgToken=${if (ghTokenOrg != null) "configured" else "unset"}, " +
            "orgTokens=$orgTokenTargets, " +
            "personalToken=${if (ghTokenPersonal != null) "configured" else "unset"}"
    }

    override fun toString(): String =
        "ServerConfig(port=$port, compatApiPort=$compatApiPort, host=$host, " +
            "workspaceRoot=$workspaceRoot, homeDir=$homeDir, agyBinary=$agyBinary, " +
            "personaDir=$personaDir, ghOrgName=$ghOrgName, " +
            "ghTokenOrg=${ghTokenOrg?.let { "<redacted>" }}, " +
            "ghTokenPersonal=${ghTokenPersonal?.let { "<redacted>" }}, " +
            "ghOrgTokens=${if (ghOrgTokens.isEmpty()) {
                "{}"
            } else {
                ghOrgTokens.keys.joinToString(
                    prefix = "{",
                    postfix = "}",
                ) { "$it=<redacted>" }
            }}, " +
            "geminiApiKey=${geminiApiKey?.let { "<redacted>" }}, " +
            "maxLogPayloadBytes=$maxLogPayloadBytes, orphanCleanupIntervalMs=$orphanCleanupIntervalMs, " +
            "maxWsFrameBytes=$maxWsFrameBytes, authToken=${authToken?.let { "<redacted>" }}, " +
            "corsOrigin=$corsOrigin, maxScrollback=$maxScrollback, maxImageMemoryBytes=$maxImageMemoryBytes, " +
            "wsCompressionEnabled=$wsCompressionEnabled, deltaRingBufferBytes=$deltaRingBufferBytes, " +
            "maxSessions=$maxSessions, sessionIdleTimeoutMs=$sessionIdleTimeoutMs, " +
            "addDirs=${effectiveAddDirs()}, podmanIsolation=$podmanIsolation)"

    companion object {
        const val DEFAULT_ADDONS_DIR: String = "/opt/orbit/addons"
        const val DEFAULT_MAX_WS_FRAME_BYTES: Long = 4L * 1024L * 1024L
        const val MIN_WS_FRAME_BYTES: Long = 64L * 1024L
        const val DEFAULT_CORS_ORIGIN: String = "*"
        const val DEFAULT_MAX_SCROLLBACK: Int = 1_000
        const val MIN_SCROLLBACK: Int = 0
        const val MAX_SCROLLBACK: Int = 100_000
        const val DEFAULT_MAX_IMAGE_MB: Int = 16
        const val MIN_IMAGE_MB: Int = 0
        const val MAX_IMAGE_MB: Int = 512
        const val DEFAULT_MAX_IMAGE_MEMORY_BYTES: Int = DEFAULT_MAX_IMAGE_MB * 1024 * 1024
        const val DEFAULT_WS_COMPRESSION_ENABLED: Boolean = true
        const val DEFAULT_DELTA_BUFFER_KB: Int = 256
        const val MIN_DELTA_BUFFER_KB: Int = 0
        const val MAX_DELTA_BUFFER_KB: Int = 4096
        const val DEFAULT_DELTA_RING_BUFFER_BYTES: Int = DEFAULT_DELTA_BUFFER_KB * 1024
        const val DEFAULT_MAX_SESSIONS: Int = 8
        const val MIN_MAX_SESSIONS: Int = 0
        const val MAX_SESSIONS_LIMIT: Int = 100
        const val DEFAULT_SESSION_IDLE_TIMEOUT_MIN: Int = 60
        const val MIN_SESSION_IDLE_TIMEOUT_MIN: Int = 0
        const val MAX_SESSION_IDLE_TIMEOUT_MIN: Int = 10_080
        const val DEFAULT_SESSION_IDLE_TIMEOUT_MS: Long = DEFAULT_SESSION_IDLE_TIMEOUT_MIN * 60_000L

        fun parseGhOrgTokens(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (entry in raw.split(',')) {
                val trimmed = entry.trim()
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx <= 0) continue
                val key = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (key.isEmpty() || value.isEmpty()) continue
                val existingKey = result.keys.firstOrNull { it.equals(key, ignoreCase = true) }
                if (existingKey != null) {
                    result.remove(existingKey)
                }
                result[key] = value
            }
            return result
        }

        fun fromEnv(env: (String) -> String? = ::getEnv): ServerConfig {
            val port =
                env("ORBIT_PORT")
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in 1..65535 }
                    ?: 7681
            val rawCompatPort = env("ORBIT_API_PORT")?.trim()?.toIntOrNull()
            val compatApiPort =
                when {
                    rawCompatPort == null -> 7682
                    rawCompatPort <= 0 -> 0
                    rawCompatPort <= 65535 -> rawCompatPort
                    else -> 7682
                }
            val host = env("ORBIT_HOST")?.trim()?.takeIf { it.isNotEmpty() } ?: "0.0.0.0"
            val workspaceRoot = env("ORBIT_WORKSPACE_DIR")?.trim()?.takeIf { it.isNotEmpty() } ?: "/workspace"
            val homeDir = env("HOME")?.trim()?.takeIf { it.isNotEmpty() } ?: "/home/ubuntu"
            val agyBinary = env("ORBIT_AGY_BIN")?.trim()?.takeIf { it.isNotEmpty() } ?: "/home/ubuntu/.local/bin/agy"
            val personaDir = env("ORBIT_PERSONA_DIR")?.trim()?.takeIf { it.isNotEmpty() } ?: "/opt/persona"
            val ghOrgName = env("GH_ORG_NAME")?.trim()?.takeIf { it.isNotEmpty() }
            val ghTokenOrg = env("GH_TOKEN_ORG")?.trim()?.takeIf { it.isNotEmpty() }
            val ghTokenPersonal = env("GH_TOKEN_PERSONAL")?.trim()?.takeIf { it.isNotEmpty() }
            val ghOrgTokens = parseGhOrgTokens(env("GH_ORG_TOKENS"))
            val geminiApiKey = env("GEMINI_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }
            val maxWsFrameBytes =
                env("ORBIT_MAX_WS_FRAME_BYTES")
                    ?.trim()
                    ?.toLongOrNull()
                    ?.takeIf { it >= MIN_WS_FRAME_BYTES }
                    ?: DEFAULT_MAX_WS_FRAME_BYTES
            val authToken = env("ORBIT_AUTH_TOKEN")?.trim()?.takeIf { it.isNotEmpty() }
            val corsOrigin = env("ORBIT_CORS_ORIGIN")?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CORS_ORIGIN
            val maxScrollback =
                env("ORBIT_MAX_SCROLLBACK")
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in MIN_SCROLLBACK..MAX_SCROLLBACK }
                    ?: DEFAULT_MAX_SCROLLBACK
            val maxImageMb =
                env("ORBIT_MAX_IMAGE_MB")
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in MIN_IMAGE_MB..MAX_IMAGE_MB }
                    ?: DEFAULT_MAX_IMAGE_MB
            val maxImageMemoryBytes = maxImageMb * 1024 * 1024
            val wsCompressionEnabled =
                when (env("ORBIT_WS_COMPRESSION")?.trim()?.lowercase()) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> DEFAULT_WS_COMPRESSION_ENABLED
                }
            val deltaBufferKb =
                env("ORBIT_DELTA_BUFFER_KB")
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in MIN_DELTA_BUFFER_KB..MAX_DELTA_BUFFER_KB }
                    ?: DEFAULT_DELTA_BUFFER_KB
            val deltaRingBufferBytes = deltaBufferKb * 1024
            val maxSessions =
                env("ORBIT_MAX_SESSIONS")
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in MIN_MAX_SESSIONS..MAX_SESSIONS_LIMIT }
                    ?: DEFAULT_MAX_SESSIONS
            val sessionIdleTimeoutMin =
                env("ORBIT_SESSION_IDLE_TIMEOUT_MIN")
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in MIN_SESSION_IDLE_TIMEOUT_MIN..MAX_SESSION_IDLE_TIMEOUT_MIN }
                    ?: DEFAULT_SESSION_IDLE_TIMEOUT_MIN
            val sessionIdleTimeoutMs = sessionIdleTimeoutMin * 60_000L
            val rawAddDirs = env("ORBIT_ADD_DIRS")
            val addDirs =
                rawAddDirs?.let { raw ->
                    raw
                        .split(':')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                }
            val podmanIsolation =
                when (env("ORBIT_PODMAN_ISOLATION")?.trim()?.lowercase()) {
                    "true", "1", "enabled" -> PodmanIsolationMode.ENABLED
                    "false", "0", "disabled" -> PodmanIsolationMode.DISABLED
                    else -> PodmanIsolationMode.AUTO
                }

            return ServerConfig(
                port = port,
                compatApiPort = compatApiPort,
                host = host,
                workspaceRoot = workspaceRoot,
                homeDir = homeDir,
                agyBinary = agyBinary,
                personaDir = personaDir,
                ghOrgName = ghOrgName,
                ghTokenOrg = ghTokenOrg,
                ghTokenPersonal = ghTokenPersonal,
                ghOrgTokens = ghOrgTokens,
                geminiApiKey = geminiApiKey,
                maxWsFrameBytes = maxWsFrameBytes,
                authToken = authToken,
                corsOrigin = corsOrigin,
                maxScrollback = maxScrollback,
                maxImageMemoryBytes = maxImageMemoryBytes,
                wsCompressionEnabled = wsCompressionEnabled,
                deltaRingBufferBytes = deltaRingBufferBytes,
                maxSessions = maxSessions,
                sessionIdleTimeoutMs = sessionIdleTimeoutMs,
                addDirs = addDirs,
                podmanIsolation = podmanIsolation,
            )
        }
    }
}
