package com.johnan.orbit.server.session

import com.johnan.terminal.core.CursorShape
import com.johnan.terminal.core.KITTY_PLACEHOLDER_CODEPOINT
import com.johnan.terminal.core.KittyUnicodePlaceholders
import com.johnan.terminal.core.MouseTrackingMode
import com.johnan.terminal.core.TerminalCell
import com.johnan.terminal.core.TerminalColor
import com.johnan.terminal.core.TerminalEmulator
import com.johnan.terminal.core.TerminalImage
import com.johnan.terminal.core.TerminalImagePlacement
import com.johnan.terminal.core.TerminalPalette
import com.johnan.terminal.core.UnderlineStyle
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Serializes the complete state of a [TerminalEmulator] into an atomic ANSI/VT/Kitty escape stream
 * wrapped in Synchronized Output (`\x1b[?2026h` ... `\x1b[?2026l`).
 */
object TerminalStateSerializer {
    private const val KITTY_CHUNK_SIZE = 4096
    private const val FNV1A_64_OFFSET_BASIS = -0x340d631b7bdddcdbL
    private const val FNV1A_64_PRIME = 0x100000001b3L
    private const val HEX_DIGITS = "0123456789abcdef"

    /**
     * Cached Kitty image upload string paired with its content digest.
     */
    data class CachedImageUpload(
        val digest: String,
        val isPng: Boolean,
        val encoded: String,
    )

    /**
     * Structured snapshot divided into preamble, Kitty uploads, and screen body for chunk-aligned emission
     * and client-side Kitty image digest deduplication.
     */
    data class SerializedSnapshot(
        val preamble: ByteArray,
        val kittyUploads: List<ByteArray>,
        val screenBody: ByteArray,
        val imageDigests: Map<Int, String>,
        val skippedImageIds: Set<Int>,
    ) {
        fun toCombinedBytes(): ByteArray {
            var totalSize = preamble.size + screenBody.size
            for (i in kittyUploads.indices) {
                totalSize += kittyUploads[i].size
            }
            val out = ByteArray(totalSize)
            var offset = 0
            preamble.copyInto(out, offset)
            offset += preamble.size
            for (i in kittyUploads.indices) {
                val upload = kittyUploads[i]
                upload.copyInto(out, offset)
                offset += upload.size
            }
            screenBody.copyInto(out, offset)
            return out
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SerializedSnapshot) return false
            if (!preamble.contentEquals(other.preamble)) return false
            if (kittyUploads.size != other.kittyUploads.size) return false
            for (i in kittyUploads.indices) {
                if (!kittyUploads[i].contentEquals(other.kittyUploads[i])) return false
            }
            if (!screenBody.contentEquals(other.screenBody)) return false
            if (imageDigests != other.imageDigests) return false
            return skippedImageIds == other.skippedImageIds
        }

