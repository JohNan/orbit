package com.johnan.orbit.hud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

object DebugCapture {
    private val compactJson = Json { encodeDefaults = false }

    fun maybeCapture(
        jsonObject: JsonObject,
        env: HudEnvironment,
    ) {
        val home = env.getEnv("HOME")?.takeIf { it.isNotBlank() } ?: "/tmp"
        val cacheDir = env.getEnv("AGY_CACHE_DIR")?.takeIf { it.isNotBlank() } ?: "$home/.cache/agy-statusline"
        val debugFile = env.getEnv("AGY_STATUSLINE_DEBUG_FILE")?.takeIf { it.isNotBlank() } ?: "$cacheDir/payloads.jsonl"
        val slashIdx = debugFile.lastIndexOf('/')
        val parentDir =
            when {
                slashIdx < 0 -> "."
                slashIdx == 0 -> "/"
                else -> debugFile.substring(0, slashIdx)
            }
        val debugFlag = env.getEnv("AGY_STATUSLINE_DEBUG_FLAG")?.takeIf { it.isNotBlank() } ?: "$parentDir/debug.on"

        if (env.getEnv("AGY_STATUSLINE_DEBUG") != "1" && !env.fileExists(debugFlag)) {
            return
        }

        runCatching {
            val ts = Iso8601Parser.formatUtcIso8601(env.currentEpochSeconds())
            val entry =
                buildJsonObject {
                    put("ts", JsonPrimitive(ts))
                    put("payload", jsonObject)
                }
            val line = compactJson.encodeToString(JsonObject.serializer(), entry)
            env.appendLine(debugFile, line)
        }
    }
}
