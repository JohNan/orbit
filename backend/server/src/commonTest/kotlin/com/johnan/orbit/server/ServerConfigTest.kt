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
            )

        val config = ServerConfig.fromEnv { key -> envMap[key] }

        assertEquals("super-secret-token", config.authToken)
        assertEquals("https://orbit.example.com, https://staging.example.com", config.corsOrigin)
        assertEquals(2_500, config.maxScrollback)
        assertEquals(64 * 1024 * 1024, config.maxImageMemoryBytes)
        assertEquals(2_097_152L, config.maxWsFrameBytes)
        assertFalse(config.wsCompressionEnabled)
        assertEquals(512 * 1024, config.deltaRingBufferBytes)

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
            )
        val zeroConfig = ServerConfig.fromEnv { key -> zeroBounds[key] }
        assertNull(zeroConfig.authToken)
        assertEquals("*", zeroConfig.corsOrigin)
        assertEquals(0, zeroConfig.maxScrollback)
        assertEquals(0, zeroConfig.maxImageMemoryBytes)
        assertEquals(0, zeroConfig.deltaRingBufferBytes)

        val maxBounds =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to ServerConfig.MAX_SCROLLBACK.toString(),
                "ORBIT_MAX_IMAGE_MB" to ServerConfig.MAX_IMAGE_MB.toString(),
                "ORBIT_DELTA_BUFFER_KB" to ServerConfig.MAX_DELTA_BUFFER_KB.toString(),
            )
        val maxConfig = ServerConfig.fromEnv { key -> maxBounds[key] }
        assertEquals(ServerConfig.MAX_SCROLLBACK, maxConfig.maxScrollback)
        assertEquals(ServerConfig.MAX_IMAGE_MB * 1024 * 1024, maxConfig.maxImageMemoryBytes)
        assertEquals(ServerConfig.MAX_DELTA_BUFFER_KB * 1024, maxConfig.deltaRingBufferBytes)

        val invalidValues =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to "-1",
                "ORBIT_MAX_IMAGE_MB" to "-5",
                "ORBIT_DELTA_BUFFER_KB" to "-1",
                "ORBIT_WS_COMPRESSION" to "maybe",
            )
        val invalidNegative = ServerConfig.fromEnv { key -> invalidValues[key] }
        assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, invalidNegative.maxScrollback)
        assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, invalidNegative.maxImageMemoryBytes)
        assertEquals(ServerConfig.DEFAULT_DELTA_RING_BUFFER_BYTES, invalidNegative.deltaRingBufferBytes)
        assertEquals(ServerConfig.DEFAULT_WS_COMPRESSION_ENABLED, invalidNegative.wsCompressionEnabled)

        val oversizedValues =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to (ServerConfig.MAX_SCROLLBACK + 1).toString(),
                "ORBIT_MAX_IMAGE_MB" to (ServerConfig.MAX_IMAGE_MB + 1).toString(),
                "ORBIT_MAX_WS_FRAME_BYTES" to "1024",
                "ORBIT_DELTA_BUFFER_KB" to (ServerConfig.MAX_DELTA_BUFFER_KB + 1).toString(),
            )
        val oversizedConfig = ServerConfig.fromEnv { key -> oversizedValues[key] }
        assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, oversizedConfig.maxScrollback)
        assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, oversizedConfig.maxImageMemoryBytes)
        assertEquals(ServerConfig.DEFAULT_MAX_WS_FRAME_BYTES, oversizedConfig.maxWsFrameBytes)
        assertEquals(ServerConfig.DEFAULT_DELTA_RING_BUFFER_BYTES, oversizedConfig.deltaRingBufferBytes)

        val nonNumericValues =
            mapOf(
                "ORBIT_MAX_SCROLLBACK" to "abc",
                "ORBIT_MAX_IMAGE_MB" to "999999999999",
                "ORBIT_DELTA_BUFFER_KB" to "not-a-number",
            )
        val nonNumericConfig = ServerConfig.fromEnv { key -> nonNumericValues[key] }
        assertEquals(ServerConfig.DEFAULT_MAX_SCROLLBACK, nonNumericConfig.maxScrollback)
        assertEquals(ServerConfig.DEFAULT_MAX_IMAGE_MEMORY_BYTES, nonNumericConfig.maxImageMemoryBytes)
        assertEquals(ServerConfig.DEFAULT_DELTA_RING_BUFFER_BYTES, nonNumericConfig.deltaRingBufferBytes)
    }

    @Test
    fun toStringRedactsSensitiveTokens() {
        val config =
            ServerConfig(
                authToken = "orbit-secret-token",
                ghTokenOrg = "gho_org_secret",
                ghTokenPersonal = "ghp_personal_secret",
                geminiApiKey = "gemini_api_secret",
            )
        val rendered = config.toString()

        assertFalse(rendered.contains("orbit-secret-token"))
        assertFalse(rendered.contains("gho_org_secret"))
        assertFalse(rendered.contains("ghp_personal_secret"))
        assertFalse(rendered.contains("gemini_api_secret"))
        assertTrue(rendered.contains("<redacted>"))
        assertTrue(rendered.contains("wsCompressionEnabled=true"))
        assertTrue(rendered.contains("deltaRingBufferBytes=262144"))
    }
}
