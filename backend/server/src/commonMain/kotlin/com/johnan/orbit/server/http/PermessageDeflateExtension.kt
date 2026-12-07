package com.johnan.orbit.server.http

import io.ktor.util.AttributeKey
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.WebSocketExtensionFactory
import io.ktor.websocket.WebSocketExtensionHeader
import kotlin.concurrent.Volatile

/**
 * Multiplatform RFC 7692 `permessage-deflate` WebSocket extension backed by [RawDeflateCodec].
 *
 * Uses `server_no_context_takeover` and `client_no_context_takeover` so each frame is compressed
 * and inflated independently without retaining LZ77 sliding-window state across messages.
 */
class PermessageDeflateExtension(
    private val config: Config,
) : WebSocketExtension<PermessageDeflateExtension.Config> {
    /**
     * Configuration for [PermessageDeflateExtension].
     */
    class Config {
        var compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL
        var minCompressBytes: Int = DEFAULT_MIN_COMPRESS_BYTES
        var maxInflatedBytes: Int = DEFAULT_MAX_INFLATED_BYTES
        var compressCondition: (Frame) -> Boolean = { frame ->
            shouldCompressFrame(frame, minCompressBytes)
        }
    }

    @Volatile
    private var negotiated: Boolean = false

    override val factory: WebSocketExtensionFactory<Config, PermessageDeflateExtension> = Companion

    override val protocols: List<WebSocketExtensionHeader> =
        listOf(
            WebSocketExtensionHeader(
                EXTENSION_NAME,
                listOf(PARAM_SERVER_NO_CONTEXT_TAKEOVER, PARAM_CLIENT_NO_CONTEXT_TAKEOVER),
            ),
        )

    override fun serverNegotiation(requestedProtocols: List<WebSocketExtensionHeader>): List<WebSocketExtensionHeader> {
        val matchingOffer = requestedProtocols.firstOrNull(::isValidOffer)
        negotiated = matchingOffer != null
        return if (negotiated) protocols else emptyList()
    }

    override fun clientNegotiation(negotiatedProtocols: List<WebSocketExtensionHeader>): Boolean {
        negotiated = negotiatedProtocols.any { it.name.equals(EXTENSION_NAME, ignoreCase = true) }
        return negotiated
    }

    override fun processOutgoingFrame(frame: Frame): Frame {
        if (!negotiated ||
            !frame.fin ||
            frame.frameType.controlFrame ||
            frame.rsv1 ||
            !config.compressCondition(frame)
        ) {
            return frame
        }
        val compressed = RawDeflateCodec.deflateRaw(frame.data, config.compressionLevel)
        if (compressed.size >= frame.data.size) {
            return frame
        }
        return Frame.byType(
            fin = true,
            frameType = frame.frameType,
            data = compressed,
            rsv1 = true,
            rsv2 = frame.rsv2,
            rsv3 = frame.rsv3,
        )
    }

    override fun processIncomingFrame(frame: Frame): Frame {
        if (!negotiated || !frame.rsv1 || frame.frameType.controlFrame) {
            return frame
        }
        val inflated = RawDeflateCodec.inflateRaw(frame.data, config.maxInflatedBytes)
        return Frame.byType(
            fin = frame.fin,
            frameType = frame.frameType,
            data = inflated,
            rsv1 = false,
            rsv2 = frame.rsv2,
            rsv3 = frame.rsv3,
        )
    }

    private fun isValidOffer(offer: WebSocketExtensionHeader): Boolean {
        if (!offer.name.equals(EXTENSION_NAME, ignoreCase = true)) {
            return false
        }
        val seen = HashSet<String>()
        for (rawParam in offer.parameters) {
            val eqIdx = rawParam.indexOf('=')
            val key =
                (if (eqIdx >= 0) rawParam.substring(0, eqIdx) else rawParam)
                    .trim()
                    .lowercase()
            if (key.isEmpty() || !seen.add(key)) {
                return false
            }
            val rawValue =
                if (eqIdx >= 0) {
                    rawParam
                        .substring(eqIdx + 1)
                        .trim()
                        .removeSurrounding("\"")
                } else {
                    null
                }
            when (key) {
                PARAM_SERVER_NO_CONTEXT_TAKEOVER,
                PARAM_CLIENT_NO_CONTEXT_TAKEOVER,
                -> if (rawValue != null) return false

                PARAM_SERVER_MAX_WINDOW_BITS -> if (rawValue != "15") return false

                PARAM_CLIENT_MAX_WINDOW_BITS -> {
                    if (rawValue != null) {
                        val bits = rawValue.toIntOrNull() ?: return false
                        if (bits !in 8..15) return false
                    }
                }

                else -> return false
            }
        }
        return true
    }

    companion object : WebSocketExtensionFactory<Config, PermessageDeflateExtension> {
        const val EXTENSION_NAME: String = "permessage-deflate"
        const val PARAM_SERVER_NO_CONTEXT_TAKEOVER: String = "server_no_context_takeover"
        const val PARAM_CLIENT_NO_CONTEXT_TAKEOVER: String = "client_no_context_takeover"
        const val PARAM_SERVER_MAX_WINDOW_BITS: String = "server_max_window_bits"
        const val PARAM_CLIENT_MAX_WINDOW_BITS: String = "client_max_window_bits"
        const val DEFAULT_COMPRESSION_LEVEL: Int = 6
        const val DEFAULT_MIN_COMPRESS_BYTES: Int = 128
        const val DEFAULT_MAX_INFLATED_BYTES: Int = 4 * 1024 * 1024

        override val key: AttributeKey<PermessageDeflateExtension> =
            AttributeKey("PermessageDeflate")
        override val rsv1: Boolean = true
        override val rsv2: Boolean = false
        override val rsv3: Boolean = false

        override fun install(config: Config.() -> Unit): PermessageDeflateExtension = PermessageDeflateExtension(Config().apply(config))
    }
}

/**
 * Fast O(1) prefix check detecting Kitty Graphics Protocol PNG upload payloads (`f=100`)
 * or chunked continuation frames (`m=1` / `m=0`), which are already compressed and should not
 * be re-compressed by `permessage-deflate`.
 */
internal fun isKittyPngUploadFrame(data: ByteArray): Boolean {
    if (data.isEmpty()) return false
    val start =
        when {
            data[0] == '0'.code.toByte() -> 1
            data[0] == '4'.code.toByte() && data.size > 12 -> 9
            else -> 0
        }
    if (data.size - start < 6) return false
    if (data[start] != 0x1B.toByte() ||
        data[start + 1] != '_'.code.toByte() ||
        data[start + 2] != 'G'.code.toByte()
    ) {
        return false
    }
    val headerStart = start + 3
    val limit = minOf(data.size, start + 96)
    var semiIndex = -1
    for (i in headerStart until limit) {
        if (data[i] == ';'.code.toByte()) {
            semiIndex = i
            break
        }
    }
    val headerEnd = if (semiIndex >= 0) semiIndex else limit
    if (headerEnd <= headerStart) return false
    val header = data.decodeToString(startIndex = headerStart, endIndex = headerEnd)
    val firstToken = header.substringBefore(',')
    if (firstToken == "m=1" || firstToken == "m=0") {
        return true
    }
    return header.split(',').any { it == "f=100" }
}

internal fun shouldCompressFrame(
    frame: Frame,
    minCompressBytes: Int,
): Boolean = frame.data.size >= minCompressBytes && !isKittyPngUploadFrame(frame.data)
