package com.johnan.orbit.ui

import android.content.Intent
import com.johnan.orbit.notification.SessionNotificationManager
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Pure JVM parser and sanitizer for Orbit workspace deep links and notification intents.
 */
object OrbitDeepLinkParser {
    private const val MAX_WORKSPACE_ID_LENGTH = 128

    /**
     * Trims and validates a workspace ID from a deep link or intent extra.
     * Rejects blank strings, dot segments, path separators, ASCII control chars,
     * and IDs longer than [MAX_WORKSPACE_ID_LENGTH] characters.
     */
    fun sanitizeWorkspaceId(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_WORKSPACE_ID_LENGTH) return null
        if (trimmed == "." || trimmed == "..") return null
        if (trimmed.contains('/') || trimmed.contains('\\')) return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return null
        return trimmed
    }

    /**
     * Extracts and sanitizes a workspace ID from an `orbit://`, `http://`, or `https://` URI string.
     */
    fun parseWorkspaceIdFromUri(rawUri: String?): String? {
        val trimmedUri = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI(trimmedUri) }.getOrNull() ?: return null
        val scheme = uri.scheme ?: return null
        val queryParams = parseQueryParams(uri.rawQuery)

        val candidate =
            when {
                scheme.equals("orbit", ignoreCase = true) -> {
                    queryParams["workspace"]?.takeIf { it.isNotBlank() }
                        ?: queryParams["id"]?.takeIf { it.isNotBlank() }
                        ?: if (uri.host.equals("workspace", ignoreCase = true)) {
                            uri.rawPath
                                ?.split('/')
                                ?.firstOrNull { it.isNotBlank() }
                                ?.let(::decodePathSegment)
                        } else if (!uri.host.isNullOrBlank() && !uri.host.equals("open", ignoreCase = true)) {
                            uri.host
                        } else {
                            null
                        }
                }
                scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true) -> {
                    queryParams["workspace"]
                }
                else -> null
            }

        return sanitizeWorkspaceId(candidate)
    }

    /**
     * Extracts the target workspace ID from an [Intent], preferring the notification extra
     * over the deep-link data URI.
     */
    fun parseWorkspaceId(intent: Intent?): String? {
        val extraId = sanitizeWorkspaceId(intent?.getStringExtra(SessionNotificationManager.EXTRA_WORKSPACE_ID))
        return extraId ?: parseWorkspaceIdFromUri(intent?.dataString)
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIndex = pair.indexOf('=')
            val rawKey = if (eqIndex >= 0) pair.substring(0, eqIndex) else pair
            val rawValue = if (eqIndex >= 0) pair.substring(eqIndex + 1) else ""
            val key = decodeQueryComponent(rawKey) ?: continue
            if (!result.containsKey(key)) {
                result[key] = decodeQueryComponent(rawValue) ?: ""
            }
        }
        return result
    }

    private fun decodeQueryComponent(raw: String): String? =
        runCatching {
            URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
        }.getOrNull()

    private fun decodePathSegment(raw: String): String? =
        runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrNull()
}
