package com.johnan.orbit.tui.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets

actual fun createPlatformHttpClient(pingIntervalMillis: Long): HttpClient =
    HttpClient(CIO) {
        install(WebSockets) {
            this.pingIntervalMillis = pingIntervalMillis
        }
    }
