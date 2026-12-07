package com.johnan.orbit.server.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Frames sent from WebSocket clients following the ttyd subprotocol (`tty`).
 */
sealed interface ClientFrame {
    data class Handshake(
        val cols: Int,
        val rows: Int,
        val lastSeq: Long? = null,
        val sessionEpoch: String? = null,
        val cachedImages: Map<Int, String> = emptyMap(),
        val sync: Boolean = false,
    ) : ClientFrame

    data class Input(
        val data: ByteArray,
    ) : ClientFrame {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Input) return false
            return data.contentEquals(other.data)
        }

        override fun hashCode(): Int = data.contentHashCode()
    }

    data class Resize(
        val cols: Int,
        val rows: Int,
    ) : ClientFrame

    data object Pause : ClientFrame

    data class Resume(
        val lastSeq: Long? = null,
        val sessionEpoch: String? = null,
        val cachedImages: Map<Int, String> = emptyMap(),
    ) : ClientFrame
}

@Serializable
data class SyncMetaPayload(
    val epoch: String,
    val seq: Long,
    val mode: String,
    val images: Map<Int, String> = emptyMap(),
    val skippedImages: List<Int> = emptyList(),
)

@Serializable
private data class HandshakePayload(
    val columns: Int? = null,
    val rows: Int? = null,
    @SerialName("AuthToken")
    val authToken: String? = null,
    val lastSeq: Long? = null,
    val sessionEpoch: String? = null,
    val cachedImages: Map<String, String> = emptyMap(),
    val sync: Boolean = false,
)

@Serializable
private data class ResumePayload(
    val lastSeq: Long? = null,
    val sessionEpoch: String? = null,
    val cachedImages: Map<String, String> = emptyMap(),
)

/**
 * Codec for the `ttyd` WebSocket subprotocol (`0` output/input, `1` title/resize, `2` prefs/pause, `3` resume/sync-meta, `4` seq output).
 */
object TtyProtocol {
    const val SUBPROTOCOL = "tty"

    const val MIN_COLS = 10
    const val MAX_COLS = 500
    const val MIN_ROWS = 5
    const val MAX_ROWS = 200
    const val DEFAULT_COLS = 80
    const val DEFAULT_ROWS = 24

    const val CLIENT_INPUT: Byte = '0'.code.toByte()
    const val CLIENT_RESIZE: Byte = '1'.code.toByte()
    const val CLIENT_PAUSE: Byte = '2'.code.toByte()
    const val CLIENT_RESUME: Byte = '3'.code.toByte()

