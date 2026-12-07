package com.johnan.orbit.hud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class TitleRendererTest {
    @Test
    fun rendersAllElevenAgentStates() {
        val cases =
            listOf(
                "idle" to "● idle | agy",
                "ready" to "● idle | agy",
                "thinking" to "◆ thinking | agy",
                "working" to "⚙ working | agy",
                "running" to "⚙ working | agy",
                "tool_use" to "🔧 tool_use | agy",
                "reviewing" to "🔍 reviewing | agy",
                "authenticating" to "🚀 starting | agy",
                "initializing" to "🚀 starting | agy",
                "blocked" to "⏳ waiting | agy",
                "error" to "✖ error | agy",
            )
        for ((state, expected) in cases) {
            val out =
                TitleRenderer.render(
                    CliStatusPayload(
                        agentState = state,
                        workspace = WorkspaceInfo(currentDir = "/workspace/agy"),
                    ),
                )
            assertEquals(expected, out)
            assertFalse(out.contains('\n'))
            assertFalse(out.contains('\u001B'))
        }
    }

    @Test
    fun toolConfirmationPendingOverridesWorking() {
        val out =
            TitleRenderer.render(
                CliStatusPayload(
                    agentState = "working",
                    toolConfirmationPending = true,
                    workspace = WorkspaceInfo(currentDir = "/workspace/agy"),
                ),
            )
        assertEquals("⏳ waiting | agy", out)
    }

    @Test
    fun sanitizesUnknownStateWithPipeAndNewline() {
        val out =
            TitleRenderer.render(
                CliStatusPayload(
                    agentState = "paused|mode\nnext",
                    workspace = WorkspaceInfo(currentDir = "/workspace/agy"),
                ),
            )
        assertEquals("● paused mode next | agy", out)
        assertFalse(out.contains('\n'))
        assertFalse(out.contains('\u001B'))
    }

    @Test
    fun preservesMixedCaseCustomStateAndStripsEscBel() {
        val mixedCase =
            TitleRenderer.render(
                CliStatusPayload(
                    agentState = "PausedMode",
                    workspace = WorkspaceInfo(currentDir = "/workspace/agy"),
                ),
            )
        assertEquals("● PausedMode | agy", mixedCase)

        val injected =
            TitleRenderer.render(
                CliStatusPayload(
                    agentState = "Paused\u001B]0;hack\u0007State",
                    workspace = WorkspaceInfo(currentDir = "/workspace/\u001B]0;evil\u0007agy"),
                ),
            )
        assertFalse(injected.contains('\u001B'))
        assertFalse(injected.contains('\u0007'))
        assertEquals("● Paused ]0;hack State |  ]0;evil agy", injected)
    }

    @Test
    fun fallsBackToCwdWithTrailingSlashesAndDefaultsToOrbit() {
        val fromCwd =
            TitleRenderer.render(
                CliStatusPayload(
                    agentState = "working",
                    cwd = "/workspace/my-project///",
                ),
            )
        assertEquals("⚙ working | my-project", fromCwd)

        val emptyCwd = TitleRenderer.render(CliStatusPayload(agentState = "idle", cwd = ""))
        assertEquals("● idle | orbit", emptyCwd)

        val rootCwd = TitleRenderer.render(CliStatusPayload(agentState = "idle", cwd = "///"))
        assertEquals("● idle | orbit", rootCwd)
    }
}
