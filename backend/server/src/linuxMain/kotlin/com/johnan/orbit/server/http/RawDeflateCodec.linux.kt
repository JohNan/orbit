package com.johnan.orbit.server.http

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.memset
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.Z_SYNC_FLUSH
import platform.zlib.deflate
import platform.zlib.deflateBound
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2_
import platform.zlib.deflateParams
import platform.zlib.deflateReset
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.inflateReset
import platform.zlib.z_stream
import platform.zlib.zlibVersion
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
actual object RawDeflateCodec {
    private class PosixMutex {
        private val mutex = nativeHeap.alloc<pthread_mutex_t>()

        init {
            val rc = pthread_mutex_init(mutex.ptr, null)
            check(rc == 0) { "pthread_mutex_init failed with code $rc" }
        }

        inline fun <T> withLock(block: () -> T): T {
            val lockRc = pthread_mutex_lock(mutex.ptr)
            check(lockRc == 0) { "pthread_mutex_lock failed with code $lockRc" }
            return try {
                block()
            } finally {
                pthread_mutex_unlock(mutex.ptr)
            }
        }
    }

    private class DeflateHandle(
        val strm: z_stream,
        var currentLevel: Int,
        var outBuf: ByteArray = ByteArray(DEFAULT_SCRATCH_CAPACITY),
    ) {
        fun clearPointers() {
            strm.next_in = null
            strm.avail_in = 0u
            strm.next_out = null
            strm.avail_out = 0u
        }

        fun destroy() {
            deflateEnd(strm.ptr)
            nativeHeap.free(strm)
        }
    }

    private class InflateHandle(
        val strm: z_stream,
        var outBuf: ByteArray = ByteArray(DEFAULT_SCRATCH_CAPACITY),
    ) {
        fun clearPointers() {
            strm.next_in = null
            strm.avail_in = 0u
            strm.next_out = null
            strm.avail_out = 0u
        }

        fun destroy() {
            inflateEnd(strm.ptr)
            nativeHeap.free(strm)
        }
    }

    private val deflatePoolMutex = PosixMutex()
    private val deflatePool = ArrayDeque<DeflateHandle>(MAX_POOL_SIZE)
    private val deflateInitCounter = AtomicLong(0L)

    private val inflatePoolMutex = PosixMutex()
    private val inflatePool = ArrayDeque<InflateHandle>(MAX_POOL_SIZE)
    private val inflateInitCounter = AtomicLong(0L)

    actual fun deflateRaw(
        input: ByteArray,
        level: Int,
    ): ByteArray {
        val coercedLevel = level.coerceIn(0, 9)
        val pooled = deflatePoolMutex.withLock { deflatePool.removeLastOrNull() }
        val handle = pooled ?: createDeflateHandle(coercedLevel)
        var healthy = false
        try {
            if (pooled != null) {
                val resetRc = deflateReset(handle.strm.ptr)
                check(resetRc == Z_OK) { "zlib deflateReset failed with code $resetRc" }
                if (handle.currentLevel != coercedLevel) {
                    val paramsRc = deflateParams(handle.strm.ptr, coercedLevel, Z_DEFAULT_STRATEGY)
                    check(paramsRc == Z_OK) { "zlib deflateParams failed with code $paramsRc" }
                    handle.currentLevel = coercedLevel
                }
            }

            val bound = deflateBound(handle.strm.ptr, input.size.convert())
            val neededCapacity = minOf(bound + 16uL, Int.MAX_VALUE.toULong()).toInt()
            if (handle.outBuf.size < neededCapacity) {
                handle.outBuf = ByteArray(neededCapacity)
            }

            val totalOut =
                if (input.isEmpty()) {
                    handle.strm.next_in = null
                    handle.strm.avail_in = 0u
                    runDeflateLoop(handle)
                } else {
                    input.usePinned { inPin ->
                        handle.strm.next_in = inPin.addressOf(0).reinterpret()
                        handle.strm.avail_in = input.size.convert()
                        runDeflateLoop(handle)
                    }
                }

            val finalLen = trailerStrippedLength(handle.outBuf, totalOut)
            val result = handle.outBuf.copyOfRange(0, finalLen)
            healthy = true
            return result
        } finally {
            handle.clearPointers()
            releaseDeflateHandle(handle, healthy)
        }
    }

    actual fun inflateRaw(
        input: ByteArray,
        maxOutputBytes: Int,
    ): ByteArray {
        require(maxOutputBytes >= 0) { "maxOutputBytes must be >= 0" }
        if (input.isEmpty()) return ByteArray(0)

        val pooled = inflatePoolMutex.withLock { inflatePool.removeLastOrNull() }
        val handle = pooled ?: createInflateHandle()
        var healthy = false
        try {
            if (pooled != null) {
                val resetRc = inflateReset(handle.strm.ptr)
                check(resetRc == Z_OK) { "zlib inflateReset failed with code $resetRc" }
            }

            val (afterInput, endedAfterInput) = feedInflateSegment(handle, input, maxOutputBytes, 0)
            val totalOut =
                if (endedAfterInput) {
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
            handle.clearPointers()
            releaseInflateHandle(handle, healthy)
        }
    }

    internal actual fun deflateInitCount(): Long = deflateInitCounter.load()

    internal actual fun inflateInitCount(): Long = inflateInitCounter.load()

    private fun createDeflateHandle(level: Int): DeflateHandle {
        val strm = nativeHeap.alloc<z_stream>()
        memset(strm.ptr, 0, sizeOf<z_stream>().convert())
        val initRc =
            deflateInit2_(
                strm.ptr,
                level,
                Z_DEFLATED,
                -15,
                8,
                Z_DEFAULT_STRATEGY,
                zlibVersion()?.toKString(),
                sizeOf<z_stream>().toInt(),
            )
        if (initRc != Z_OK) {
            nativeHeap.free(strm)
            throw IllegalStateException("zlib deflateInit2 failed with code $initRc")
        }
        deflateInitCounter.addAndFetch(1L)
        return DeflateHandle(strm = strm, currentLevel = level)
    }

    private fun createInflateHandle(): InflateHandle {
        val strm = nativeHeap.alloc<z_stream>()
        memset(strm.ptr, 0, sizeOf<z_stream>().convert())
        val initRc =
            inflateInit2_(
                strm.ptr,
                -15,
                zlibVersion()?.toKString(),
                sizeOf<z_stream>().toInt(),
            )
        if (initRc != Z_OK) {
            nativeHeap.free(strm)
            throw IllegalStateException("zlib inflateInit2 failed with code $initRc")
        }
        inflateInitCounter.addAndFetch(1L)
        return InflateHandle(strm = strm)
    }

    private fun releaseDeflateHandle(
        handle: DeflateHandle,
        healthy: Boolean,
    ) {
        if (healthy) {
            handle.outBuf = trimScratchBuffer(handle.outBuf)
            val returned =
                deflatePoolMutex.withLock {
                    if (deflatePool.size < MAX_POOL_SIZE) {
                        deflatePool.addLast(handle)
                        true
                    } else {
                        false
                    }
                }
            if (returned) return
        }
        handle.destroy()
    }

    private fun releaseInflateHandle(
        handle: InflateHandle,
        healthy: Boolean,
    ) {
        if (healthy) {
            handle.outBuf = trimScratchBuffer(handle.outBuf)
            val returned =
                inflatePoolMutex.withLock {
                    if (inflatePool.size < MAX_POOL_SIZE) {
                        inflatePool.addLast(handle)
                        true
                    } else {
                        false
                    }
                }
            if (returned) return
        }
        handle.destroy()
    }

    private fun runDeflateLoop(handle: DeflateHandle): Int {
        val strm = handle.strm
        var totalOut = 0
        while (true) {
            if (totalOut == handle.outBuf.size) {
                val nextCapacity = maxOf(handle.outBuf.size * 2, totalOut + DEFAULT_SCRATCH_CAPACITY)
                handle.outBuf = handle.outBuf.copyOf(nextCapacity)
            }
            val available = handle.outBuf.size - totalOut
            val rc =
                handle.outBuf.usePinned { outPin ->
                    strm.next_out = outPin.addressOf(totalOut).reinterpret()
                    strm.avail_out = available.convert()
                    deflate(strm.ptr, Z_SYNC_FLUSH)
                }
            check(rc == Z_OK || rc == Z_BUF_ERROR) {
                "zlib deflate failed with code $rc"
            }
            val produced = available - strm.avail_out.toInt()
            totalOut += produced
            if (strm.avail_out > 0u && strm.avail_in == 0u) {
                return totalOut
            }
        }
    }

    private fun feedInflateSegment(
        handle: InflateHandle,
        segment: ByteArray,
        maxOutputBytes: Int,
        initialTotalOut: Int,
    ): Pair<Int, Boolean> {
        val strm = handle.strm
        var totalOut = initialTotalOut
        val maxBufferCap = if (maxOutputBytes < Int.MAX_VALUE) maxOutputBytes + 1 else Int.MAX_VALUE

        return segment.usePinned { inPin ->
            strm.next_in = inPin.addressOf(0).reinterpret()
            strm.avail_in = segment.size.convert()
            while (true) {
                if (totalOut == handle.outBuf.size) {
                    val grown = maxOf(handle.outBuf.size * 2, totalOut + DEFAULT_SCRATCH_CAPACITY)
                    val capped = minOf(grown, maxBufferCap)
                    handle.outBuf = handle.outBuf.copyOf(maxOf(capped, totalOut + 1))
                }
                val remainingAllowed = maxOutputBytes - totalOut
                val maxStep = if (remainingAllowed < Int.MAX_VALUE) remainingAllowed + 1 else Int.MAX_VALUE
                val chunkCap = minOf(handle.outBuf.size - totalOut, maxStep)

                val rc =
                    handle.outBuf.usePinned { outPin ->
                        strm.next_out = outPin.addressOf(totalOut).reinterpret()
                        strm.avail_out = chunkCap.convert()
                        inflate(strm.ptr, Z_SYNC_FLUSH)
                    }
                val produced = chunkCap - strm.avail_out.toInt()
                if (produced > 0) {
                    check(produced <= remainingAllowed) {
                        "Inflated payload exceeds maxOutputBytes ($maxOutputBytes)"
                    }
                    totalOut += produced
                }
                when {
                    rc == Z_STREAM_END -> return@usePinned totalOut to true
                    rc == Z_OK -> if (strm.avail_out > 0u && strm.avail_in == 0u) return@usePinned totalOut to false
                    rc == Z_BUF_ERROR && strm.avail_in == 0u && strm.avail_out > 0u -> return@usePinned totalOut to false
                    else -> throw IllegalStateException("zlib inflate failed with code $rc")
                }
            }
            @Suppress("UNREACHABLE_CODE")
            totalOut to false
        }
    }
}
