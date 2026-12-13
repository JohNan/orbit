package com.johnan.orbit.server.http

import java.util.concurrent.atomic.AtomicLong
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

actual object RawDeflateCodec {
    private val emptyBytes = ByteArray(0)

    private class DeflateHandle(
        val deflater: Deflater,
        var currentLevel: Int,
        var outBuf: ByteArray = ByteArray(DEFAULT_SCRATCH_CAPACITY),
    )

    private class InflateHandle(
        val inflater: Inflater,
        var outBuf: ByteArray = ByteArray(DEFAULT_SCRATCH_CAPACITY),
    )

    private val deflatePoolLock = Any()
    private val deflatePool = ArrayDeque<DeflateHandle>(MAX_POOL_SIZE)
    private val deflateInitCounter = AtomicLong(0L)

    private val inflatePoolLock = Any()
    private val inflatePool = ArrayDeque<InflateHandle>(MAX_POOL_SIZE)
    private val inflateInitCounter = AtomicLong(0L)

    actual fun deflateRaw(
        input: ByteArray,
        level: Int,
    ): ByteArray {
        val coercedLevel = level.coerceIn(0, 9)
        val pooled = synchronized(deflatePoolLock) { deflatePool.removeLastOrNull() }
        val handle = pooled ?: createDeflateHandle(coercedLevel)
        var healthy = false
        try {
            var levelChanged = false
            if (pooled != null) {
                handle.deflater.reset()
                if (handle.currentLevel != coercedLevel) {
                    handle.deflater.setLevel(coercedLevel)
                    handle.currentLevel = coercedLevel
                    levelChanged = true
                }
            }

            handle.deflater.setInput(input)
            var totalOut = 0
            var retriedParams = false
            while (true) {
                if (totalOut == handle.outBuf.size) {
                    val nextCapacity = maxOf(handle.outBuf.size * 2, totalOut + DEFAULT_SCRATCH_CAPACITY)
                    handle.outBuf = handle.outBuf.copyOf(nextCapacity)
                }
                val available = handle.outBuf.size - totalOut
                val n = handle.deflater.deflate(handle.outBuf, totalOut, available, Deflater.SYNC_FLUSH)
                totalOut += n
                if (n == 0 && totalOut == 0 && levelChanged && !retriedParams) {
                    retriedParams = true
                    continue
                }
                if (n < available && handle.deflater.needsInput()) {
                    break
                }
            }

            val finalLen = trailerStrippedLength(handle.outBuf, totalOut)
            val result = handle.outBuf.copyOfRange(0, finalLen)
            healthy = true
            return result
        } finally {
            releaseDeflateHandle(handle, healthy)
        }
    }

    actual fun inflateRaw(
        input: ByteArray,
        maxOutputBytes: Int,
    ): ByteArray {
        require(maxOutputBytes >= 0) { "maxOutputBytes must be >= 0" }
        if (input.isEmpty()) return ByteArray(0)

        val pooled = synchronized(inflatePoolLock) { inflatePool.removeLastOrNull() }
        val handle = pooled ?: createInflateHandle()
        var healthy = false
        try {
            if (pooled != null) {
                handle.inflater.reset()
            }

            val (afterInput, finishedAfterInput) = feedInflateSegment(handle, input, maxOutputBytes, 0)
            val totalOut =
                if (finishedAfterInput) {
                    afterInput
                } else {
                    val (afterTrailer, _) =
                        feedInflateSegment(handle, RFC7692_TRAILER, maxOutputBytes, afterInput)
                    afterTrailer
                }

            val result =
                if (totalOut == 0) {
                    ByteArray(0)
                } else {
                    handle.outBuf.copyOfRange(0, totalOut)
                }
            healthy = true
            return result
        } finally {
            releaseInflateHandle(handle, healthy)
        }
    }

    internal actual fun deflateInitCount(): Long = deflateInitCounter.get()

    internal actual fun inflateInitCount(): Long = inflateInitCounter.get()

    private fun createDeflateHandle(level: Int): DeflateHandle {
        val deflater = Deflater(level, true)
        deflateInitCounter.incrementAndGet()
        return DeflateHandle(deflater = deflater, currentLevel = level)
    }

    private fun createInflateHandle(): InflateHandle {
        val inflater = Inflater(true)
        inflateInitCounter.incrementAndGet()
        return InflateHandle(inflater = inflater)
    }

    private fun releaseDeflateHandle(
        handle: DeflateHandle,
        healthy: Boolean,
    ) {
        if (healthy) {
            handle.deflater.setInput(emptyBytes)
            handle.outBuf = trimScratchBuffer(handle.outBuf)
            val returned =
                synchronized(deflatePoolLock) {
                    if (deflatePool.size < MAX_POOL_SIZE) {
                        deflatePool.addLast(handle)
                        true
                    } else {
                        false
                    }
                }
            if (returned) return
        }
        handle.deflater.end()
    }

    private fun releaseInflateHandle(
        handle: InflateHandle,
        healthy: Boolean,
    ) {
        if (healthy) {
            handle.inflater.setInput(emptyBytes)
            handle.outBuf = trimScratchBuffer(handle.outBuf)
            val returned =
                synchronized(inflatePoolLock) {
                    if (inflatePool.size < MAX_POOL_SIZE) {
                        inflatePool.addLast(handle)
                        true
                    } else {
                        false
                    }
                }
            if (returned) return
        }
        handle.inflater.end()
    }

    private fun feedInflateSegment(
        handle: InflateHandle,
        segment: ByteArray,
        maxOutputBytes: Int,
        initialTotalOut: Int,
    ): Pair<Int, Boolean> {
        val inflater = handle.inflater
        inflater.setInput(segment)
        var totalOut = initialTotalOut
        val maxBufferCap = if (maxOutputBytes < Int.MAX_VALUE) maxOutputBytes + 1 else Int.MAX_VALUE

        while (true) {
            if (totalOut == handle.outBuf.size) {
                val grown = maxOf(handle.outBuf.size * 2, totalOut + DEFAULT_SCRATCH_CAPACITY)
                val capped = minOf(grown, maxBufferCap)
                handle.outBuf = handle.outBuf.copyOf(maxOf(capped, totalOut + 1))
            }
            val remainingAllowed = maxOutputBytes - totalOut
            val maxStep = if (remainingAllowed < Int.MAX_VALUE) remainingAllowed + 1 else Int.MAX_VALUE
            val available = minOf(handle.outBuf.size - totalOut, maxStep)

            val n =
                try {
                    inflater.inflate(handle.outBuf, totalOut, available)
                } catch (e: DataFormatException) {
                    throw IllegalStateException("Corrupt deflate payload", e)
                }
            if (n > 0) {
                if (n > remainingAllowed) {
                    throw IllegalStateException(
                        "Inflated payload exceeds maxOutputBytes ($maxOutputBytes)",
                    )
                }
                totalOut += n
            }
            if (n == 0) {
                if (inflater.finished()) {
                    return totalOut to true
                }
                if (inflater.needsInput()) {
                    return totalOut to false
                }
                if (inflater.needsDictionary()) {
                    throw IllegalStateException("Unexpected deflate dictionary requirement")
                }
            }
        }
    }
}
