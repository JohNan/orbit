package com.johnan.orbit.server.session

/**
 * Identifies automated terminal query responses (DA1/DA2/DSR/CSI 14t/16t/XTVERSION/OSC 10/11/Kitty queries)
 * so duplicate responses from secondary clients can be suppressed.
 */
object QueryResponseFilter {
    private val RESPONSE_TOKEN_REGEX =
        Regex(
            buildString {
                append("(?:")
                // DA1: ESC [ ? <params> c
                append("\\u001B\\[\\?[0-9;]*c")
                // DA2: ESC [ > <params> c
                append("|\\u001B\\[>[0-9;]*c")
                // CPR / DECXCPR: ESC [ ?row;col R or ESC [ row;col R
                append("|\\u001B\\[\\??[0-9]+;[0-9]+R")
                // DSR status: ESC [ <n> n
                append("|\\u001B\\[[0-9]+n")
                // DECRPM: ESC [ ? <mode>;<status> $ y
                append("|\\u001B\\[\\?[0-9]+;[0-9]+\\\$y")
                // Window manipulation reports (CSI 14t -> 4;h;wt, CSI 16t -> 6;h;wt, CSI 18t -> 8;r;ct)
                append("|\\u001B\\[(?:4|6|8);[0-9]+;[0-9]+t")
                // Kitty keyboard query response: ESC [ ? <flags> u
                append("|\\u001B\\[\\?[0-9]+u")
                // DCS XTVERSION (P>|...), XTGETTCAP (P0/1+r...), DECRQSS (P0/1$r...)
                append("|\\u001BP(?:>\\||[01](?:\\+r|\\\$r))[^\\u001B\\u0007\\u009C]*(?:\\u001B\\\\|\\u0007|\\u009C)")
                // OSC 4 / 10 / 11 / 12 dynamic color responses
                append("|\\u001B\\](?:4;[0-9]+;|1[012];)(?:rgb:|#)[^\\u001B\\u0007\\u009C]*(?:\\u001B\\\\|\\u0007|\\u009C)")
                // Kitty graphics query / OK / error APC responses
                append("|\\u001B_G[^\\u001B\\u0007\\u009C]*(?:\\u001B\\\\|\\u0007|\\u009C)")
                append(")")
            },
        )

    private val FULL_RESPONSE_REGEX = Regex("^${RESPONSE_TOKEN_REGEX.pattern}+$")

    /**
     * Returns true iff [bytes] is non-empty and consists exclusively of one or more terminal query responses.
     */
    fun isTerminalQueryResponse(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes[0] != 0x1B.toByte()) return false
        val text = bytes.decodeToString()
        return FULL_RESPONSE_REGEX.matches(text)
    }
}
