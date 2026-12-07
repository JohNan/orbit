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
}

internal val RFC7692_TRAILER =
    byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0xFF.toByte())

internal fun stripRfc7692Trailer(bytes: ByteArray): ByteArray {
    if (bytes.size >= 4 &&
        bytes[bytes.size - 4] == RFC7692_TRAILER[0] &&
        bytes[bytes.size - 3] == RFC7692_TRAILER[1] &&
        bytes[bytes.size - 2] == RFC7692_TRAILER[2] &&
        bytes[bytes.size - 1] == RFC7692_TRAILER[3]
    ) {
        return bytes.copyOf(bytes.size - 4)
    }
    return bytes
}

internal fun appendRfc7692Trailer(input: ByteArray): ByteArray =
    ByteArray(input.size + RFC7692_TRAILER.size).also { out ->
        input.copyInto(out)
        RFC7692_TRAILER.copyInto(out, destinationOffset = input.size)
    }

internal fun flattenChunks(
    chunks: List<ByteArray>,
    totalSize: Int,
): ByteArray {
    if (chunks.isEmpty()) return ByteArray(0)
    if (chunks.size == 1) return chunks[0]
    val result = ByteArray(totalSize)
    var offset = 0
    for (chunk in chunks) {
        chunk.copyInto(result, destinationOffset = offset)
        offset += chunk.size
    }
    return result
}
