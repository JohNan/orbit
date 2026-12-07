package com.johnan.orbit.server.session

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class OutputRingBufferTest {
    @Test
    fun appendAndReadAfterReturnsUpToDateOrMissedChunks() {
        val ring = OutputRingBuffer(maxBytes = 1024)
        assertEquals(DeltaReadResult.UpToDate, ring.readAfter(lastSeq = 0L, currentSeq = 0L))

        val src = "XXone-two-threeYY".encodeToByteArray()
        ring.append(seq = 1L, bytes = src, offset = 2, length = 4) // "one-"
        ring.append(seq = 2L, bytes = src, offset = 6, length = 4) // "two-"
        ring.append(seq = 3L, bytes = src, offset = 10, length = 5) // "three"
        ring.append(seq = 4L, bytes = ByteArray(0)) // empty ignored

        assertEquals(3, ring.chunkCount())
        assertEquals(13, ring.bufferedBytes())
        assertEquals(0L, ring.evictedThrough())

        // Defensive copy verification
        src.fill(0)

        assertEquals(DeltaReadResult.UpToDate, ring.readAfter(lastSeq = 3L, currentSeq = 3L))
        assertEquals(DeltaReadResult.Evicted, ring.readAfter(lastSeq = -1L, currentSeq = 3L))
        assertEquals(DeltaReadResult.Evicted, ring.readAfter(lastSeq = 4L, currentSeq = 3L))

        val all = assertIs<DeltaReadResult.Chunks>(ring.readAfter(lastSeq = 0L, currentSeq = 3L))
        assertEquals(listOf(1L, 2L, 3L), all.chunks.map { it.seq })
        assertContentEquals("one-".encodeToByteArray(), all.chunks[0].bytes)
        assertContentEquals("two-".encodeToByteArray(), all.chunks[1].bytes)
        assertContentEquals("three".encodeToByteArray(), all.chunks[2].bytes)

        val partial = assertIs<DeltaReadResult.Chunks>(ring.readAfter(lastSeq = 1L, currentSeq = 3L))
        assertEquals(listOf(2L, 3L), partial.chunks.map { it.seq })
    }

    @Test
    fun evictsOldestChunksWhenByteBudgetExceeded() {
        val ring = OutputRingBuffer(maxBytes = 10)
        ring.append(seq = 1L, bytes = "aaaa".encodeToByteArray())
        ring.append(seq = 2L, bytes = "bbbb".encodeToByteArray())
        ring.append(seq = 3L, bytes = "cccc".encodeToByteArray())

        // Chunk 1 evicted so totalBytes == 8 <= 10
        assertEquals(2, ring.chunkCount())
        assertEquals(8, ring.bufferedBytes())
        assertEquals(1L, ring.evictedThrough())

        assertEquals(DeltaReadResult.Evicted, ring.readAfter(lastSeq = 0L, currentSeq = 3L))
        val afterEvicted = assertIs<DeltaReadResult.Chunks>(ring.readAfter(lastSeq = 1L, currentSeq = 3L))
        assertEquals(listOf(2L, 3L), afterEvicted.chunks.map { it.seq })
    }

    @Test
    fun oversizedChunkAndZeroBudgetEvictEverythingThroughSeq() {
        val ring = OutputRingBuffer(maxBytes = 8)
        ring.append(seq = 1L, bytes = "abcd".encodeToByteArray())
        ring.append(seq = 2L, bytes = "123456789".encodeToByteArray())

        assertEquals(0, ring.chunkCount())
        assertEquals(0, ring.bufferedBytes())
        assertEquals(2L, ring.evictedThrough())
        assertEquals(DeltaReadResult.Evicted, ring.readAfter(lastSeq = 1L, currentSeq = 2L))
        assertEquals(DeltaReadResult.UpToDate, ring.readAfter(lastSeq = 2L, currentSeq = 2L))

        val disabled = OutputRingBuffer(maxBytes = 0)
        disabled.append(seq = 1L, bytes = "a".encodeToByteArray())
        assertEquals(0, disabled.chunkCount())
        assertEquals(1L, disabled.evictedThrough())
        assertEquals(DeltaReadResult.Evicted, disabled.readAfter(lastSeq = 0L, currentSeq = 1L))
    }

    @Test
    fun clearResetsBufferAndAdvancesEvictedBaseSeq() {
        val ring = OutputRingBuffer(maxBytes = 64)
        ring.append(seq = 1L, bytes = "hello".encodeToByteArray())
        ring.append(seq = 2L, bytes = "world".encodeToByteArray())

        ring.clear(newBaseSeq = 10L)
        assertEquals(0, ring.chunkCount())
        assertEquals(0, ring.bufferedBytes())
        assertEquals(10L, ring.evictedThrough())
        assertEquals(DeltaReadResult.UpToDate, ring.readAfter(lastSeq = 10L, currentSeq = 10L))
        assertEquals(DeltaReadResult.Evicted, ring.readAfter(lastSeq = 9L, currentSeq = 10L))

        ring.append(seq = 11L, bytes = "next".encodeToByteArray())
        val afterClear = assertIs<DeltaReadResult.Chunks>(ring.readAfter(lastSeq = 10L, currentSeq = 11L))
        assertEquals(1, afterClear.chunks.size)
        assertEquals(11L, afterClear.chunks[0].seq)
        assertContentEquals("next".encodeToByteArray(), afterClear.chunks[0].bytes)
    }
}
