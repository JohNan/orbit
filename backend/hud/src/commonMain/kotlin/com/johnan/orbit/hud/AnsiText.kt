package com.johnan.orbit.hud

object AnsiText {
    const val RESET = "\u001B[0m"
    const val FG_READY = "\u001B[38;2;183;204;133m"
    const val FG_THINKING = "\u001B[38;2;229;192;123m"
    const val FG_WORKING = "\u001B[38;2;97;175;239m"
    const val FG_GRAY = "\u001B[38;5;245m"
    const val FG_WARN = "\u001B[38;5;214m"
    const val FG_CRIT = "\u001B[38;5;196m"

    fun visibleLength(text: String): Int {
        var count = 0
        var i = 0
        while (i < text.length) {
            if (text[i] == '\u001B' && i + 1 < text.length && text[i + 1] == '[') {
                var j = i + 2
                while (j < text.length && (text[j] in '0'..'9' || text[j] == ';')) {
                    j++
                }
                if (j < text.length && text[j] == 'm') {
                    i = j + 1
                    continue
                }
            }
            if (!text[i].isLowSurrogate()) {
                count++
            }
            i++
        }
        return count
    }

    fun codePointCount(text: String): Int {
        var count = 0
        for (i in text.indices) {
            if (!text[i].isLowSurrogate()) {
                count++
            }
        }
        return count
    }

    fun truncateText(
        text: String,
        maxCols: Int,
    ): String {
        if (maxCols <= 0) return ""
        if (codePointCount(text) <= maxCols) return text
        if (maxCols == 1) return "…"

        val limit = maxCols - 1
        var cp = 0
        var i = 0
        while (i < text.length && cp < limit) {
            val c = text[i]
            i += if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
            cp++
        }
        return "${text.substring(0, i)}…"
    }

    fun joinSegments(
        separator: String,
        vararg segments: String,
    ): String = segments.filter { it.isNotEmpty() }.joinToString("${FG_GRAY}$separator$RESET")

    fun alignLeftRight(
        left: String,
        right: String,
        width: Int,
        minGap: Int = 2,
    ): String? {
        val gap = width - visibleLength(left) - visibleLength(right)
        if (gap < minGap) return null
        return "$left${" ".repeat(gap)}$right"
    }

    fun drawBar(
        pct: Int,
        size: Int = 5,
    ): String {
        val clamped = pct.coerceIn(0, 100)
        val filled = clamped * size / 100
        return "█".repeat(filled) + "░".repeat(size - filled)
    }
}
