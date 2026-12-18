package com.johnan.orbit.server.http

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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

    @Test
    fun noContextTakeoverProducesIdenticalBytesAcrossRepeatedFrames() {
        val frameA = ("\u001b[32morbit-frame-alpha\u001b[0m payload=0123456789\r\n").repeat(60).encodeToByteArray()
        val frameB = ("\u001b[33morbit-frame-bravo\u001b[0m different=abcdefghij\r\n").repeat(60).encodeToByteArray()

        val firstA = RawDeflateCodec.deflateRaw(frameA, level = 6)
        val firstB = RawDeflateCodec.deflateRaw(frameB, level = 6)
        val secondA = RawDeflateCodec.deflateRaw(frameA, level = 6)
        val thirdA = RawDeflateCodec.deflateRaw(frameA, level = 6)

        assertContentEquals(firstA, secondA)
        assertContentEquals(firstA, thirdA)
        assertContentEquals(frameA, RawDeflateCodec.inflateRaw(firstA, frameA.size))
        assertContentEquals(frameB, RawDeflateCodec.inflateRaw(firstB, frameB.size))
        assertContentEquals(frameA, RawDeflateCodec.inflateRaw(secondA, frameA.size))
    }

    @Test
    fun levelSwitchingProducesValidOutputIncludingEmptyInput() {
        val payload = "terminal-level-switch-check-0123456789\r\n".repeat(120).encodeToByteArray()
        val levels = listOf(1, 9, 0, 6, 9, 1, -5, 42)
        var sizeAtLevel0 = 0
        var sizeAtLevel9 = 0

        for (level in levels) {
            val emptyCompressed = RawDeflateCodec.deflateRaw(ByteArray(0), level)
            assertFalse(endsWithSyncTrailer(emptyCompressed))
            assertContentEquals(ByteArray(0), RawDeflateCodec.inflateRaw(emptyCompressed, 64))

            val compressed = RawDeflateCodec.deflateRaw(payload, level)
            assertFalse(endsWithSyncTrailer(compressed))
            val inflated = RawDeflateCodec.inflateRaw(compressed, payload.size)
            assertContentEquals(payload, inflated, "Round-trip failed after switching to level=$level")

            if (level == 0) sizeAtLevel0 = compressed.size
            if (level == 9) sizeAtLevel9 = compressed.size
        }

        assertTrue(sizeAtLevel0 > sizeAtLevel9, "Expected level 0 ($sizeAtLevel0) > level 9 ($sizeAtLevel9)")
    }

    @Test
    fun reusesPooledZlibStreamsAcrossSequentialCalls() {
        val sample = "orbit pooled zlib reuse verification line\r\n".repeat(120).encodeToByteArray()
        // Warm up at least one pooled handle per direction.
        val warmCompressed = RawDeflateCodec.deflateRaw(sample, level = 6)
        assertContentEquals(sample, RawDeflateCodec.inflateRaw(warmCompressed, sample.size))

        val deflateBefore = RawDeflateCodec.deflateInitCount()
        val inflateBefore = RawDeflateCodec.inflateInitCount()

        for (i in 0 until 200) {
            val level = if (i % 2 == 0) 6 else 1
            val compressed = RawDeflateCodec.deflateRaw(sample, level = level)
            val inflated = RawDeflateCodec.inflateRaw(compressed, sample.size)
            assertContentEquals(sample, inflated)
        }

        val deflateDelta = RawDeflateCodec.deflateInitCount() - deflateBefore
        val inflateDelta = RawDeflateCodec.inflateInitCount() - inflateBefore
        assertEquals(0L, deflateDelta, "Expected zero new deflate stream initializations during sequential reuse")
        assertEquals(0L, inflateDelta, "Expected zero new inflate stream initializations during sequential reuse")
    }

    @Test
    fun concurrentDeflateAndInflateExceedingPoolCapacityRemainIsolated() {
        runBlocking {
            val workerCount = MAX_POOL_SIZE * 2
            val iterationsPerWorker = 40
            val jobs =
                List(workerCount) { workerId ->
                    async(Dispatchers.Default) {
                        val base = "worker=$workerId ansi=\u001b[36mchunk\u001b[0m ".repeat(80)
                        for (iter in 0 until iterationsPerWorker) {
                            val payload = "$base iter=$iter".encodeToByteArray()
                            val level = (workerId + iter) % 10
                            val compressed = RawDeflateCodec.deflateRaw(payload, level)
                            assertFalse(endsWithSyncTrailer(compressed))
                            val inflated = RawDeflateCodec.inflateRaw(compressed, payload.size)
                            assertContentEquals(payload, inflated)
                        }
                    }
                }
            jobs.awaitAll()
        }
    }

    @Test
    fun recoversCleanlyAfterCorruptInputAndMaxOutputBytesOverflow() {
        val validPayload = "recovery-check-valid-terminal-output\r\n".repeat(100).encodeToByteArray()
        val validCompressed = RawDeflateCodec.deflateRaw(validPayload)

        repeat(MAX_POOL_SIZE + 2) {
            assertFailsWith<IllegalStateException> {
                RawDeflateCodec.inflateRaw(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x7F, 0x12), 1024)
            }
            assertFailsWith<IllegalStateException> {
                RawDeflateCodec.inflateRaw(validCompressed, 64)
            }
        }

        repeat(20) {
            val compressed = RawDeflateCodec.deflateRaw(validPayload)
            val inflated = RawDeflateCodec.inflateRaw(compressed, validPayload.size)
            assertContentEquals(validPayload, inflated)
        }
    }

    @Test
    fun handlesOversizedPayloadsAboveRetainedScratchCap() {
        val oversized = "oversized-terminal-frame-line-0123456789abcdef\r\n".repeat(3000).encodeToByteArray()
        assertTrue(oversized.size > MAX_RETAINED_SCRATCH_BYTES * 2)

        val compressed = RawDeflateCodec.deflateRaw(oversized, level = 0)
        assertTrue(compressed.size > MAX_RETAINED_SCRATCH_BYTES)
        assertFalse(endsWithSyncTrailer(compressed))
        val inflated = RawDeflateCodec.inflateRaw(compressed, oversized.size)
        assertContentEquals(oversized, inflated)

        val normal = "normal-after-oversized\r\n".repeat(40).encodeToByteArray()
        val normalCompressed = RawDeflateCodec.deflateRaw(normal, level = 6)
        assertContentEquals(normal, RawDeflateCodec.inflateRaw(normalCompressed, normal.size))
    }

    private fun endsWithSyncTrailer(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[bytes.size - 4] == 0x00.toByte() &&
            bytes[bytes.size - 3] == 0x00.toByte() &&
            bytes[bytes.size - 2] == 0xFF.toByte() &&
            bytes[bytes.size - 1] == 0xFF.toByte()
}
