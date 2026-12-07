package com.johnan.orbit.hud

object Iso8601Parser {
    private val ISO_REGEX =
        Regex("^(\\d{4})-(\\d{2})-(\\d{2})[Tt](\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d+)?([Zz]|([+-])(\\d{2}):(\\d{2}))$")

    fun parseUtcEpochSeconds(iso: String): Long? {
        val match = ISO_REGEX.matchEntire(iso.trim()) ?: return null
        val groups = match.groupValues
        val year = groups[1].toIntOrNull() ?: return null
        val month = groups[2].toIntOrNull() ?: return null
        val day = groups[3].toIntOrNull() ?: return null
        val hour = groups[4].toIntOrNull() ?: return null
        val minute = groups[5].toIntOrNull() ?: return null
        val second = groups[6].toIntOrNull() ?: return null

        if (month !in 1..12) return null
        if (day !in 1..daysInMonth(year, month)) return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null

        val offsetSeconds =
            if (groups[7].equals("z", ignoreCase = true)) {
                0L
            } else {
                val sign = if (groups[8] == "-") -1L else 1L
                val offHour = groups[9].toIntOrNull() ?: return null
                val offMinute = groups[10].toIntOrNull() ?: return null
                if (offHour !in 0..23 || offMinute !in 0..59) return null
                sign * (offHour * 3600L + offMinute * 60L)
            }

        val days = daysFromCivil(year, month, day)
        return days * 86400L + hour * 3600L + minute * 60L + second - offsetSeconds
    }

    fun formatUtcIso8601(epochSeconds: Long): String {
        val days = floorDiv(epochSeconds, 86400L)
        val secOfDay = floorMod(epochSeconds, 86400L).toInt()
        val hour = secOfDay / 3600
        val minute = (secOfDay % 3600) / 60
        val second = secOfDay % 60
        val (year, month, day) = civilFromDays(days)
        return "${pad4(year)}-${pad2(month)}-${pad2(day)}T${pad2(hour)}:${pad2(minute)}:${pad2(second)}Z"
    }

    private fun isLeapYear(year: Int): Boolean = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)

    private fun daysInMonth(
        year: Int,
        month: Int,
    ): Int =
        when (month) {
            1, 3, 5, 7, 8, 10, 12 -> 31
            4, 6, 9, 11 -> 30
            2 -> if (isLeapYear(year)) 29 else 28
            else -> 0
        }

    private fun daysFromCivil(
        year: Int,
        month: Int,
        day: Int,
    ): Long {
        val y = year.toLong() - (if (month <= 2) 1L else 0L)
        val era = (if (y >= 0L) y else y - 399L) / 400L
        val yoe = y - era * 400L
        val m = month.toLong()
        val doy = (153L * (m + (if (m > 2L) -3L else 9L)) + 2L) / 5L + day.toLong() - 1L
        val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
        return era * 146097L + doe - 719468L
    }

    private fun civilFromDays(days: Long): Triple<Int, Int, Int> {
        val z = days + 719468L
        val era = (if (z >= 0L) z else z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val day = (doy - (153L * mp + 2L) / 5L + 1L).toInt()
        val month = (mp + (if (mp < 10L) 3L else -9L)).toInt()
        val year = (y + (if (month <= 2) 1L else 0L)).toInt()
        return Triple(year, month, day)
    }

    private fun floorDiv(
        a: Long,
        b: Long,
    ): Long {
        var r = a / b
        if ((a xor b) < 0L && r * b != a) {
            r--
        }
        return r
    }

    private fun floorMod(
        a: Long,
        b: Long,
    ): Long = a - floorDiv(a, b) * b

    private fun pad2(value: Int): String = value.toString().padStart(2, '0')

    private fun pad4(value: Int): String =
        if (value < 0) {
            "-${(-value).toString().padStart(4, '0')}"
        } else {
            value.toString().padStart(4, '0')
        }
}
