package com.johnan.orbit.tui.clipboard

import com.johnan.terminal.core.Base64Codec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlatformClipboardTest {
    @Test
    fun testBuildOsc52SequenceAscii() {
        val seq = buildOsc52Sequence("Hello, Orbit!")
        assertEquals("\u001b]52;c;SGVsbG8sIE9yYml0IQ==\u0007", seq)
    }

    @Test
    fun testBuildOsc52SequenceUtf8() {
        val text = "café 🚀"
        val seq = buildOsc52Sequence(text)
        assertTrue(seq.startsWith("\u001b]52;c;"))
        assertTrue(seq.endsWith("\u0007"))
        val b64 = seq.removePrefix("\u001b]52;c;").removeSuffix("\u0007")
        assertEquals(text, Base64Codec.decode(b64).decodeToString())
    }

    @Test
    fun testBuildOsc52SequenceMultiline() {
        val text = "line1\nline2\n"
        val seq = buildOsc52Sequence(text)
        assertEquals("\u001b]52;c;bGluZTEKbGluZTIK\u0007", seq)
    }

    @Test
    fun testBuildOsc52SequenceEmpty() {
        val seq = buildOsc52Sequence("")
        assertEquals("\u001b]52;c;\u0007", seq)
    }
}
