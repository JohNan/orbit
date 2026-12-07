package com.johnan.orbit.network

import com.johnan.terminal.core.TerminalImage
import java.util.concurrent.ConcurrentHashMap

/**
 * Computes FNV-1a-64 content digests for Kitty graphics [TerminalImage] instances,
 * matching the backend `TerminalStateSerializer` digest algorithm for reconnect deduplication.
 */
class KittyImageDigestCalculator {
    private data class CacheEntry(
        val version: Long,
        val digest: String?,
    )

    private val cacheLock = Any()
    private val cache = ConcurrentHashMap<Int, CacheEntry>()

    /**
     * Computes the 16-character lowercase hex FNV-1a-64 digest for [img], or `null` if [img] has no valid payload.
     */
    fun computeImageDigest(img: TerminalImage): String? {
        val (isPng, payload) = extractImagePayload(img) ?: return null
        return computeDigestHex(img, payload, isPng)
    }

    /**
     * Computes (or returns memoized) digests for [images], pruning evicted IDs and capping to [maxEntries].
     */
    fun computeCachedDigests(
        images: Map<Int, TerminalImage>,
        maxEntries: Int = MAX_CACHED_IMAGES,
    ): Map<Int, String> {
        synchronized(cacheLock) {
            if (images.isEmpty() || maxEntries <= 0) {
                cache.clear()
                return emptyMap()
            }

            val keyIterator = cache.keys.iterator()
            while (keyIterator.hasNext()) {
                if (keyIterator.next() !in images) {
                    keyIterator.remove()
                }
            }

            val result = LinkedHashMap<Int, String>(minOf(images.size, maxEntries))
            for ((id, img) in images) {
                if (result.size >= maxEntries) break
                val existing = cache[id]
                val digest =
                    if (existing != null && existing.version == img.version) {
                        existing.digest
                    } else {
                        computeImageDigest(img).also { computed ->
                            cache[id] = CacheEntry(version = img.version, digest = computed)
                        }
                    }
                if (digest != null) {
                    result[id] = digest
                }
            }
            return result
        }
    }

    private fun extractImagePayload(img: TerminalImage): Pair<Boolean, ByteArray>? {
        val png = img.encodedPngBytes
        if (png != null && png.isNotEmpty()) {
            return true to png
        }
        if (img.rgbaBytes.isNotEmpty() && img.widthPx > 0 && img.heightPx > 0) {
            return false to img.rgbaBytes
        }
        return null
    }

    private fun computeDigestHex(
        img: TerminalImage,
        payload: ByteArray,
        isPng: Boolean,
    ): String {
        var hash = FNV1A_64_OFFSET_BASIS
        hash = fnv1aUpdateByte(hash, if (isPng) 1 else 0)
        hash = fnv1aUpdateInt(hash, img.imageNumber)
        hash = fnv1aUpdateInt(hash, img.widthPx)
        hash = fnv1aUpdateInt(hash, img.heightPx)
        hash = fnv1aUpdateInt(hash, payload.size)
        hash = fnv1aUpdateBytes(hash, payload)
        return formatHex64(hash)
    }

    private fun fnv1aUpdateByte(
        hash: Long,
        byte: Int,
    ): Long = (hash xor (byte.toLong() and 0xFFL)) * FNV1A_64_PRIME

    private fun fnv1aUpdateInt(
        hash: Long,
        value: Int,
    ): Long {
        var h = fnv1aUpdateByte(hash, (value ushr 24) and 0xFF)
        h = fnv1aUpdateByte(h, (value ushr 16) and 0xFF)
        h = fnv1aUpdateByte(h, (value ushr 8) and 0xFF)
        return fnv1aUpdateByte(h, value and 0xFF)
    }

    private fun fnv1aUpdateBytes(
        hash: Long,
        bytes: ByteArray,
    ): Long {
        var h = hash
        for (i in bytes.indices) {
            h = (h xor (bytes[i].toLong() and 0xFFL)) * FNV1A_64_PRIME
        }
        return h
    }

    private fun formatHex64(value: Long): String {
        val chars = CharArray(16)
        for (i in 0 until 16) {
            val shift = (15 - i) * 4
            chars[i] = HEX_DIGITS[((value ushr shift) and 0xFL).toInt()]
        }
        return chars.concatToString()
    }

    companion object {
        const val MAX_CACHED_IMAGES = 256
        private const val FNV1A_64_OFFSET_BASIS = -0x340d631b7bdddcdbL
        private const val FNV1A_64_PRIME = 0x100000001b3L
        private const val HEX_DIGITS = "0123456789abcdef"
    }
}
