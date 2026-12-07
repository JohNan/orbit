package com.johnan.orbit.server.session

/**
 * A single sequenced raw PTY output chunk stored in [OutputRingBuffer].
 */
data class SequencedOutputChunk(
    val seq: Long,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SequencedOutputChunk) return false
        return seq == other.seq && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = seq.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

/**
 * Result of querying [OutputRingBuffer.readAfter] for missed PTY output chunks.
 */
sealed interface DeltaReadResult {
    data object UpToDate : DeltaReadResult

    data object Evicted : DeltaReadResult

    data class Chunks(
        val chunks: List<SequencedOutputChunk>,
    ) : DeltaReadResult
}

/**
 * Bounded byte-budget ring buffer of sequenced PTY output chunks for fast delta reconnects.
 */
class OutputRingBuffer(
    private val maxBytes: Int,
) {
    private val chunks = ArrayDeque<SequencedOutputChunk>()
    private var totalBytes: Int = 0
    private var evictedThroughSeq: Long = 0L

    fun bufferedBytes(): Int = totalBytes

    fun chunkCount(): Int = chunks.size

    fun evictedThrough(): Long = evictedThroughSeq

    fun append(
        seq: Long,
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
    ) {
        val safeOffset = offset.coerceIn(0, bytes.size)
        val safeLen = length.coerceIn(0, (bytes.size - safeOffset).coerceAtLeast(0))
        if (safeLen <= 0) return

        if (maxBytes <= 0 || safeLen > maxBytes) {
            chunks.clear()
            totalBytes = 0
            evictedThroughSeq = seq
            return
        }

        val slice = bytes.copyOfRange(safeOffset, safeOffset + safeLen)
        chunks.addLast(SequencedOutputChunk(seq, slice))
        totalBytes += safeLen
        while (totalBytes > maxBytes && chunks.isNotEmpty()) {
            val evicted = chunks.removeFirst()
            totalBytes -= evicted.bytes.size
            evictedThroughSeq = evicted.seq
        }
    }

    fun readAfter(
        lastSeq: Long,
        currentSeq: Long,
    ): DeltaReadResult {
        if (lastSeq == currentSeq) return DeltaReadResult.UpToDate
        if (lastSeq < 0L || lastSeq > currentSeq || lastSeq < evictedThroughSeq) {
            return DeltaReadResult.Evicted
        }
        val collected = chunks.filter { it.seq > lastSeq }
        if (collected.isEmpty()) return DeltaReadResult.Evicted
        return DeltaReadResult.Chunks(collected)
    }

    fun clear(newBaseSeq: Long) {
        chunks.clear()
        totalBytes = 0
        evictedThroughSeq = newBaseSeq
    }
}
