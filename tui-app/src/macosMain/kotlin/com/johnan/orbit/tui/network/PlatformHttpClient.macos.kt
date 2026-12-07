package com.johnan.orbit.tui.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.websocket.WebSockets

actual fun createPlatformHttpClient(pingIntervalMillis: Long): HttpClient =
    HttpClient(Darwin) {
        install(WebSockets) {
            this.pingIntervalMillis = pingIntervalMillis
        }
    }
