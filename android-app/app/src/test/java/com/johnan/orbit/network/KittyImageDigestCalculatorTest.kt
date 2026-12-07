package com.johnan.orbit.network

import com.johnan.terminal.core.TerminalImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KittyImageDigestCalculatorTest {
    private val calculator = KittyImageDigestCalculator()

    @Test
    fun testComputeImageDigestPrefersPngOverRgba() {
        val pngOnly =
            TerminalImage(
                id = 1,
                imageNumber = 7,
                widthPx = 2,
                heightPx = 2,
                rgbaBytes = ByteArray(0),
                encodedPngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
            )
        val pngAndRgba =
            TerminalImage(
                id = 1,
                imageNumber = 7,
                widthPx = 2,
                heightPx = 2,
                rgbaBytes = ByteArray(16) { 0x55 },
                encodedPngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
            )
        val rgbaOnly =
            TerminalImage(
                id = 1,
                imageNumber = 7,
                widthPx = 2,
                heightPx = 2,
                rgbaBytes = ByteArray(16) { 0x55 },
                encodedPngBytes = null,
            )

        val pngDigest = calculator.computeImageDigest(pngOnly)
        assertEquals(16, pngDigest?.length)
        assertTrue(pngDigest!!.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(pngDigest, calculator.computeImageDigest(pngAndRgba))
        assertNotEquals(pngDigest, calculator.computeImageDigest(rgbaOnly))
    }

    @Test
    fun testComputeImageDigestReturnsNullForInvalidPayloads() {
        val emptyBoth =
            TerminalImage(
                id = 1,
                widthPx = 2,
                heightPx = 2,
                rgbaBytes = ByteArray(0),
                encodedPngBytes = ByteArray(0),
            )
        val zeroDimensionsRgba =
            TerminalImage(
                id = 2,
                widthPx = 0,
                heightPx = 2,
                rgbaBytes = ByteArray(8) { 1 },
                encodedPngBytes = null,
            )

        assertNull(calculator.computeImageDigest(emptyBoth))
        assertNull(calculator.computeImageDigest(zeroDimensionsRgba))
    }

    @Test
    fun testComputeCachedDigestsMemoizesByIdAndVersionAndPrunesEvicted() {
        val mutableBytes = byteArrayOf(1, 2, 3, 4)
        val imgV1 =
            TerminalImage(
                id = 10,
                widthPx = 1,
                heightPx = 1,
                rgbaBytes = mutableBytes,
                version = 1L,
            )
        val firstPass = calculator.computeCachedDigests(mapOf(10 to imgV1))
        val initialDigest = firstPass[10]
        assertEquals(16, initialDigest?.length)

        // Mutating underlying array while keeping (id, version) identical must return memoized digest
        mutableBytes[0] = 99
        val secondPass = calculator.computeCachedDigests(mapOf(10 to imgV1))
        assertEquals(initialDigest, secondPass[10])

        // Incrementing version forces recomputation
        val imgV2 =
            TerminalImage(
                id = 10,
                widthPx = 1,
                heightPx = 1,
                rgbaBytes = mutableBytes,
                version = 2L,
            )
        val thirdPass = calculator.computeCachedDigests(mapOf(10 to imgV2))
        assertNotEquals(initialDigest, thirdPass[10])

        // Evicting ID 10 prunes it from cache; re-adding with same version recomputes fresh digest
        assertTrue(calculator.computeCachedDigests(emptyMap()).isEmpty())
        mutableBytes[0] = 1
        val afterReadd = calculator.computeCachedDigests(mapOf(10 to imgV2))
        assertEquals(initialDigest, afterReadd[10])
    }

    @Test
    fun testComputeCachedDigestsCapsMaxEntries() {
        val images =
            (1..300).associateWith { id ->
                TerminalImage(
                    id = id,
                    widthPx = 1,
                    heightPx = 1,
                    rgbaBytes = byteArrayOf(id.toByte(), 0, 0, 0xFF.toByte()),
                    version = 1L,
                )
            }

        val cappedDefault = calculator.computeCachedDigests(images)
        assertEquals(KittyImageDigestCalculator.MAX_CACHED_IMAGES, cappedDefault.size)

        val cappedSmall = calculator.computeCachedDigests(images, maxEntries = 5)
        assertEquals(5, cappedSmall.size)
    }
}
