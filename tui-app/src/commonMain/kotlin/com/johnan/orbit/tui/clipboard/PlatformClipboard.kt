package com.johnan.orbit.tui.clipboard

import com.johnan.terminal.core.Base64Codec

/**
 * Encodes [text] into an OSC 52 clipboard write escape sequence (`ESC ] 52 ; c ; <base64> BEL`).
 */
fun buildOsc52Sequence(text: String): String {
    val bytes = text.encodeToByteArray()
    val b64Len = ((bytes.size + 2) / 3) * 4
    val sb = StringBuilder(8 + b64Len)
    sb.append("\u001b]52;c;")
    Base64Codec.appendEncoded(bytes, sb, 0, bytes.size)
    sb.append('\u0007')
    return sb.toString()
}

/**
 * Writes [text] to the local host OS clipboard when available, returning `true` on success.
 */
expect fun writeSystemClipboard(text: String): Boolean
