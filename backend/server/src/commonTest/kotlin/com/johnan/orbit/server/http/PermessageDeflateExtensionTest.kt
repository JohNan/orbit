package com.johnan.orbit.server.http

import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.FrameType
import io.ktor.websocket.WebSocketExtensionHeader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PermessageDeflateExtensionTest {
    @Test
    fun serverNegotiationValidatesParametersAndRespondsWithNoContextTakeover() {
        val ext = PermessageDeflateExtension.install {}

        val accepted =
            ext.serverNegotiation(
                listOf(
                    WebSocketExtensionHeader(
                        "permessage-deflate",
                        listOf("client_max_window_bits=12", "server_max_window_bits=15"),
                    ),
                ),
            )
        assertEquals(1, accepted.size)
        assertEquals("permessage-deflate", accepted.single().name)
        assertEquals(
            listOf("server_no_context_takeover", "client_no_context_takeover"),
            accepted.single().parameters,
        )

        val bareClientWindow =
            ext.serverNegotiation(
                listOf(
                    WebSocketExtensionHeader(
                        "Permessage-Deflate",
                        listOf("client_max_window_bits", "server_no_context_takeover", "client_no_context_takeover"),
                    ),
                ),
            )
        assertEquals(1, bareClientWindow.size)

        val invalidOffers =
            listOf(
                listOf(WebSocketExtensionHeader("other-ext", emptyList())),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("unknown_param=1"))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("server_max_window_bits=14"))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("server_max_window_bits"))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("client_max_window_bits=7"))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("client_max_window_bits="))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("client_max_window_bits=16"))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("client_max_window_bits=abc"))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("server_no_context_takeover=1"))),
                listOf(WebSocketExtensionHeader("permessage-deflate", listOf("client_no_context_takeover=1"))),
                listOf(
                    WebSocketExtensionHeader(
                        "permessage-deflate",
                        listOf("client_max_window_bits=10", "client_max_window_bits=12"),
                    ),
                ),
            )
        for (offer in invalidOffers) {
            assertEquals(emptyList(), ext.serverNegotiation(offer), "Expected offer $offer to be rejected")
        }

        val fallback =
            ext.serverNegotiation(
                listOf(
                    WebSocketExtensionHeader("permessage-deflate", listOf("server_max_window_bits=10")),
                    WebSocketExtensionHeader("permessage-deflate", listOf("client_max_window_bits=15")),
                ),
            )
        assertEquals(1, fallback.size)
    }

    @Test
    fun clientNegotiationReflectsServerResponse() {
        val ext = PermessageDeflateExtension.install {}
        assertFalse(ext.clientNegotiation(emptyList()))
        assertFalse(ext.clientNegotiation(listOf(WebSocketExtensionHeader("other-ext", emptyList()))))
        assertTrue(ext.clientNegotiation(listOf(WebSocketExtensionHeader("PerMessage-Deflate", emptyList()))))
    }

    @Test
    fun processOutgoingAndIncomingFramesHandleThresholdControlAndRoundTrip() {
        val ext =
            PermessageDeflateExtension.install {
                minCompressBytes = 64
                maxInflatedBytes = 8192
            }

        val compressible = "Orbit terminal frame payload line\r\n".repeat(20).encodeToByteArray()
        val rawFrame = Frame.Binary(fin = true, data = compressible)

        // Before negotiation, frames pass through untouched.
        val unnegotiated = ext.processOutgoingFrame(rawFrame)
        assertFalse(unnegotiated.rsv1)
        assertContentEquals(compressible, unnegotiated.data)

        assertTrue(ext.serverNegotiation(listOf(WebSocketExtensionHeader("permessage-deflate", emptyList()))).isNotEmpty())

        val compressed = ext.processOutgoingFrame(rawFrame)
        assertTrue(compressed.rsv1)
        assertTrue(compressed.data.size < compressible.size)

        val inflated = ext.processIncomingFrame(compressed)
        assertFalse(inflated.rsv1)
        assertEquals(rawFrame.frameType, inflated.frameType)
        assertContentEquals(compressible, inflated.data)

        // Small frame below minCompressBytes stays uncompressed.
        val smallFrame = Frame.Text(fin = true, data = "short".encodeToByteArray())
        val smallOut = ext.processOutgoingFrame(smallFrame)
        assertFalse(smallOut.rsv1)
        assertContentEquals(smallFrame.data, smallOut.data)

        // Control frames, non-FIN fragments, and already-compressed frames pass through untouched.
        val ping = Frame.Ping(ByteArray(100) { 0x41 })
        assertFalse(ext.processOutgoingFrame(ping).rsv1)
        val close = Frame.Close(CloseReason(CloseReason.Codes.NORMAL, "bye".repeat(30)))
        assertFalse(ext.processOutgoingFrame(close).rsv1)
        val fragment = Frame.Binary(fin = false, data = compressible)
        assertFalse(ext.processOutgoingFrame(fragment).rsv1)
        val alreadyCompressed =
            Frame.byType(
                fin = true,
                frameType = FrameType.BINARY,
                data = compressed.data,
                rsv1 = true,
                rsv2 = false,
                rsv3 = false,
            )
        assertContentEquals(compressed.data, ext.processOutgoingFrame(alreadyCompressed).data)

        // Incoming uncompressed or control frames pass through untouched.
        assertContentEquals(compressible, ext.processIncomingFrame(rawFrame).data)
        assertContentEquals(ping.data, ext.processIncomingFrame(ping).data)
    }

    @Test
    fun skipsCompressionForIncompressibleAndKittyPngUploadFrames() {
        val ext =
            PermessageDeflateExtension.install {
                minCompressBytes = 32
                maxInflatedBytes = 64 * 1024
            }
        ext.serverNegotiation(listOf(WebSocketExtensionHeader("permessage-deflate", emptyList())))

        // Incompressible pseudo-random bytes should not expand.
        val randomBytes = ByteArray(512)
        var state = 0xCAFEBABEL
        for (i in randomBytes.indices) {
            state = (state * 1664525L + 1013904223L) and 0xFFFFFFFFL
            randomBytes[i] = ((state ushr 16) and 0xFFL).toByte()
        }
        val randomOut = ext.processOutgoingFrame(Frame.Binary(fin = true, data = randomBytes))
        assertFalse(randomOut.rsv1)
        assertContentEquals(randomBytes, randomOut.data)

        // Kitty PNG upload with '0' ttyd prefix.
        val kittyZero = ("0\u001b_Ga=T,f=100,i=42,m=1;" + "A".repeat(256)).encodeToByteArray()
        assertTrue(isKittyPngUploadFrame(kittyZero))
        assertFalse(ext.processOutgoingFrame(Frame.Binary(fin = true, data = kittyZero)).rsv1)

        // Kitty PNG upload with '4' delta prefix + 8-byte header.
        val kittyFourPrefix = "412345678".encodeToByteArray()
        val kittyFourPayload = ("\u001b_Gf=100,a=T;" + "B".repeat(256)).encodeToByteArray()
        val kittyFour = kittyFourPrefix + kittyFourPayload
        assertTrue(isKittyPngUploadFrame(kittyFour))
        assertFalse(ext.processOutgoingFrame(Frame.Binary(fin = true, data = kittyFour)).rsv1)

        // Kitty continuation chunks (m=1 and m=0).
        val kittyChunk1 = ("\u001b_Gm=1;" + "C".repeat(256)).encodeToByteArray()
        val kittyChunk0 = ("\u001b_Gm=0;" + "D".repeat(256)).encodeToByteArray()
        assertTrue(isKittyPngUploadFrame(kittyChunk1))
        assertTrue(isKittyPngUploadFrame(kittyChunk0))
        assertFalse(ext.processOutgoingFrame(Frame.Binary(fin = true, data = kittyChunk1)).rsv1)
        assertFalse(ext.processOutgoingFrame(Frame.Binary(fin = true, data = kittyChunk0)).rsv1)

        // Uncompressed RGB Kitty frame (f=24) IS compressed.
        val kittyRgb = ("0\u001b_Ga=T,f=24,s=10,v=10;" + "A".repeat(256)).encodeToByteArray()
        assertFalse(isKittyPngUploadFrame(kittyRgb))
        assertTrue(ext.processOutgoingFrame(Frame.Binary(fin = true, data = kittyRgb)).rsv1)
    }

    @Test
    fun processIncomingFrameRejectsInflatedPayloadExceedingMaxInflatedBytes() {
        val sender = PermessageDeflateExtension.install { minCompressBytes = 16 }
        sender.serverNegotiation(listOf(WebSocketExtensionHeader("permessage-deflate", emptyList())))
        val receiver = PermessageDeflateExtension.install { maxInflatedBytes = 128 }
        receiver.clientNegotiation(listOf(WebSocketExtensionHeader("permessage-deflate", emptyList())))

        val largePayload = "Z".repeat(2048).encodeToByteArray()
        val compressed = sender.processOutgoingFrame(Frame.Binary(fin = true, data = largePayload))
        assertTrue(compressed.rsv1)

        assertFailsWith<IllegalStateException> {
            receiver.processIncomingFrame(compressed)
        }
    }

    @Test
    fun repeatedIdenticalFramesProduceIdenticalWireBytesWithNoContextTakeover() {
        val sender = PermessageDeflateExtension.install { minCompressBytes = 64 }
        sender.serverNegotiation(listOf(WebSocketExtensionHeader("permessage-deflate", emptyList())))
        val receiver = PermessageDeflateExtension.install { maxInflatedBytes = 64 * 1024 }
        receiver.clientNegotiation(listOf(WebSocketExtensionHeader("permessage-deflate", emptyList())))

        val payloadA = ("0\u001b[32morbit-terminal-frame-a\u001b[0m\r\n").repeat(30).encodeToByteArray()
        val payloadB = ("0\u001b[33morbit-terminal-frame-b\u001b[0m\r\n").repeat(30).encodeToByteArray()

        val baselineA = sender.processOutgoingFrame(Frame.Binary(fin = true, data = payloadA))
        assertTrue(baselineA.rsv1)

        repeat(50) {
            val outB = sender.processOutgoingFrame(Frame.Binary(fin = true, data = payloadB))
            assertTrue(outB.rsv1)
            assertContentEquals(payloadB, receiver.processIncomingFrame(outB).data)

            val outA = sender.processOutgoingFrame(Frame.Binary(fin = true, data = payloadA))
            assertTrue(outA.rsv1)
            assertContentEquals(baselineA.data, outA.data)
            assertContentEquals(payloadA, receiver.processIncomingFrame(outA).data)
        }
    }
}
