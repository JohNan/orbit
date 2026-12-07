package com.johnan.orbit.hud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Iso8601ParserTest {
    @Test
    fun parseUtcEpochSecondsParsesValidUtcFormats() {
        assertEquals(1795298400L, Iso8601Parser.parseUtcEpochSeconds("2026-11-21T22:00:00Z"))
        assertEquals(1795298400L, Iso8601Parser.parseUtcEpochSeconds("2026-11-21T22:00:00.250Z"))
        assertEquals(1795298400L, Iso8601Parser.parseUtcEpochSeconds("2026-11-21T22:00:00+00:00"))
        assertEquals(0L, Iso8601Parser.parseUtcEpochSeconds("1970-01-01T00:00:00Z"))
    }

    @Test
    fun parseUtcEpochSecondsHandlesLeapDay() {
        assertEquals(1709164800L, Iso8601Parser.parseUtcEpochSeconds("2024-02-29T00:00:00Z"))
    }

    @Test
    fun parseUtcEpochSecondsRejectsInvalidInputs() {
        assertNull(Iso8601Parser.parseUtcEpochSeconds(""))
        assertNull(Iso8601Parser.parseUtcEpochSeconds("not-a-date"))
        assertNull(Iso8601Parser.parseUtcEpochSeconds("2026-02-29T00:00:00Z"))
        assertNull(Iso8601Parser.parseUtcEpochSeconds("2026-13-01T00:00:00Z"))
    }

    @Test
    fun formatUtcIso8601RoundTripsWithParser() {
        val samples =
            listOf(
                0L to "1970-01-01T00:00:00Z",
                1709164800L to "2024-02-29T00:00:00Z",
                1795298400L to "2026-11-21T22:00:00Z",
            )
        for ((epoch, iso) in samples) {
            val formatted = Iso8601Parser.formatUtcIso8601(epoch)
            assertEquals(iso, formatted)
            assertEquals(epoch, Iso8601Parser.parseUtcEpochSeconds(formatted))
        }
    }
}
