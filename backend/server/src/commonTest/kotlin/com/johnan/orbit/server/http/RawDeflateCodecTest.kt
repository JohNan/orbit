package com.johnan.orbit.server.http

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RawDeflateCodecTest {
    @Test
    fun roundTripsEmptyInputAndHandlesEmptyInflateInput() {
        val compressed = RawDeflateCodec.deflateRaw(ByteArray(0))
        assertFalse(endsWithSyncTrailer(compressed))
        assertContentEquals(ByteArray(0), RawDeflateCodec.inflateRaw(compressed, 1024))
        assertContentEquals(ByteArray(0), RawDeflateCodec.inflateRaw(ByteArray(0), 1024))
        assertContentEquals(ByteArray(0), RawDeflateCodec.inflateRaw(byteArrayOf(0x00), 0))
    }

    @Test
    fun roundTripsSmallAndLargeMultiChunkPayloads() {
        val small = "hello orbit permessage-deflate".encodeToByteArray()
        val smallCompressed = RawDeflateCodec.deflateRaw(small)
        assertFalse(endsWithSyncTrailer(smallCompressed))
        assertContentEquals(small, RawDeflateCodec.inflateRaw(smallCompressed, 1024))

        val ansiLine = "\u001b[38;2;120;200;255m[orbit]\u001b[0m terminal line output 0123456789abcdef\r\n"
        val large = ansiLine.repeat(400).encodeToByteArray()
        assertTrue(large.size > 16 * 1024)

        val largeCompressed = RawDeflateCodec.deflateRaw(large)
        assertTrue(largeCompressed.size < large.size / 4)
        assertFalse(endsWithSyncTrailer(largeCompressed))

        val largeInflated = RawDeflateCodec.inflateRaw(largeCompressed, large.size)
        assertContentEquals(large, largeInflated)
    }

    @Test
    fun roundTripsIncompressibleBytesAcrossLevels() {
        val data = ByteArray(8192)
        var state = 0x12345678L
        for (i in data.indices) {
            state = (state * 1664525L + 1013904223L) and 0xFFFFFFFFL
            data[i] = ((state ushr 16) and 0xFFL).toByte()
        }

        for (level in listOf(-1, 0, 1, 6, 9, 99)) {
            val compressed = RawDeflateCodec.deflateRaw(data, level)
            val inflated = RawDeflateCodec.inflateRaw(compressed, data.size)
            assertContentEquals(data, inflated, "Failed round-trip at level=$level")
        }
    }

    @Test
    fun inflateEnforcesMaxOutputBytesAndRejectsCorruptPayloads() {
        val payload = "A".repeat(10_000).encodeToByteArray()
        val compressed = RawDeflateCodec.deflateRaw(payload)
        assertTrue(compressed.size < 200)

        assertFailsWith<IllegalStateException> {
            RawDeflateCodec.inflateRaw(compressed, 512)
        }
        assertFailsWith<IllegalStateException> {
            RawDeflateCodec.inflateRaw(compressed, payload.size - 1)
        }
        assertEquals(payload.size, RawDeflateCodec.inflateRaw(compressed, payload.size).size)

        assertFailsWith<IllegalArgumentException> {
            RawDeflateCodec.inflateRaw(compressed, -1)
        }

        assertFailsWith<IllegalStateException> {
            RawDeflateCodec.inflateRaw(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x7F, 0x12), 1024)
        }
    }

    private fun endsWithSyncTrailer(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[bytes.size - 4] == 0x00.toByte() &&
            bytes[bytes.size - 3] == 0x00.toByte() &&
            bytes[bytes.size - 2] == 0xFF.toByte() &&
            bytes[bytes.size - 1] == 0xFF.toByte()
}
