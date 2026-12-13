package com.johnan.orbit.server.http

/**
 * Platform-native raw DEFLATE (RFC 1951 / RFC 7692) compressor and decompressor.
 *
 * Output from [deflateRaw] omits the trailing RFC 7692 `0x00 0x00 0xFF 0xFF` sync flush marker,
 * and [inflateRaw] re-appends that marker before inflating.
 */
expect object RawDeflateCodec {
    /**
     * Compresses [input] with raw DEFLATE at compression [level] (`0..9`) using `SYNC_FLUSH`
     * and strips the trailing RFC 7692 `0x00 0x00 0xFF 0xFF` trailer.
     */
    fun deflateRaw(
        input: ByteArray,
        level: Int = 6,
    ): ByteArray

    /**
     * Decompresses raw DEFLATE [input] (re-appending the RFC 7692 sync trailer), enforcing
     * [maxOutputBytes] as a hard upper bound on the inflated byte count.
     */
    fun inflateRaw(
        input: ByteArray,
        maxOutputBytes: Int,
    ): ByteArray

    internal fun deflateInitCount(): Long

    internal fun inflateInitCount(): Long
}

internal const val MAX_POOL_SIZE: Int = 8
internal const val DEFAULT_SCRATCH_CAPACITY: Int = 4096
internal const val MAX_RETAINED_SCRATCH_BYTES: Int = 64 * 1024

internal val RFC7692_TRAILER =
    byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0xFF.toByte())

internal fun trailerStrippedLength(
    bytes: ByteArray,
    length: Int = bytes.size,
): Int {
    if (length >= 4 &&
        bytes[length - 4] == RFC7692_TRAILER[0] &&
        bytes[length - 3] == RFC7692_TRAILER[1] &&
        bytes[length - 2] == RFC7692_TRAILER[2] &&
        bytes[length - 1] == RFC7692_TRAILER[3]
    ) {
        return length - 4
    }
    return length
}

internal fun trimScratchBuffer(buffer: ByteArray): ByteArray =
    if (buffer.size > MAX_RETAINED_SCRATCH_BYTES) {
        ByteArray(MAX_RETAINED_SCRATCH_BYTES)
    } else {
        buffer
    }
