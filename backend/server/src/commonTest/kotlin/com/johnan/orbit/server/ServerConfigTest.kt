package com.johnan.orbit.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerConfigTest {
    @Test
    fun fromEnvUsesExpectedSecurityAndMemoryDefaults() {
        val config = ServerConfig.fromEnv { null }

        assertNull(config.authToken)
        assertEquals("*", config.corsOrigin)
        assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, config.maxScrollback)
        assertEquals(1_000, config.maxScrollback)
        assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, config.maxImageMemoryBytes)
        assertEquals(16 * 1024 * 1024, config.maxImageMemoryBytes)
        assertEquals(ServerConfig.DEFAULT_MAX_WS_FRAME_BYTES, config.maxWsFrameBytes)
        assertTrue(config.wsCompressionEnabled)
        assertEquals(ServerConfig.DEFAULT_DELTA_RING_BUFFER_BYTES, config.deltaRingBufferBytes)
        assertEquals(256 * 1024, config.deltaRingBufferBytes)
        assertEquals(ServerConfig.DEFAULT_MAX_SESSIONS, config.maxSessions)
        assertEquals(8, config.maxSessions)
        assertEquals(ServerConfig.DEFAULT_SESSION_IDLE_TIMEOUT_MS, config.sessionIdleTimeoutMs)
        assertEquals(3_600_000L, config.sessionIdleTimeoutMs)
    }

    @Test
    fun fromEnvParsesValidAuthCorsAndMemoryOverrides() {
        val envMap =
            mapOf(
                "ORBIT_AUTH_TOKEN" to "  super-secret-token  ",
                "ORBIT_CORS_ORIGIN" to " https://orbit.example.com, https://staging.example.com ",
                "ORBIT_MAX_SCROLLBACK" to "2500",
                "ORBIT_MAX_IMAGE_MB" to "64",
                "ORBIT_MAX_WS_FRAME_BYTES" to "2097152",
                "ORBIT_WS_COMPRESSION" to " false ",
                "ORBIT_DELTA_BUFFER_KB" to "512",
                "ORBIT_MAX_SESSIONS" to " 12 ",
                "ORBIT_SESSION_IDLE_TIMEOUT_MIN" to " 45 ",
            )

        val config = ServerConfig.fromEnv { key -> envMap[key] }

        assertEquals("super-secret-token", config.authToken)
        assertEquals("https://orbit.example.com, https://staging.example.com", config.corsOrigin)
        assertEquals(2_500, config.maxScrollback)
        assertEquals(64 * 1024 * 1024, config.maxImageMemoryBytes)
        assertEquals(2_097_152L, config.maxWsFrameBytes)
        assertFalse(config.wsCompressionEnabled)
        assertEquals(512 * 1024, config.deltaRingBufferBytes)
        assertEquals(12, config.maxSessions)
        assertEquals(45 * 60_000L, config.sessionIdleTimeoutMs)

        assertFalse(ServerConfig.fromEnv { if (it == "ORBIT_WS_COMPRESSION") "0" else null }.wsCompressionEnabled)
        assertTrue(ServerConfig.fromEnv { if (it == "ORBIT_WS_COMPRESSION") "1" else null }.wsCompressionEnabled)
        assertTrue(ServerConfig.fromEnv { if (it == "ORBIT_WS_COMPRESSION") "TRUE" else null }.wsCompressionEnabled)
    }

    @Test
    fun fromEnvEnforcesBoundsAndBlankFallbacks() {
        val zeroBounds =
            mapOf(
                "ORBIT_AUTH_TOKEN" to "   ",
                "ORBIT_CORS_ORIGIN" to "   ",
                "ORBIT_MAX_SCROLLBACK" to "0",
                "ORBIT_MAX_IMAGE_MB" to "0",
                "ORBIT_DELTA_BUFFER_KB" to "0",
                "ORBIT_MAX_SESSIONS" to "0",
                "ORBIT_SESSION_IDLE_TIMEOUT_MIN" to "0",
            )
        val zeroConfig = ServerConfig.fromEnv { key -> zeroBounds[key] }
        assertNull(zeroConfig.authToken)
        assertEquals("*", zeroConfig.corsOrigin)
        assertEquals(0, zeroConfig.maxScrollback)
        assertEquals(0, zeroConfig.maxImageMemoryBytes)
        assertEquals(0, zeroConfig.deltaRingBufferBytes)
        assertEquals(0, zeroConfig.maxSessions)
        assertEquals(0L, zeroConfig.sessionIdleTimeoutMs)

        val maxBounds =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to ServerConfig.MAX_SCROLLBACK.toString(),
                "ORBIT_MAX_IMAGE_MB" to ServerConfig.MAX_IMAGE_MB.toString(),
                "ORBIT_DELTA_BUFFER_KB" to ServerConfig.MAX_DELTA_BUFFER_KB.toString(),
                "ORBIT_MAX_SESSIONS" to ServerConfig.MAX_SESSIONS_LIMIT.toString(),
                "ORBIT_SESSION_IDLE_TIMEOUT_MIN" to ServerConfig.MAX_SESSION_IDLE_TIMEOUT_MIN.toString(),
            )
        val maxConfig = ServerConfig.fromEnv { key -> maxBounds[key] }
        assertEquals(ServerConfig.MAX_SCROLLBACK, maxConfig.maxScrollback)
        assertEquals(ServerConfig.MAX_IMAGE_MB * 1024 * 1024, maxConfig.maxImageMemoryBytes)
        assertEquals(ServerConfig.MAX_DELTA_BUFFER_KB * 1024, maxConfig.deltaRingBufferBytes)
        assertEquals(ServerConfig.MAX_SESSIONS_LIMIT, maxConfig.maxSessions)
        assertEquals(ServerConfig.MAX_SESSION_IDLE_TIMEOUT_MIN * 60_000L, maxConfig.sessionIdleTimeoutMs)

        val invalidValues =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to "-1",
                "ORBIT_MAX_IMAGE_MB" to "-5",
                "ORBIT_DELTA_BUFFER_KB" to "-1",
                "ORBIT_WS_COMPRESSION" to "maybe",
                "ORBIT_MAX_SESSIONS" to "-1",
                "ORBIT_SESSION_IDLE_TIMEOUT_MIN" to "-10",
            )
        val invalidNegative = ServerConfig.fromEnv { key -> invalidValues[key] }
        assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, invalidNegative.maxScrollback)
        assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, invalidNegative.maxImageMemoryBytes)
        assertEquals(ServerConfig.DEFAULT_DELTA_RING_BUFFER_BYTES, invalidNegative.deltaRingBufferBytes)
        assertEquals(ServerConfig.DEFAULT_WS_COMPRESSION_ENABLED, invalidNegative.wsCompressionEnabled)
        assertEquals(ServerConfig.DEFAULT_MAX_SESSIONS, invalidNegative.maxSessions)
        assertEquals(ServerConfig.DEFAULT_SESSION_IDLE_TIMEOUT_MS, invalidNegative.sessionIdleTimeoutMs)

        val oversizedValues =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to (ServerConfig.MAX_SCROLLBACK + 1).toString(),
                "ORBIT_MAX_IMAGE_MB" to (ServerConfig.MAX_IMAGE_MB + 1).toString(),
                "ORBIT_MAX_WS_FRAME_BYTES" to "1024",
                "ORBIT_DELTA_BUFFER_KB" to (ServerConfig.MAX_DELTA_BUFFER_KB + 1).toString(),
                "ORBIT_MAX_SESSIONS" to (ServerConfig.MAX_SESSIONS_LIMIT + 1).toString(),
                "ORBIT_SESSION_IDLE_TIMEOUT_MIN" to (ServerConfig.MAX_SESSION_IDLE_TIMEOUT_MIN + 1).toString(),
            )
        val oversizedConfig = ServerConfig.fromEnv { key -> oversizedValues[key] }
        assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, oversizedConfig.maxScrollback)
        assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, oversizedConfig.maxImageMemoryBytes)
        assertEquals(ServerConfig.DEFAULT_MAX_WS_FRAME_BYTES, oversizedConfig.maxWsFrameBytes)
        assertEquals(ServerConfig.DEFAULT_DELTA_RING_BUFFER_BYTES, oversizedConfig.deltaRingBufferBytes)
        assertEquals(ServerConfig.DEFAULT_MAX_SESSIONS, oversizedConfig.maxSessions)
        assertEquals(ServerConfig.DEFAULT_SESSION_IDLE_TIMEOUT_MS, oversizedConfig.sessionIdleTimeoutMs)

        val nonNumericValues =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to "abc",
                "ORBIT_MAX_IMAGE_MB" to "999999999999",
                "ORBIT_DELTA_BUFFER_KB" to "not-a-number",
                "ORBIT_MAX_SESSIONS" to "lots",
                "ORBIT_SESSION_IDLE_TIMEOUT_MIN" to "never",
            )
        val nonNumericConfig = ServerConfig.fromEnv { key -> nonNumericValues[key] }
        assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, nonNumericConfig.maxScrollback)
        assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, nonNumericConfig.maxImageMemoryBytes)
        assertEquals(ServerConfig.DEFAULT_DELTA_RING_BUFFER_BYTES, nonNumericConfig.deltaRingBufferBytes)
        assertEquals(ServerConfig.DEFAULT_MAX_SESSIONS, nonNumericConfig.maxSessions)
        assertEquals(ServerConfig.DEFAULT_SESSION_IDLE_TIMEOUT_MS, nonNumericConfig.sessionIdleTimeoutMs)
    }

    @Test
    fun toStringRedactsSensitiveTokens() {
        val config =
            ServerConfig(
                authToken = "orbit-secret-token",
                ghTokenOrg = "gho_org_secret",
                ghTokenPersonal = "ghp_personal_secret",
                ghOrgTokens =
                    mapOf(
                        "jn-apps" to "ghp_jn_apps_secret",
                        "acme/web" to "ghp_acme_web_secret",
                    ),
                geminiApiKey = "gemini_api_secret",
            )
        val rendered = config.toString()

        assertFalse(rendered.contains("orbit-secret-token"))
        assertFalse(rendered.contains("gho_org_secret"))
        assertFalse(rendered.contains("ghp_personal_secret"))
        assertFalse(rendered.contains("ghp_jn_apps_secret"))
        assertFalse(rendered.contains("ghp_acme_web_secret"))
        assertFalse(rendered.contains("gemini_api_secret"))
        assertTrue(rendered.contains("ghOrgTokens={jn-apps=<redacted>, acme/web=<redacted>}"))
        assertTrue(rendered.contains("<redacted>"))
        assertTrue(rendered.contains("wsCompressionEnabled=true"))
        assertTrue(rendered.contains("deltaRingBufferBytes=262144"))
        assertTrue(rendered.contains("maxSessions=8"))
        assertTrue(rendered.contains("sessionIdleTimeoutMs=3600000"))
    }

    @Test
    fun fromEnvParsesGhOrgTokensAndFormatsSummary() {
        val parsed =
            ServerConfig.fromEnv { key ->
                when (key) {
                    "GH_ORG_TOKENS" ->
                        " , invalid-no-eq , =missing-key , blank-val= , " +
                            "jn-apps= tok-1 , acme/repo = tok=with=eq , " +
                            "JN-Apps = tok-updated , second-org=tok-2 "
                    "GH_ORG_NAME" -> "LegacyOrg"
                    "GH_TOKEN_ORG" -> "legacy-org-secret"
                    "GH_TOKEN_PERSONAL" -> "personal-secret"
                    else -> null
                }
            }

        assertEquals(
            mapOf(
                "acme/repo" to "tok=with=eq",
                "JN-Apps" to "tok-updated",
                "second-org" to "tok-2",
            ),
            parsed.ghOrgTokens,
        )

        val summary = parsed.gitHubAuthSummary()
        assertEquals(
            "Orbit GitHub auth config: org=LegacyOrg, orgToken=configured, " +
                "orgTokens=acme/repo,JN-Apps,second-org, personalToken=configured",
            summary,
        )
        assertFalse(summary.contains("tok-updated"))
        assertFalse(summary.contains("tok=with=eq"))
        assertFalse(summary.contains("tok-2"))
        assertFalse(summary.contains("legacy-org-secret"))
        assertFalse(summary.contains("personal-secret"))

        val single = ServerConfig.fromEnv { if (it == "GH_ORG_TOKENS") "jn-apps=only-tok" else null }
        assertEquals(mapOf("jn-apps" to "only-tok"), single.ghOrgTokens)

        val empty = ServerConfig.fromEnv { null }
        assertEquals(emptyMap(), empty.ghOrgTokens)
        assertEquals(
            "Orbit GitHub auth config: org=<unset>, orgToken=unset, orgTokens=<unset>, personalToken=unset",
            empty.gitHubAuthSummary(),
        )
    }
}
