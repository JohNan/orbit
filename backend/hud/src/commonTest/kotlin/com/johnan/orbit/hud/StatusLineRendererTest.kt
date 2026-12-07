package com.johnan.orbit.hud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StatusLineRendererTest {
    private val sampleQuota =
        mapOf(
            "gemini-5h" to QuotaBucket(remainingFraction = 0.90, resetInSeconds = 7200.0),
            "gemini-weekly" to QuotaBucket(remainingFraction = 0.85, resetInSeconds = 518400.0),
        )

    @Test
    fun allElevenAgentStatesAndPendingConfirmationInNerdFontMode() {
        val expectedByState =
            listOf(
                "idle" to "${AnsiText.FG_READY}${AnsiText.RESET}",
                "ready" to "${AnsiText.FG_READY}${AnsiText.RESET}",
                "thinking" to "${AnsiText.FG_THINKING}󰟷${AnsiText.RESET}",
                "working" to "${AnsiText.FG_WORKING}${AnsiText.RESET}",
                "running" to "${AnsiText.FG_WORKING}${AnsiText.RESET}",
                "tool_use" to "${AnsiText.FG_WORKING}󰒓${AnsiText.RESET}",
                "reviewing" to "${AnsiText.FG_THINKING}󰍉${AnsiText.RESET}",
                "authenticating" to "${AnsiText.FG_THINKING}${AnsiText.RESET}",
                "initializing" to "${AnsiText.FG_THINKING}${AnsiText.RESET}",
                "blocked" to "${AnsiText.FG_CRIT}${AnsiText.RESET}",
                "error" to "${AnsiText.FG_CRIT}${AnsiText.RESET}",
            )

        for ((state, expectedPrefix) in expectedByState) {
            val out =
                StatusLineRenderer.render(
                    CliStatusPayload(
                        agentState = state,
                        model = ModelInfo(displayName = "Orchestrator (Neon)"),
                        terminalWidth = 120.0,
                    ),
                )
            assertTrue(out.startsWith(expectedPrefix), "State $state rendered unexpected prefix in: $out")
        }

        val overridden =
            StatusLineRenderer.render(
                CliStatusPayload(
                    agentState = "working",
                    toolConfirmationPending = true,
                    model = ModelInfo(displayName = "Orchestrator (Neon)"),
                    terminalWidth = 120.0,
                ),
            )
        assertTrue(overridden.startsWith("${AnsiText.FG_WARN}${AnsiText.RESET}"))
    }

    @Test
    fun classicModeUsesAsciiTagsWithoutNerdFontGlyphs() {
        val statesAndTags =
            listOf(
                "tool_use" to "[TOOL]",
                "reviewing" to "[REV]",
                "error" to "[ERR]",
                "initializing" to "[INIT]",
            )
        for ((state, expectedTag) in statesAndTags) {
            val out =
                StatusLineRenderer.render(
                    CliStatusPayload(
                        agentState = state,
                        model = ModelInfo(displayName = "Orchestrator (Neon)"),
                        subagents = listOf(SubagentInfo(status = "running")),
                        contextWindow = ContextWindowInfo(usedPercentage = 50.0),
                        quota = sampleQuota,
                        terminalWidth = 160.0,
                    ),
                    StatusLineOptions(classicMode = true),
                )
            assertTrue(out.contains(expectedTag), "Missing $expectedTag for $state in $out")
            assertTrue(out.contains("[MDL]"))
            assertTrue(out.contains("[CTX]"))
            assertTrue(out.contains("[WRK]"))
            assertFalse(containsNerdFontPua(out), "Classic output leaked Nerd Font PUA glyph: $out")
        }
    }

    @Test
    fun workerCountCombinesActiveSubagentsAndTaskCountIgnoringCompleted() {
        val withWorkers =
            StatusLineRenderer.render(
                CliStatusPayload(
                    agentState = "working",
                    model = ModelInfo(displayName = "Neon"),
                    subagents =
                        listOf(
                            SubagentInfo(status = "running"),
                            SubagentInfo(status = "active"),
                            SubagentInfo(status = "completed"),
                        ),
                    taskCount = 2.0,
                    terminalWidth = 120.0,
                ),
                StatusLineOptions(classicMode = true),
            )
        assertTrue(withWorkers.contains("[WRK] 4"))

        val noWorkers =
            StatusLineRenderer.render(
                CliStatusPayload(
                    agentState = "idle",
                    model = ModelInfo(displayName = "Neon"),
                    subagents = listOf(SubagentInfo(status = "completed")),
                    taskCount = 0.0,
                    terminalWidth = 120.0,
                ),
                StatusLineOptions(classicMode = true),
            )
        assertFalse(noWorkers.contains("[WRK]"))
    }

    @Test
    fun contextAndQuotaColorsAndZeroQuotaDisplay() {
        val lowCtx = renderWithMetrics(ctxPct = 50.0, fiveFrac = 0.0, weeklyFrac = 0.25)
        assertTrue(lowCtx.contains("${AnsiText.FG_GRAY}██░░░ 50%"))
        assertTrue(lowCtx.contains("38;5;196m0%"))
        assertFalse(lowCtx.contains("5H: N/A"))
        assertTrue(lowCtx.contains("${AnsiText.FG_WARN}25%"))

        val warnCtx = renderWithMetrics(ctxPct = 75.0, fiveFrac = 0.15, weeklyFrac = 0.41)
        assertTrue(warnCtx.contains("${AnsiText.FG_WARN}███░░ 75%"))
        assertTrue(warnCtx.contains("${AnsiText.FG_CRIT}15%"))
        assertTrue(warnCtx.contains("${AnsiText.FG_READY}41%"))

        val critCtx = renderWithMetrics(ctxPct = 90.0, fiveFrac = 0.40, weeklyFrac = 0.95)
        assertTrue(critCtx.contains("${AnsiText.FG_CRIT}████░ 90%"))
        assertTrue(critCtx.contains("${AnsiText.FG_WARN}40%"))
        assertTrue(critCtx.contains("${AnsiText.FG_READY}95%"))
    }

    @Test
    fun surrogatePairVisibleLengthAndSafeTruncation() {
        assertEquals(1, AnsiText.visibleLength("󰘦"))
        assertEquals(1, AnsiText.visibleLength("󰚩"))
        assertEquals(1, AnsiText.visibleLength("󱙺"))
        assertEquals(1, AnsiText.visibleLength("󱎫"))
        assertEquals(4, AnsiText.visibleLength("${AnsiText.FG_WORKING}󰘦󰚩󱙺󱎫${AnsiText.RESET}"))
        assertEquals(4, AnsiText.codePointCount("󰘦󰚩󱙺󱎫"))

        val truncated = AnsiText.truncateText("󰘦󰚩󱙺󱎫", 3)
        assertEquals("󰘦󰚩…", truncated)
        assertEquals(3, AnsiText.codePointCount(truncated))
        assertFalse(truncated.any { it.isHighSurrogate() && !hasMatchingLowSurrogate(truncated, it) })
    }

    @Test
    fun wideWidthsRenderSingleAlignedLineWithoutNoise() {
        for (width in listOf(200, 100)) {
            val out =
                StatusLineRenderer.render(
                    CliStatusPayload(
                        agentState = "working",
                        model = ModelInfo(displayName = "Orchestrator (Neon)"),
                        vcs = VcsInfo(type = "git", branch = "feat/secret-branch", dirty = true),
                        contextWindow = ContextWindowInfo(usedPercentage = 42.0),
                        quota = sampleQuota,
                        terminalWidth = width.toDouble(),
                    ),
                )
            assertFalse(out.contains('\n'), "Width $width wrapped unexpectedly:\n$out")
            assertEquals(width - 2, AnsiText.visibleLength(out))
            assertFalse(out.contains("Agy CLI"))
            assertFalse(out.contains("feat/secret-branch"))
            assertFalse(out.contains("⟳"))
            assertFalse(out.contains("~"))
        }
    }

    @Test
    fun narrowWidthsRenderTwoBoundedRowsAndPreserveCompactResets() {
        for (width in listOf(30, 34, 40, 45, 55, 60)) {
            val wrapWidth = width - 2
            val out =
                StatusLineRenderer.render(
                    CliStatusPayload(
                        agentState = "working",
                        model = ModelInfo(displayName = "Orchestrator (Neon)"),
                        subagents = listOf(SubagentInfo(status = "running")),
                        contextWindow = ContextWindowInfo(usedPercentage = 42.0),
                        quota = sampleQuota,
                        terminalWidth = width.toDouble(),
                    ),
                )
            val lines = out.split('\n')
            assertEquals(2, lines.size, "Expected 2 rows at width $width, got:\n$out")
            for (line in lines) {
                assertTrue(
                    AnsiText.visibleLength(line) <= wrapWidth,
                    "Line exceeded wrapWidth=$wrapWidth at width=$width: ${AnsiText.visibleLength(line)}",
                )
            }
            assertTrue(lines[1].contains("2h"), "Missing compact 5H reset at width $width: ${lines[1]}")
            assertTrue(lines[1].contains("6d"), "Missing compact 7D reset at width $width: ${lines[1]}")
        }
    }

    @Test
    fun nonPositiveWidthDefaultsTo80AndModelSpecialCharsRenderLiterally() {
        for (width in listOf(0.0, -5.0)) {
            val out =
                StatusLineRenderer.render(
                    CliStatusPayload(
                        agentState = "idle",
                        model = ModelInfo(displayName = "Model\\100%"),
                        contextWindow = ContextWindowInfo(usedPercentage = 20.0),
                        quota = sampleQuota,
                        terminalWidth = width,
                    ),
                )
            assertFalse(out.contains('\n'))
            assertEquals(78, AnsiText.visibleLength(out))
            assertTrue(out.contains("Model\\100%"))
        }
    }

    @Test
    fun sanitizesEscBelAndHandlesNonFiniteNumbersSafely() {
        val out =
            StatusLineRenderer.render(
                CliStatusPayload(
                    agentState = "idle",
                    model = ModelInfo(displayName = "Model\u001B]0;hack\u0007X"),
                    contextWindow = ContextWindowInfo(usedPercentage = Double.NaN),
                    quota =
                        mapOf(
                            "gemini-5h" to
                                QuotaBucket(
                                    remainingFraction = Double.POSITIVE_INFINITY,
                                    resetInSeconds = Double.NaN,
                                ),
                        ),
                    taskCount = Double.NaN,
                    terminalWidth = Double.POSITIVE_INFINITY,
                ),
                StatusLineOptions(classicMode = true),
            )
        assertFalse(out.contains('\u0007'))
        assertFalse(out.contains("\u001B]"))
        assertTrue(out.contains("Model ]0;hack X"))
        assertTrue(out.contains("N/A"))
    }

    private fun renderWithMetrics(
        ctxPct: Double,
        fiveFrac: Double,
        weeklyFrac: Double,
    ): String =
        StatusLineRenderer.render(
            CliStatusPayload(
                agentState = "idle",
                model = ModelInfo(displayName = "Orchestrator (Neon)"),
                contextWindow = ContextWindowInfo(usedPercentage = ctxPct),
                quota =
                    mapOf(
                        "gemini-5h" to QuotaBucket(remainingFraction = fiveFrac, resetInSeconds = 3600.0),
                        "gemini-weekly" to QuotaBucket(remainingFraction = weeklyFrac, resetInSeconds = 86400.0),
                    ),
                terminalWidth = 140.0,
            ),
        )

    private fun containsNerdFontPua(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                val cp = 0x10000 + ((c.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
                if (cp >= 0xF0000) return true
                i += 2
                continue
            }
            if (c.code in 0xE000..0xF8FF) return true
            i++
        }
        return false
    }

    private fun hasMatchingLowSurrogate(
        text: String,
        high: Char,
    ): Boolean {
        val idx = text.indexOf(high)
        return idx >= 0 && idx + 1 < text.length && text[idx + 1].isLowSurrogate()
    }
}