    const val SERVER_OUTPUT: Byte = '0'.code.toByte()
    const val SERVER_SET_WINDOW_TITLE: Byte = '1'.code.toByte()
    const val SERVER_SET_PREFERENCES: Byte = '2'.code.toByte()
    const val SERVER_SYNC_META: Byte = '3'.code.toByte()
    const val SERVER_OUTPUT_SEQ: Byte = '4'.code.toByte()
    const val MAX_CACHED_IMAGES = 256
    const val MAX_IMAGE_DIGEST_LENGTH = 64

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    private val syncMetaJson =
        Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            isLenient = true
        }

    fun clampCols(cols: Int): Int = cols.coerceIn(MIN_COLS, MAX_COLS)

    fun clampRows(rows: Int): Int = rows.coerceIn(MIN_ROWS, MAX_ROWS)

    /**
     * Decodes a raw client WebSocket frame payload into a [ClientFrame], or null if unrecognized.
     */
    fun decodeClientFrame(bytes: ByteArray): ClientFrame? {
        if (bytes.isEmpty()) return null
        return when (bytes[0]) {
            CLIENT_INPUT -> {
                val payload = if (bytes.size > 1) bytes.copyOfRange(1, bytes.size) else ByteArray(0)
                ClientFrame.Input(payload)
            }
            CLIENT_RESIZE -> {
                val text = if (bytes.size > 1) bytes.decodeToString(1, bytes.size) else ""
                val (cols, rows) = parseDimensions(text) ?: return null
                ClientFrame.Resize(cols, rows)
            }
            CLIENT_PAUSE -> ClientFrame.Pause
            CLIENT_RESUME -> {
                if (bytes.size == 1) {
                    ClientFrame.Resume()
                } else {
                    parseResume(bytes.decodeToString(1, bytes.size))
                }
            }
            '{'.code.toByte() -> {
                val raw = bytes.decodeToString()
                val normalized = if (raw.startsWith("{{")) raw.substring(1) else raw
                parseHandshake(normalized)
            }
            else -> null
        }
    }

    /**
     * Encodes terminal output bytes with the ttyd `0` command prefix.
     */
    fun encodeOutput(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray {
        val safeOffset = offset.coerceIn(0, data.size)
        val safeLen = length.coerceIn(0, (data.size - safeOffset).coerceAtLeast(0))
        val out = ByteArray(1 + safeLen)
        out[0] = SERVER_OUTPUT
        if (safeLen > 0) {
            data.copyInto(out, destinationOffset = 1, startIndex = safeOffset, endIndex = safeOffset + safeLen)
        }
        return out
    }

    /**
     * Encodes terminal output bytes with the `4` command prefix and an 8-byte big-endian sequence number.
     */
    fun encodeSequencedOutput(
        seq: Long,
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ByteArray {
        val safeOffset = offset.coerceIn(0, data.size)
        val safeLen = length.coerceIn(0, (data.size - safeOffset).coerceAtLeast(0))
        val out = ByteArray(9 + safeLen)
        out[0] = SERVER_OUTPUT_SEQ
        for (i in 0 until 8) {
            out[1 + i] = ((seq ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        if (safeLen > 0) {
            data.copyInto(out, destinationOffset = 9, startIndex = safeOffset, endIndex = safeOffset + safeLen)
        }
        return out
    }

    /**
     * Decodes a sequenced output frame (`4` + 8-byte big-endian seq + payload), or null if malformed.
     */
    fun decodeSequencedOutput(bytes: ByteArray): Pair<Long, ByteArray>? {
        if (bytes.size < 9 || bytes[0] != SERVER_OUTPUT_SEQ) return null
        var seq = 0L
        for (i in 0 until 8) {
            seq = (seq shl 8) or (bytes[1 + i].toLong() and 0xFFL)
        }
        return seq to bytes.copyOfRange(9, bytes.size)
    }

    /**
     * Encodes a window title update with the ttyd `1` command prefix.
     */
    fun encodeTitle(title: String): ByteArray = encodeTextCommand(SERVER_SET_WINDOW_TITLE, title)

    /**
     * Encodes client preferences JSON with the ttyd `2` command prefix.
     */
    fun encodePreferences(prefsJson: String): ByteArray = encodeTextCommand(SERVER_SET_PREFERENCES, prefsJson)

    /**
     * Encodes a [SyncMetaPayload] JSON frame with the `3` command prefix.
     */
    fun encodeSyncMeta(meta: SyncMetaPayload): ByteArray =
        encodeTextCommand(SERVER_SYNC_META, syncMetaJson.encodeToString(SyncMetaPayload.serializer(), meta))

    /**
     * Decodes a [SyncMetaPayload] frame prefixed with [SERVER_SYNC_META], or null if invalid.
     */
    fun decodeSyncMeta(bytes: ByteArray): SyncMetaPayload? {
        if (bytes.size <= 1 || bytes[0] != SERVER_SYNC_META) return null
        val text = bytes.decodeToString(1, bytes.size).trim()
        if (text.isEmpty()) return null
        return try {
            syncMetaJson.decodeFromString(SyncMetaPayload.serializer(), text)
        } catch (_: Throwable) {
            null
        }
    }

    private fun encodeTextCommand(
        cmd: Byte,
        text: String,
    ): ByteArray {
        val textBytes = text.encodeToByteArray()
        val out = ByteArray(1 + textBytes.size)
        out[0] = cmd
        textBytes.copyInto(out, destinationOffset = 1)
        return out
    }

    private fun parseDimensions(jsonText: String): Pair<Int, Int>? {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val payload = json.decodeFromString<HandshakePayload>(trimmed)
            val cols = clampCols(payload.columns ?: DEFAULT_COLS)
            val rows = clampRows(payload.rows ?: DEFAULT_ROWS)
            cols to rows
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseHandshake(jsonText: String): ClientFrame.Handshake {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return ClientFrame.Handshake(DEFAULT_COLS, DEFAULT_ROWS)
        return try {
            val payload = json.decodeFromString<HandshakePayload>(trimmed)
            ClientFrame.Handshake(
                cols = clampCols(payload.columns ?: DEFAULT_COLS),
                rows = clampRows(payload.rows ?: DEFAULT_ROWS),
                lastSeq = payload.lastSeq,
                sessionEpoch = payload.sessionEpoch?.trim()?.takeIf { it.isNotEmpty() },
                cachedImages = parseCachedImages(payload.cachedImages),
                sync = payload.sync,
            )
        } catch (_: Throwable) {
            ClientFrame.Handshake(DEFAULT_COLS, DEFAULT_ROWS)
        }
    }

    private fun parseResume(jsonText: String): ClientFrame.Resume {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return ClientFrame.Resume()
        return try {
            val payload = json.decodeFromString<ResumePayload>(trimmed)
            ClientFrame.Resume(
                lastSeq = payload.lastSeq,
                sessionEpoch = payload.sessionEpoch?.trim()?.takeIf { it.isNotEmpty() },
                cachedImages = parseCachedImages(payload.cachedImages),
            )
        } catch (_: Throwable) {
            ClientFrame.Resume()
        }
    }

    private fun parseCachedImages(raw: Map<String, String>): Map<Int, String> {
        if (raw.isEmpty()) return emptyMap()
        val out = LinkedHashMap<Int, String>(minOf(raw.size, MAX_CACHED_IMAGES))
        for ((key, value) in raw) {
            if (out.size >= MAX_CACHED_IMAGES) break
            val id = key.toIntOrNull()?.takeIf { it > 0 } ?: continue
            val digest = value.trim().takeIf { it.isNotEmpty() && it.length <= MAX_IMAGE_DIGEST_LENGTH } ?: continue
            out[id] = digest
        }
        return out
    }
}