        override fun hashCode(): Int {
            var result = preamble.contentHashCode()
            for (i in kittyUploads.indices) {
                result = 31 * result + kittyUploads[i].contentHashCode()
            }
            result = 31 * result + screenBody.contentHashCode()
            result = 31 * result + imageDigests.hashCode()
            result = 31 * result + skippedImageIds.hashCode()
            return result
        }
    }

    /**
     * Per-session cache of Base64-encoded and chunked Kitty image upload APC strings, keyed by image ID.
     */
    class KittyUploadCache {
        private class CachedUpload(
            val sourceRef: ByteArray,
            val isPng: Boolean,
            val imageNumber: Int,
            val widthPx: Int,
            val heightPx: Int,
            val payloadSize: Int,
            val digestHex: String,
            val encoded: String,
        )

        private val entries = LinkedHashMap<Int, CachedUpload>()

        fun getOrEncodeEntry(img: TerminalImage): CachedImageUpload? {
            val (isPng, payload) = extractImagePayload(img) ?: return null

            val existing = entries[img.id]
            val metadataMatches =
                existing != null &&
                    existing.isPng == isPng &&
                    existing.imageNumber == img.imageNumber &&
                    existing.widthPx == img.widthPx &&
                    existing.heightPx == img.heightPx &&
                    existing.payloadSize == payload.size

            if (existing != null && metadataMatches && existing.sourceRef === payload) {
                return CachedImageUpload(existing.digestHex, existing.isPng, existing.encoded)
            }

            val digestHex = computeDigestHex(img, payload, isPng)
            val encoded =
                if (existing != null && metadataMatches && existing.digestHex == digestHex) {
                    existing.encoded
                } else {
                    encodeKittyImageUpload(img, payload, isPng)
                }
            entries[img.id] =
                CachedUpload(
                    sourceRef = payload,
                    isPng = isPng,
                    imageNumber = img.imageNumber,
                    widthPx = img.widthPx,
                    heightPx = img.heightPx,
                    payloadSize = payload.size,
                    digestHex = digestHex,
                    encoded = encoded,
                )
            return CachedImageUpload(digestHex, isPng, encoded)
        }

        fun getOrEncode(img: TerminalImage): String? = getOrEncodeEntry(img)?.encoded

        fun prune(activeIds: Set<Int>) {
            if (entries.isEmpty()) return
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().key !in activeIds) {
                    iterator.remove()
                }
            }
        }

        fun clear() {
            entries.clear()
        }
    }

    private data class SgrState(
        var fg: TerminalColor = TerminalColor.Default,
        var bg: TerminalColor = TerminalColor.Default,
        var ulColor: TerminalColor = TerminalColor.Default,
        var bold: Boolean = false,
        var dim: Boolean = false,
        var italic: Boolean = false,
        var underlineStyle: UnderlineStyle = UnderlineStyle.NONE,
        var blink: Boolean = false,
        var reverse: Boolean = false,
        var conceal: Boolean = false,
        var strikethrough: Boolean = false,
        var overline: Boolean = false,
    ) {
        fun isDefault(): Boolean =
            fg === TerminalColor.Default &&
                bg === TerminalColor.Default &&
                ulColor === TerminalColor.Default &&
                !bold &&
                !dim &&
                !italic &&
                underlineStyle == UnderlineStyle.NONE &&
                !blink &&
                !reverse &&
                !conceal &&
                !strikethrough &&
                !overline

        fun reset() {
            fg = TerminalColor.Default
            bg = TerminalColor.Default
            ulColor = TerminalColor.Default
            bold = false
            dim = false
            italic = false
            underlineStyle = UnderlineStyle.NONE
            blink = false
            reverse = false
            conceal = false
            strikethrough = false
            overline = false
        }
    }

    /**
     * Produces an atomic UTF-8 ANSI sequence capturing screen buffers, scrollback, modes,
     * Kitty graphics images/placements, U+10EEEE placeholders, OSC 2 title, OSC 8 hyperlinks,
     * and cursor state.
     */
    fun serialize(
        emulator: TerminalEmulator,
        kittyCache: KittyUploadCache? = null,
        clientCachedImageDigests: Map<Int, String> = emptyMap(),
    ): ByteArray = serializeParts(emulator, kittyCache, clientCachedImageDigests).toCombinedBytes()

    /**
     * Serializes the emulator state into preamble, per-image Kitty uploads (skipping images whose digest
     * matches [clientCachedImageDigests]), and screen body.
     */
    fun serializeParts(
        emulator: TerminalEmulator,
        kittyCache: KittyUploadCache? = null,
        clientCachedImageDigests: Map<Int, String> = emptyMap(),
    ): SerializedSnapshot {
        val state = emulator.snapshotScreenState()
        val buffer = emulator.getScreenBuffer()
        val isAltScreen = buffer.isUsingAlternateScreen()
        val preambleSb = StringBuilder(512)

        // Begin atomic synchronized update envelope
        preambleSb.append("\u001B[?2026h")

        // Clean reset (ensure primary screen first, RIS, then re-assert sync output because RIS clears it)
        preambleSb.append("\u001B[?1049l")
        preambleSb.append("\u001Bc")
        preambleSb.append("\u001B[?2026h")
        preambleSb.append("\u001B[?1l\u001B[?5l\u001B[?6l\u001B[?7h")
        preambleSb.append("\u001B[?1000l\u001B[?1004l\u001B[?1006l\u001B[?2004l")
        preambleSb.append("\u001B>")
        appendKittyReset(
            sb = preambleSb,
            clientCachedImageDigests = clientCachedImageDigests,
            activeImages = state.images,
            includeUppercaseDelete = true,
        )
        preambleSb.append("\u001B[3J\u001B[2J\u001B[H")

        if (isAltScreen) {
            preambleSb.append("\u001B[?1049h")
            if (clientCachedImageDigests.isNotEmpty()) {
                appendKittyReset(
                    sb = preambleSb,
                    clientCachedImageDigests = clientCachedImageDigests,
                    activeImages = state.images,
                    includeUppercaseDelete = false,
                )
            }
        }

        // Sanitized OSC 2 window title
        emulator.windowTitle.value?.let { rawTitle ->
            preambleSb.append("\u001B]2;").append(sanitizeControlChars(rawTitle)).append("\u001B\\")
        }

        // Dynamic palette overrides (OSC 10 / 11 / 12)
        state.dynamicForegroundRgb?.let { rgb ->
            preambleSb.append("\u001B]10;").append(TerminalPalette.formatOscRgbResponse(rgb)).append("\u001B\\")
        }
        state.dynamicBackgroundRgb?.let { rgb ->
            preambleSb.append("\u001B]11;").append(TerminalPalette.formatOscRgbResponse(rgb)).append("\u001B\\")
        }
        state.dynamicCursorRgb?.let { rgb ->
            preambleSb.append("\u001B]12;").append(TerminalPalette.formatOscRgbResponse(rgb)).append("\u001B\\")
        }

        // Upload cached Kitty images (PNG f=100 preferred, RGBA f=32 fallback) in 4096-byte Base64 chunks
        kittyCache?.prune(state.images.keys)
        val kittyUploads = mutableListOf<ByteArray>()
        val imageDigests = LinkedHashMap<Int, String>(state.images.size)
        val skippedImageIds = LinkedHashSet<Int>()
        for (img in state.images.values) {
            val uploadEntry = kittyCache?.getOrEncodeEntry(img) ?: encodeImageDirect(img) ?: continue
            imageDigests[img.id] = uploadEntry.digest
            if (clientCachedImageDigests[img.id]?.equals(uploadEntry.digest, ignoreCase = true) == true) {
                skippedImageIds.add(img.id)
            } else {
                kittyUploads.add(uploadEntry.encoded.encodeToByteArray())
            }
        }

        val sb = StringBuilder(16384)
        val placementsByLine = state.imagePlacements.groupBy { it.anchorLine }
        val scrollbackRows = if (isAltScreen) emptyList() else state.scrollback
        val sbSize = scrollbackRows.size

        val sgr = SgrState()
        var activeHyperlink: String? = null

        fun closeHyperlinkAndResetSgr() {
            if (activeHyperlink != null) {
                sb.append("\u001B]8;;\u001B\\")
                activeHyperlink = null
            }
            if (!sgr.isDefault()) {
                sb.append("\u001B[0m")
                sgr.reset()
            }
        }

        // Replay primary scrollback rows + scrollback-anchored Kitty placements
        for (lineIdx in 0 until sbSize) {
            val rowCells = scrollbackRows[lineIdx]
            val lastCol = lastNonDefaultCol(rowCells)
            for (c in 0..lastCol) {
                val cell = rowCells[c]
                if (!cell.isWideSpacer) {
                    activeHyperlink = emitHyperlinkIfChanged(sb, activeHyperlink, cell.hyperlinkUrl)
                    emitDeltaSgr(sb, sgr, cell)
                    emitCellGlyph(sb, cell)
                }
            }
            closeHyperlinkAndResetSgr()
            placementsByLine[lineIdx]?.forEach { placement ->
                if (!placement.isVirtual) {
                    sb.append("\u001B[").append(placement.col + 1).append('G')
                    appendKittyPlacement(sb, placement)
                }
            }
            sb.append("\r\n")
        }

        // Replay visible screen rows
        val screenRows = state.rows
        for (r in screenRows.indices) {
            val rowCells = screenRows[r]
            val isWrapped = buffer.isRowWrapped(r)
            val nextRowHasContent =
                r + 1 < screenRows.size && screenRows[r + 1].any { !it.isDefault() }
            val preserveSoftWrap = isWrapped && nextRowHasContent

            val endCol =
                if (preserveSoftWrap) {
                    rowCells.size - 1
                } else {
                    lastNonDefaultCol(rowCells)
                }

            for (c in 0..endCol) {
                val cell = rowCells[c]
                if (!cell.isWideSpacer) {
                    activeHyperlink = emitHyperlinkIfChanged(sb, activeHyperlink, cell.hyperlinkUrl)
                    emitDeltaSgr(sb, sgr, cell)
                    emitCellGlyph(sb, cell)
                }
            }

            closeHyperlinkAndResetSgr()
            if (!preserveSoftWrap && r < screenRows.lastIndex) {
                sb.append("\r\n")
            }
        }

        // Replay screen-visible Kitty placements (both U=1 virtual and C=1 direct)
        for (placement in state.imagePlacements) {
            if (placement.isVirtual) {
                appendKittyPlacement(sb, placement)
                continue
            }
            if (placement.anchorLine < sbSize) {
                // Already emitted inline during primary scrollback replay
                continue
            }
            val targetRow = (placement.anchorLine - sbSize).coerceIn(0, (state.terminalRows - 1).coerceAtLeast(0))
            val targetCol = placement.col.coerceIn(0, (state.cols - 1).coerceAtLeast(0))
            sb
                .append("\u001B[")
                .append(targetRow + 1)
                .append(';')
                .append(targetCol + 1)
                .append('H')
            appendKittyPlacement(sb, placement)
        }

        // Restore terminal modes (after cell replay so DECOM/DECSTBM/DECAWM don't disturb cell placement)
        if (emulator.applicationCursorKeysEnabled) {
            sb.append("\u001B[?1h")
        }
        if (emulator.applicationKeypadModeEnabled) {
            sb.append("\u001B=")
        }
        if (emulator.invertScreenColors) {
            sb.append("\u001B[?5h")
        }
        if (!buffer.autoWrapMode) {
            sb.append("\u001B[?7l")
        }
        when (state.mouseTrackingMode) {
            MouseTrackingMode.None -> Unit
            MouseTrackingMode.Click -> sb.append("\u001B[?1000h")
            MouseTrackingMode.CellMotion -> sb.append("\u001B[?1002h")
            MouseTrackingMode.AllMotion -> sb.append("\u001B[?1003h")
        }
        if (state.sgrMouseModeEnabled) {
            sb.append("\u001B[?1006h")
        }
        if (state.focusReportingEnabled) {
            sb.append("\u001B[?1004h")
        }
        if (state.bracketedPasteModeEnabled) {
            sb.append("\u001B[?2004h")
        }
        if (state.kittyKeyboardFlags != 0) {
            sb.append("\u001B[=").append(state.kittyKeyboardFlags).append(";1u")
        }
        if (buffer.scrollTop != 0 || buffer.scrollBottom != state.terminalRows - 1) {
            sb.append("\u001B[${buffer.scrollTop + 1};${buffer.scrollBottom + 1}r")
        }
        if (emulator.originModeEnabled) {
            sb.append("\u001B[?6h")
        }

        // Restore cursor shape & blinking via DECSCUSR
        val decscusr =
            when (state.cursorShape) {
                CursorShape.BLOCK -> if (emulator.cursorBlinking) 1 else 2
                CursorShape.UNDERLINE -> if (emulator.cursorBlinking) 3 else 4
                CursorShape.BEAM -> if (emulator.cursorBlinking) 5 else 6
            }
        sb.append("\u001B[").append(decscusr).append(" q")

        // Final cursor position (respecting origin mode offset if active)
        val cupRow =
            if (emulator.originModeEnabled) {
                (state.cursorRow - buffer.scrollTop).coerceAtLeast(0) + 1
            } else {
                state.cursorRow + 1
            }
        val cupCol = state.cursorCol + 1
        sb
            .append("\u001B[")
            .append(cupRow)
            .append(';')
            .append(cupCol)
            .append('H')

        // Cursor visibility
        sb.append(if (state.cursorVisible) "\u001B[?25h" else "\u001B[?25l")

        // End atomic synchronized update envelope
        sb.append("\u001B[?2026l")

        return SerializedSnapshot(
            preamble = preambleSb.toString().encodeToByteArray(),
            kittyUploads = kittyUploads,
            screenBody = sb.toString().encodeToByteArray(),
            imageDigests = imageDigests,
            skippedImageIds = skippedImageIds,
        )
    }

    private fun appendKittyReset(
        sb: StringBuilder,
        clientCachedImageDigests: Map<Int, String>,
        activeImages: Map<Int, TerminalImage>,
        includeUppercaseDelete: Boolean,
    ) {
        if (clientCachedImageDigests.isEmpty()) {
            sb.append("\u001B_Ga=d,d=A;\u001B\\")
            return
        }
        // Non-destructive placement clear: retain cached image payloads on the client
        sb.append("\u001B_Ga=d,d=a;\u001B\\")
        for (cachedId in clientCachedImageDigests.keys.sorted()) {
            if (cachedId in activeImages) {
                // Clear prior placements (including U=1 virtual placements) without deleting cached image bytes
                sb.append("\u001B_Ga=d,d=i,i=").append(cachedId).append(";\u001B\\")
            } else if (includeUppercaseDelete) {
                sb.append("\u001B_Ga=d,d=I,i=").append(cachedId).append(";\u001B\\")
            }
        }
    }

    fun computeImageDigest(img: TerminalImage): String? {
        val (isPng, payload) = extractImagePayload(img) ?: return null
        return computeDigestHex(img, payload, isPng)
    }

    internal fun computeDigestHex(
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

    private fun encodeImageDirect(img: TerminalImage): CachedImageUpload? {
        val (isPng, payload) = extractImagePayload(img) ?: return null
        return CachedImageUpload(
            digest = computeDigestHex(img, payload, isPng),
            isPng = isPng,
            encoded = encodeKittyImageUpload(img, payload, isPng),
        )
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

    @OptIn(ExperimentalEncodingApi::class)
    private fun encodeKittyImageUpload(
        img: TerminalImage,
        payload: ByteArray,
        isPng: Boolean,
    ): String {
        val baseHeader = buildKittyUploadHeader(img, isPng)
        val b64 = Base64.encode(payload)
        return buildString(b64.length + 64) {
            appendKittyChunks(this, baseHeader, b64)
        }
    }

    private fun buildKittyUploadHeader(
        img: TerminalImage,
        isPng: Boolean,
    ): String =
        buildString {
            if (isPng) {
                append("a=t,f=100,i=").append(img.id)
            } else {
                append("a=t,f=32,s=").append(img.widthPx).append(",v=").append(img.heightPx)
                append(",i=").append(img.id)
            }
            if (img.imageNumber > 0) append(",I=").append(img.imageNumber)
            append(",q=2")
        }

    private fun appendKittyChunks(
        sb: StringBuilder,
        baseHeader: String,
        b64: String,
    ) {
        if (b64.length <= KITTY_CHUNK_SIZE) {
            sb
                .append("\u001B_G")
                .append(baseHeader)
                .append(",m=0;")
                .append(b64)
                .append("\u001B\\")
            return
        }

        var offset = 0
        var first = true
        while (offset < b64.length) {
            val end = minOf(offset + KITTY_CHUNK_SIZE, b64.length)
            val more = if (end < b64.length) 1 else 0
            sb.append("\u001B_G")
            if (first) {
                sb.append(baseHeader).append(",m=").append(more)
                first = false
            } else {
                sb.append("m=").append(more)
            }
            sb.append(';').append(b64, offset, end).append("\u001B\\")
            offset = end
        }
    }

    private fun appendKittyPlacement(
        sb: StringBuilder,
        p: TerminalImagePlacement,
    ) {
        sb.append("\u001B_Ga=p")
        if (p.isVirtual) {
            sb.append(",U=1")
        } else {
            sb.append(",C=1")
        }
        sb.append(",i=").append(p.imageId)
        if (p.placementId > 0) sb.append(",p=").append(p.placementId)
        if (p.cols > 0) sb.append(",c=").append(p.cols)
        if (p.rows > 0) sb.append(",r=").append(p.rows)
        if (p.srcX > 0) sb.append(",x=").append(p.srcX)
        if (p.srcY > 0) sb.append(",y=").append(p.srcY)
        if (p.srcWidth > 0) sb.append(",w=").append(p.srcWidth)
        if (p.srcHeight > 0) sb.append(",h=").append(p.srcHeight)
        if (p.cellOffsetX > 0) sb.append(",X=").append(p.cellOffsetX)
        if (p.cellOffsetY > 0) sb.append(",Y=").append(p.cellOffsetY)
        if (p.zIndex != 0) sb.append(",z=").append(p.zIndex)
        sb.append(",q=2;\u001B\\")
    }

    private fun lastNonDefaultCol(row: Array<TerminalCell>): Int {
        for (c in row.lastIndex downTo 0) {
            if (!row[c].isDefault()) return c
        }
        return -1
    }

    private fun emitHyperlinkIfChanged(
        sb: StringBuilder,
        activeHyperlink: String?,
        targetHyperlink: String?,
    ): String? {
        if (activeHyperlink == targetHyperlink) return activeHyperlink
        if (targetHyperlink.isNullOrEmpty()) {
            sb.append("\u001B]8;;\u001B\\")
            return null
        }
        sb.append("\u001B]8;;").append(sanitizeControlChars(targetHyperlink)).append("\u001B\\")
        return targetHyperlink
    }

    private fun emitDeltaSgr(
        sb: StringBuilder,
        cur: SgrState,
        cell: TerminalCell,
    ) {
        val targetUl =
            if (cell.underlineStyle != UnderlineStyle.NONE) {
                cell.underlineStyle
            } else if (cell.underline) {
                UnderlineStyle.SINGLE
            } else {
                UnderlineStyle.NONE
            }

        val same =
            cur.fg == cell.foregroundColor &&
                cur.bg == cell.backgroundColor &&
                cur.ulColor == cell.underlineColor &&
                cur.bold == cell.bold &&
                cur.dim == cell.dim &&
                cur.italic == cell.italic &&
                cur.underlineStyle == targetUl &&
                cur.blink == cell.blink &&
                cur.reverse == cell.reverse &&
                cur.conceal == cell.conceal &&
                cur.strikethrough == cell.strikethrough &&
                cur.overline == cell.overline
        if (same) return

        val targetIsDefault =
            cell.foregroundColor === TerminalColor.Default &&
                cell.backgroundColor === TerminalColor.Default &&
                cell.underlineColor === TerminalColor.Default &&
                !cell.bold &&
                !cell.dim &&
                !cell.italic &&
                targetUl == UnderlineStyle.NONE &&
                !cell.blink &&
                !cell.reverse &&
                !cell.conceal &&
                !cell.strikethrough &&
                !cell.overline

        if (targetIsDefault) {
            sb.append("\u001B[0m")
            cur.reset()
            return
        }

        var emitted = false

        val need22 = (cur.bold && !cell.bold) || (cur.dim && !cell.dim)
        if (need22) {
            emitted = beginSgrParam(sb, emitted)
            sb.append("22")
            if (cell.bold) {
                emitted = beginSgrParam(sb, emitted)
                sb.append('1')
            }
            if (cell.dim) {
                emitted = beginSgrParam(sb, emitted)
                sb.append('2')
            }
        } else {
            if (!cur.bold && cell.bold) {
                emitted = beginSgrParam(sb, emitted)
                sb.append('1')
            }
            if (!cur.dim && cell.dim) {
                emitted = beginSgrParam(sb, emitted)
                sb.append('2')
            }
        }

        if (cur.italic != cell.italic) {
            emitted = beginSgrParam(sb, emitted)
            sb.append(if (cell.italic) "3" else "23")
        }
        if (cur.underlineStyle != targetUl) {
            emitted = beginSgrParam(sb, emitted)
            sb.append(
                when (targetUl) {
                    UnderlineStyle.NONE -> "24"
                    UnderlineStyle.SINGLE -> "4"
                    UnderlineStyle.DOUBLE -> "4:2"
                    UnderlineStyle.CURLY -> "4:3"
                    UnderlineStyle.DOTTED -> "4:4"
                    UnderlineStyle.DASHED -> "4:5"
                },
            )
        }
        if (cur.blink != cell.blink) {
            emitted = beginSgrParam(sb, emitted)
            sb.append(if (cell.blink) "5" else "25")
        }
        if (cur.reverse != cell.reverse) {
            emitted = beginSgrParam(sb, emitted)
            sb.append(if (cell.reverse) "7" else "27")
        }
        if (cur.conceal != cell.conceal) {
            emitted = beginSgrParam(sb, emitted)
            sb.append(if (cell.conceal) "8" else "28")
        }
        if (cur.strikethrough != cell.strikethrough) {
            emitted = beginSgrParam(sb, emitted)
            sb.append(if (cell.strikethrough) "9" else "29")
        }
        if (cur.overline != cell.overline) {
            emitted = beginSgrParam(sb, emitted)
            sb.append(if (cell.overline) "53" else "55")
        }

        if (cur.fg != cell.foregroundColor) {
            emitted = appendColorParams(sb, emitted, cell.foregroundColor, isFg = true, isUnderline = false)
        }
        if (cur.bg != cell.backgroundColor) {
            emitted = appendColorParams(sb, emitted, cell.backgroundColor, isFg = false, isUnderline = false)
        }
        if (cur.ulColor != cell.underlineColor) {
            emitted = appendColorParams(sb, emitted, cell.underlineColor, isFg = false, isUnderline = true)
        }

        if (emitted) {
            sb.append('m')
        }

        cur.fg = cell.foregroundColor
        cur.bg = cell.backgroundColor
        cur.ulColor = cell.underlineColor
        cur.bold = cell.bold
        cur.dim = cell.dim
        cur.italic = cell.italic
        cur.underlineStyle = targetUl
        cur.blink = cell.blink
        cur.reverse = cell.reverse
        cur.conceal = cell.conceal
        cur.strikethrough = cell.strikethrough
        cur.overline = cell.overline
    }

    private fun beginSgrParam(
        sb: StringBuilder,
        emitted: Boolean,
    ): Boolean {
        if (emitted) {
            sb.append(';')
        } else {
            sb.append("\u001B[")
        }
        return true
    }

    private fun appendColorParams(
        sb: StringBuilder,
        emitted: Boolean,
        color: TerminalColor,
        isFg: Boolean,
        isUnderline: Boolean,
    ): Boolean {
        beginSgrParam(sb, emitted)
        when (color) {
            is TerminalColor.Default -> {
                sb.append(
                    when {
                        isUnderline -> "59"
                        isFg -> "39"
                        else -> "49"
                    },
                )
            }
            is TerminalColor.Standard -> {
                if (isUnderline) {
                    sb.append("58;5;").append(color.code)
                } else if (color.code in 0..7) {
                    sb.append(if (isFg) 30 + color.code else 40 + color.code)
                } else if (color.code in 8..15) {
                    sb.append(if (isFg) 90 + (color.code - 8) else 100 + (color.code - 8))
                } else {
                    sb.append(if (isFg) "38;5;" else "48;5;").append(color.code)
                }
            }
            is TerminalColor.Palette256 -> {
                val base =
                    when {
                        isUnderline -> "58;5;"
                        isFg -> "38;5;"
                        else -> "48;5;"
                    }
                sb.append(base).append(color.code)
            }
            is TerminalColor.Rgb -> {
                val base =
                    when {
                        isUnderline -> "58;2;"
                        isFg -> "38;2;"
                        else -> "48;2;"
                    }
                sb
                    .append(base)
                    .append(color.r)
                    .append(';')
                    .append(color.g)
                    .append(';')
                    .append(color.b)
            }
        }
        return true
    }

    private fun emitCellGlyph(
        sb: StringBuilder,
        cell: TerminalCell,
    ) {
        val cp = cell.codepoint
        if (cp < 0x20) {
            sb.append(' ')
            return
        }
        appendCodepoint(sb, cp)

        if (cp == KITTY_PLACEHOLDER_CODEPOINT && cell.kittyPlaceholderInfo != 0) {
            val info = cell.kittyPlaceholderInfo
            val count = KittyUnicodePlaceholders.getDiacriticCount(info)
            if (count >= 1) {
                val d1 = KittyUnicodePlaceholders.indexToDiacritic(KittyUnicodePlaceholders.getRowIndex(info))
                if (d1 > 0) appendCodepoint(sb, d1)
            }
            if (count >= 2) {
                val d2 = KittyUnicodePlaceholders.indexToDiacritic(KittyUnicodePlaceholders.getColIndex(info))
                if (d2 > 0) appendCodepoint(sb, d2)
            }
            if (count >= 3) {
                val d3 = KittyUnicodePlaceholders.indexToDiacritic(KittyUnicodePlaceholders.getIdMsb(info))
                if (d3 > 0) appendCodepoint(sb, d3)
            }
        }
    }

    private fun appendCodepoint(
        sb: StringBuilder,
        codepoint: Int,
    ) {
        if (codepoint <= 0xFFFF) {
            sb.append(codepoint.toChar())
        } else {
            val offset = codepoint - 0x10000
            sb.append((((offset ushr 10) and 0x3FF) + 0xD800).toChar())
            sb.append(((offset and 0x3FF) + 0xDC00).toChar())
        }
    }

    internal fun sanitizeControlChars(raw: String): String {
        val out = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            if (code >= 0x20 && code != 0x7F && code !in 0x80..0x9F) {
                out.append(ch)
            }
        }
        return out.toString()
    }
}
