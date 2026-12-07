package com.johnan.orbit.server.session

import com.johnan.terminal.core.CursorShape
import com.johnan.terminal.core.KITTY_PLACEHOLDER_CODEPOINT
import com.johnan.terminal.core.KittyUnicodePlaceholders
import com.johnan.terminal.core.MouseTrackingMode
import com.johnan.terminal.core.TerminalColor
import com.johnan.terminal.core.TerminalConfig
import com.johnan.terminal.core.TerminalEmulator
import com.johnan.terminal.core.UnderlineStyle
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TerminalStateSerializerTest {
    @Test
    fun roundTripPrimaryScrollbackStylesHyperlinksAndCursor() {
        val source = TerminalEmulator(TerminalConfig(initialRows = 4, initialCols = 20, maxScrollback = 100))
        source.processOutputSync("line-0\r\nline-1\r\nline-2\r\nline-3\r\nline-4\r\n")
        source.processOutputSync(
            "\u001B[1;3;4:3;38;2;10;20;30;48;5;200;58;2;255;0;128m" +
                "\u001B]8;;https://example.com/docs\u001B\\Link\u001B]8;;\u001B\\\u001B[0m",
        )
        source.processOutputSync("\u001B[2;7H")

        val serialized = TerminalStateSerializer.serialize(source)
        val wireText = serialized.decodeToString()
        assertTrue(wireText.startsWith("\u001B[?2026h"))
        assertTrue(wireText.endsWith("\u001B[?2026l"))

        val target = TerminalEmulator(TerminalConfig(initialRows = 4, initialCols = 20, maxScrollback = 100))
        target.processOutputSync(serialized)

        val srcState = source.snapshotScreenState()
        val dstState = target.snapshotScreenState()

        assertEquals(srcState.scrollback.size, dstState.scrollback.size)
        for (r in srcState.scrollback.indices) {
            assertEquals(rowText(srcState.scrollback[r]), rowText(dstState.scrollback[r]))
        }
        for (r in srcState.rows.indices) {
            assertEquals(rowText(srcState.rows[r]), rowText(dstState.rows[r]))
        }

        val styledCell = dstState.rows[3][0]
        assertEquals('L', styledCell.char)
        assertTrue(styledCell.bold)
        assertTrue(styledCell.italic)
        assertEquals(UnderlineStyle.CURLY, styledCell.underlineStyle)
        assertEquals(TerminalColor.Rgb(10, 20, 30), styledCell.foregroundColor)
        assertEquals(TerminalColor.Palette256(200), styledCell.backgroundColor)
        assertEquals(TerminalColor.Rgb(255, 0, 128), styledCell.underlineColor)
        assertEquals("https://example.com/docs", styledCell.hyperlinkUrl)

        assertEquals(srcState.cursorRow, dstState.cursorRow)
        assertEquals(srcState.cursorCol, dstState.cursorCol)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun roundTripAltScreenModesTitleKittyPngAndUnicodePlaceholders() {
        val source = TerminalEmulator(TerminalConfig(initialRows = 6, initialCols = 30, kittyGraphicsEnabled = true))

        // Enter alt screen, enable modes, Kitty keyboard flags, beam cursor, hidden cursor, sanitized title
        source.processOutputSync("\u001B[?1049h")
        source.processOutputSync("\u001B[?1h\u001B[?1002h\u001B[?1006h\u001B[?1004h\u001B[?2004h")
        source.processOutputSync("\u001B[=15;1u")
        source.processOutputSync("\u001B[5 q\u001B[?25l")
        source.processOutputSync("\u001B]2;⚙ working | orbit\u0007")

        // Upload a 64x64 RGBA PNG (> 4096 bytes Base64 to exercise chunked APC upload) + virtual placement U=1
        val largePng = createStoredRgbaPng(width = 64, height = 64)
        val largeB64 = Base64.encode(largePng)
        assertTrue(largeB64.length > 4096)
        source.processOutputSync("\u001B[1;1H")
        sendChunkedPng(source, id = 42, b64 = largeB64, extraParams = ",a=T,U=1,c=2,r=1")

        // Upload a tiny 1x1 PNG + direct placement C=1 at row 3, col 5
        val tinyPng = createStoredRgbaPng(width = 1, height = 1)
        val tinyB64 = Base64.encode(tinyPng)
        source.processOutputSync("\u001B[4;6H")
        source.processOutputSync("\u001B_Ga=T,f=100,i=7,c=3,r=2,C=1;$tinyB64\u001B\\")

        // Write U+10EEEE cell with 3 Kitty diacritics via indexToDiacritic
        val dRow = KittyUnicodePlaceholders.indexToDiacritic(1)
        val dCol = KittyUnicodePlaceholders.indexToDiacritic(2)
        val dMsb = KittyUnicodePlaceholders.indexToDiacritic(0)
        val placeholderSeq =
            buildString {
                append("\u001B[2;4H")
                append("\u001B[38;2;0;0;42m")
                append("\u001B[58;2;0;0;9m")
                appendCodepoint(this, KITTY_PLACEHOLDER_CODEPOINT)
                appendCodepoint(this, dRow)
                appendCodepoint(this, dCol)
                appendCodepoint(this, dMsb)
                append("\u001B[0m")
            }
        source.processOutputSync(placeholderSeq)

        // Enable origin mode and position cursor
        source.processOutputSync("\u001B[2;5r\u001B[?6h\u001B[2;8H")

        val serialized = TerminalStateSerializer.serialize(source)
        val serializedStr = serialized.decodeToString()
        assertTrue(serializedStr.startsWith("\u001B[?2026h"))
        assertTrue(serializedStr.endsWith("\u001B[?2026l"))
        assertTrue(serializedStr.contains(",m=1;"))
        assertTrue(serializedStr.contains(",U=1"))
        assertTrue(serializedStr.contains(",C=1"))

        val target = TerminalEmulator(TerminalConfig(initialRows = 6, initialCols = 30, kittyGraphicsEnabled = true))
        target.processOutputSync(serialized)

        assertTrue(target.getScreenBuffer().isUsingAlternateScreen())
        assertTrue(target.applicationCursorKeysEnabled)
        assertTrue(target.originModeEnabled)
        assertEquals(MouseTrackingMode.CellMotion, target.mouseTrackingMode)
        assertTrue(target.sgrMouseModeEnabled)
        assertTrue(target.focusReportingEnabled)
        assertTrue(target.bracketedPasteModeEnabled)
        assertEquals(15, target.kittyKeyboardFlags)
        assertEquals(CursorShape.BEAM, target.cursorShape)
        assertTrue(target.cursorBlinking)
        assertEquals("⚙ working | orbit", target.windowTitle.value)

        val dstState = target.snapshotScreenState()
        assertEquals(false, dstState.cursorVisible)
        assertEquals(source.snapshotScreenState().cursorRow, dstState.cursorRow)
        assertEquals(source.snapshotScreenState().cursorCol, dstState.cursorCol)
        assertEquals(2, target.getScreenBuffer().scrollTop + 1)
        assertEquals(5, target.getScreenBuffer().scrollBottom + 1)

        val dstLargeImg = dstState.images[42]
        assertNotNull(dstLargeImg)
        assertContentEquals(largePng, dstLargeImg.encodedPngBytes)

        val dstTinyImg = dstState.images[7]
        assertNotNull(dstTinyImg)
        assertContentEquals(tinyPng, dstTinyImg.encodedPngBytes)

        val virtualPlacement = dstState.imagePlacements.firstOrNull { it.imageId == 42 }
        assertNotNull(virtualPlacement)
        assertTrue(virtualPlacement.isVirtual)
        assertEquals(2, virtualPlacement.cols)
        assertEquals(1, virtualPlacement.rows)

        val directPlacement = dstState.imagePlacements.firstOrNull { it.imageId == 7 }
        assertNotNull(directPlacement)
        assertEquals(false, directPlacement.isVirtual)
        assertEquals(3, directPlacement.anchorLine)
        assertEquals(5, directPlacement.col)

        val placeholderCell = dstState.rows[1][3]
        assertEquals(KITTY_PLACEHOLDER_CODEPOINT, placeholderCell.codepoint)
        assertEquals(3, KittyUnicodePlaceholders.getDiacriticCount(placeholderCell.kittyPlaceholderInfo))
        assertEquals(1, KittyUnicodePlaceholders.getRowIndex(placeholderCell.kittyPlaceholderInfo))
        assertEquals(2, KittyUnicodePlaceholders.getColIndex(placeholderCell.kittyPlaceholderInfo))
        assertEquals(0, KittyUnicodePlaceholders.getIdMsb(placeholderCell.kittyPlaceholderInfo))
    }

    @Test
    fun sanitizeControlCharsStripsEscapeSequencesFromTitle() {
        val cleaned = TerminalStateSerializer.sanitizeControlChars("ok\u001B]0;evil\u0007title\n\r")
        assertEquals("ok]0;eviltitle", cleaned)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun primaryScrollbackVirtualPlacementEmittedOnce() {
        val source = TerminalEmulator(TerminalConfig(initialRows = 3, initialCols = 20, maxScrollback = 50, kittyGraphicsEnabled = true))
        val tinyPng = createStoredRgbaPng(width = 1, height = 1)
        val tinyB64 = Base64.encode(tinyPng)
        source.processOutputSync("\u001B_Ga=T,U=1,f=100,i=9,c=2,r=1;$tinyB64\u001B\\")
        source.processOutputSync("row0\r\nrow1\r\nrow2\r\nrow3\r\nrow4\r\n")

        val serialized = TerminalStateSerializer.serialize(source).decodeToString()
        val marker = "a=p,U=1,i=9"
        val occurrences = serialized.split(marker).size - 1
        assertEquals(1, occurrences)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun kittyUploadCacheReusesPayloadAndInvalidatesOnReplacement() {
        val source = TerminalEmulator(TerminalConfig(initialRows = 4, initialCols = 20, kittyGraphicsEnabled = true))
        val cache = TerminalStateSerializer.KittyUploadCache()

        val pngA = createStoredRgbaPng(width = 4, height = 4)
        val b64A = Base64.encode(pngA)
        source.processOutputSync("\u001B_Ga=T,f=100,i=11,U=1,c=2,r=1;$b64A\u001B\\")

        val firstBytes = TerminalStateSerializer.serialize(source, cache)
        val firstStr = firstBytes.decodeToString()
        assertTrue(firstStr.contains("a=t,f=100,i=11"))

        val imgA = source.snapshotScreenState().images[11]
        assertNotNull(imgA)
        val cachedFirst = cache.getOrEncode(imgA)
        assertNotNull(cachedFirst)
        assertTrue(cachedFirst === cache.getOrEncode(imgA))

        // Replace image ID 11 with a different PNG payload and verify cache invalidates
        val pngB = createStoredRgbaPng(width = 8, height = 8)
        val b64B = Base64.encode(pngB)
        source.processOutputSync("\u001B_Ga=T,f=100,i=11,U=1,c=2,r=1;$b64B\u001B\\")

        val secondBytes = TerminalStateSerializer.serialize(source, cache)
        val imgB = source.snapshotScreenState().images[11]
        assertNotNull(imgB)
        val cachedSecond = cache.getOrEncode(imgB)
        assertNotNull(cachedSecond)
        assertTrue(cachedSecond !== cachedFirst)

        val target = TerminalEmulator(TerminalConfig(initialRows = 4, initialCols = 20, kittyGraphicsEnabled = true))
        target.processOutputSync(secondBytes)
        val dstImg = target.snapshotScreenState().images[11]
        assertNotNull(dstImg)
        assertContentEquals(pngB, dstImg.encodedPngBytes)

        // Deleting image and serializing prunes stale cache entries
        source.processOutputSync("\u001B_Ga=d,d=I,i=11\u001B\\")
        TerminalStateSerializer.serialize(source, cache)
        val reEncodedAfterPrune = cache.getOrEncode(imgB)
        assertNotNull(reEncodedAfterPrune)
        assertTrue(reEncodedAfterPrune !== cachedSecond)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun serializePartsSkipsMatchingCachedImagesAndDeletesStaleIdsNonDestructively() {
        val source = TerminalEmulator(TerminalConfig(initialRows = 6, initialCols = 30, kittyGraphicsEnabled = true))
        val cache = TerminalStateSerializer.KittyUploadCache()

        val png1 = createStoredRgbaPng(width = 3, height = 3)
        val png2 = createStoredRgbaPng(width = 5, height = 5)
        source.processOutputSync("\u001B_Ga=T,f=100,i=10,U=1,c=2,r=1;${Base64.encode(png1)}\u001B\\")
        source.processOutputSync("\u001B_Ga=T,f=100,i=20,U=1,c=2,r=1;${Base64.encode(png2)}\u001B\\")

        val img1 = source.snapshotScreenState().images[10]
        val img2 = source.snapshotScreenState().images[20]
        assertNotNull(img1)
        assertNotNull(img2)

        val digest1 = TerminalStateSerializer.computeImageDigest(img1)
        val digest2 = TerminalStateSerializer.computeImageDigest(img2)
        assertNotNull(digest1)
        assertNotNull(digest2)
        assertEquals(16, digest1.length)
        assertEquals(digest1, digest1.lowercase())
        assertNotEquals(digest1, digest2)

        val entry1 = cache.getOrEncodeEntry(img1)
        assertNotNull(entry1)
        assertEquals(digest1, entry1.digest)
        assertTrue(entry1.isPng)

        // Full snapshot without client cache emits d=A and uploads both images
        val fullParts = TerminalStateSerializer.serializeParts(source, cache)
        val fullPreamble = fullParts.preamble.decodeToString()
        assertTrue(fullPreamble.contains("\u001B_Ga=d,d=A;\u001B\\"))
        assertEquals(2, fullParts.kittyUploads.size)
        assertTrue(fullParts.skippedImageIds.isEmpty())
        assertEquals(mapOf(10 to digest1, 20 to digest2), fullParts.imageDigests)

        // Pre-populate target emulator with full snapshot so it holds images 10 and 20
        val target = TerminalEmulator(TerminalConfig(initialRows = 6, initialCols = 30, kittyGraphicsEnabled = true))
        target.processOutputSync(fullParts.toCombinedBytes())

        // Client reconnects caching image 10 (uppercase digest tests case-insensitivity), stale 99, wrong digest for 20
        val deltaCached =
            TerminalStateSerializer.serializeParts(
                emulator = source,
                kittyCache = cache,
                clientCachedImageDigests =
                    mapOf(
                        10 to digest1.uppercase(),
                        20 to "0000000000000000",
                        99 to "deadbeefdeadbeef",
                    ),
            )
        val deltaPreamble = deltaCached.preamble.decodeToString()
        assertFalse(deltaPreamble.contains("\u001B_Ga=d,d=A;\u001B\\"))
        assertTrue(deltaPreamble.contains("\u001B_Ga=d,d=a;\u001B\\"))
        assertTrue(deltaPreamble.contains("\u001B_Ga=d,d=I,i=99;\u001B\\"))
        assertEquals(setOf(10), deltaCached.skippedImageIds)
        assertEquals(1, deltaCached.kittyUploads.size)
        assertTrue(deltaCached.kittyUploads[0].decodeToString().contains("i=20"))
        assertEquals(mapOf(10 to digest1, 20 to digest2), deltaCached.imageDigests)

        // Applying skipped snapshot onto target keeps both images and placements intact
        target.processOutputSync(deltaCached.toCombinedBytes())
        val targetState = target.snapshotScreenState()
        assertNotNull(targetState.images[10])
        assertNotNull(targetState.images[20])
        assertContentEquals(png1, targetState.images[10]!!.encodedPngBytes)
        assertContentEquals(png2, targetState.images[20]!!.encodedPngBytes)
        assertEquals(2, targetState.imagePlacements.size)
    }

    private fun sendChunkedPng(
        emulator: TerminalEmulator,
        id: Int,
        b64: String,
        extraParams: String,
    ) {
        val chunkSize = 4096
        var offset = 0
        var first = true
        while (offset < b64.length) {
            val end = minOf(offset + chunkSize, b64.length)
            val more = if (end < b64.length) 1 else 0
            val header =
                if (first) {
                    first = false
                    "f=100,i=$id$extraParams,m=$more"
                } else {
                    "m=$more"
                }
            emulator.processOutputSync("\u001B_G$header;${b64.substring(offset, end)}\u001B\\")
            offset = end
        }
    }

    private fun rowText(cells: Array<com.johnan.terminal.core.TerminalCell>): String =
        cells.joinToString("") { if (it.isWideSpacer) "" else it.glyphString() }.trimEnd()

    private fun appendCodepoint(
        sb: StringBuilder,
        cp: Int,
    ) {
        if (cp <= 0xFFFF) {
            sb.append(cp.toChar())
        } else {
            val offset = cp - 0x10000
            sb.append((((offset ushr 10) and 0x3FF) + 0xD800).toChar())
            sb.append(((offset and 0x3FF) + 0xDC00).toChar())
        }
    }

    private fun createStoredRgbaPng(
        width: Int,
        height: Int,
    ): ByteArray {
        val rawScanlines = ByteArray(height * (1 + width * 4))
        for (y in 0 until height) {
            val rowOff = y * (1 + width * 4)
            rawScanlines[rowOff] = 0 // filter None
            for (x in 0 until width) {
                val p = rowOff + 1 + x * 4
                rawScanlines[p] = ((x * 7 + y) and 0xFF).toByte()
                rawScanlines[p + 1] = 0x40
                rawScanlines[p + 2] = 0x80.toByte()
                rawScanlines[p + 3] = 0xFF.toByte()
            }
        }

        val zlibPayload = wrapStoredZlib(rawScanlines)
        val ihdrData = ByteArray(13)
        writeInt32Be(ihdrData, 0, width)
        writeInt32Be(ihdrData, 4, height)
        ihdrData[8] = 8 // bit depth
        ihdrData[9] = 6 // RGBA
        ihdrData[10] = 0
        ihdrData[11] = 0
        ihdrData[12] = 0

        val ihdrChunk = buildPngChunk("IHDR", ihdrData)
        val idatChunk = buildPngChunk("IDAT", zlibPayload)
        val iendChunk = buildPngChunk("IEND", ByteArray(0))
        val sig =
            byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4E,
                0x47,
                0x0D,
                0x0A,
                0x1A,
                0x0A,
            )

        val out = ByteArray(sig.size + ihdrChunk.size + idatChunk.size + iendChunk.size)
        var pos = 0
        sig.copyInto(out, pos)
        pos += sig.size
        ihdrChunk.copyInto(out, pos)
        pos += ihdrChunk.size
        idatChunk.copyInto(out, pos)
        pos += idatChunk.size
        iendChunk.copyInto(out, pos)
        return out
    }

    private fun wrapStoredZlib(raw: ByteArray): ByteArray {
        val blockCount = ((raw.size + 65534) / 65535).coerceAtLeast(1)
        val out = ByteArray(2 + blockCount * 5 + raw.size + 4)
        out[0] = 0x78
        out[1] = 0x01
        var outPos = 2
        var inPos = 0
        for (b in 0 until blockCount) {
            val len = minOf(65535, raw.size - inPos)
            val isFinal = (inPos + len >= raw.size)
            out[outPos++] = if (isFinal) 0x01 else 0x00
            out[outPos++] = (len and 0xFF).toByte()
            out[outPos++] = ((len ushr 8) and 0xFF).toByte()
            val nlen = len xor 0xFFFF
            out[outPos++] = (nlen and 0xFF).toByte()
            out[outPos++] = ((nlen ushr 8) and 0xFF).toByte()
            raw.copyInto(out, outPos, inPos, inPos + len)
            outPos += len
            inPos += len
        }
        var s1 = 1L
        var s2 = 0L
        for (byte in raw) {
            s1 = (s1 + (byte.toInt() and 0xFF)) % 65521L
            s2 = (s2 + s1) % 65521L
        }
        val adler = ((s2 shl 16) or s1).toInt()
        writeInt32Be(out, outPos, adler)
        return out
    }

    private fun buildPngChunk(
        type: String,
        data: ByteArray,
    ): ByteArray {
        val out = ByteArray(12 + data.size)
        writeInt32Be(out, 0, data.size)
        for (i in 0 until 4) {
            out[4 + i] = type[i].code.toByte()
        }
        data.copyInto(out, 8)
        return out
    }

    private fun writeInt32Be(
        dst: ByteArray,
        offset: Int,
        value: Int,
    ) {
        dst[offset] = ((value ushr 24) and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 3] = (value and 0xFF).toByte()
    }
}
