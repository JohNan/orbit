package com.johnan.orbit.tui.network

import io.ktor.client.HttpClient

/**
 * Creates a platform-optimal Ktor [HttpClient] configured with WebSockets.
 * Uses native `Darwin` (`NSURLSession`) on macOS for TLS 1.3 and system Keychain support,
 * and `CIO` on JVM and Linux.
 */
expect fun createPlatformHttpClient(pingIntervalMillis: Long): HttpClient
