package com.johnan.orbit.notification

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundMonitorSummaryTest {
    @Test
    fun formatContentTextShowsIdleWhenNoActiveStates() {
        assertEquals(
            "0 sessions · Idle",
            BackgroundMonitorSummary(openCount = 0, workingCount = 0, waitingCount = 0, errorCount = 0).formatContentText(),
        )
        assertEquals(
            "1 session · Idle",
            BackgroundMonitorSummary(openCount = 1, workingCount = 0, waitingCount = 0, errorCount = 0).formatContentText(),
        )
        assertEquals(
            "3 sessions · Idle",
            BackgroundMonitorSummary(openCount = 3, workingCount = 0, waitingCount = 0, errorCount = 0).formatContentText(),
        )
    }

    @Test
    fun formatContentTextIncludesOnlyNonZeroActiveCounts() {
        assertEquals(
            "2 sessions · 2 working",
            BackgroundMonitorSummary(openCount = 2, workingCount = 2, waitingCount = 0, errorCount = 0).formatContentText(),
        )
        assertEquals(
            "2 sessions · 1 waiting",
            BackgroundMonitorSummary(openCount = 2, workingCount = 0, waitingCount = 1, errorCount = 0).formatContentText(),
        )
        assertEquals(
            "1 session · 1 error",
            BackgroundMonitorSummary(openCount = 1, workingCount = 0, waitingCount = 0, errorCount = 1).formatContentText(),
        )
    }

    @Test
    fun formatContentTextFormatsCombinedStatesInOrder() {
        assertEquals(
            "5 sessions · 2 working · 1 waiting · 1 error",
            BackgroundMonitorSummary(openCount = 5, workingCount = 2, waitingCount = 1, errorCount = 1).formatContentText(),
        )
    }
}
