package com.johnan.orbit.hud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeHudEnvironment(
    private val envVars: Map<String, String> = emptyMap(),
    private val epochSeconds: Long = 1795212000L,
    private val existingFiles: Set<String> = emptySet(),
    private val throwOnAppend: Boolean = false,
) : HudEnvironment {
    val appended = mutableListOf<Pair<String, String>>()

    override fun getEnv(name: String): String? = envVars[name]

    override fun currentEpochSeconds(): Long = epochSeconds

    override fun fileExists(path: String): Boolean = path in existingFiles

    override fun appendLine(
        path: String,
        line: String,
    ) {
        if (throwOnAppend) error("disk full")
        appended.add(path to line)
    }
}

class HudRunnerTest {
    @Test
    fun emptyWhitespaceAndInvalidJsonExitSilently() {
        val invalidInputs = listOf("", "   \n\t ", "{broken", "[]", "123", "\"hello\"")
        for (input in invalidInputs) {
            val out = StringBuilder()
            val env = FakeHudEnvironment()
            HudRunner.run(
                args = arrayOf("statusline"),
                stdinProvider = { input },
                stdoutConsumer = { out.append(it) },
                env = env,
            )
            assertEquals("", out.toString(), "Expected empty output for input: $input")
            assertTrue(env.appended.isEmpty())
        }
    }

    @Test
    fun nullFieldsRenderCleanly() {
        val out = StringBuilder()
        HudRunner.run(
            args = arrayOf("statusline"),
            stdinProvider = {
                """{"session_id":"","model":null,"context_window":null,"quota":null,"subagents":null}"""
            },
            stdoutConsumer = { out.append(it) },
            env = FakeHudEnvironment(),
        )
        val rendered = out.toString()
        assertTrue(rendered.endsWith("\n"))
        assertTrue(rendered.contains("unknown"))
        assertTrue(rendered.contains("N/A"))
    }

    @Test
    fun debugCaptureRespectsEnvSentinelAndSwallowsWriteFailures() {
        val sampleJson = """{"agent_state":"idle","cwd":"/workspace/agy"}"""

        val offEnv = FakeHudEnvironment(envVars = mapOf("HOME" to "/home/test"))
        HudRunner.run(arrayOf("statusline"), { sampleJson }, {}, offEnv)
        assertTrue(offEnv.appended.isEmpty())

        val envEnabled =
            FakeHudEnvironment(
                envVars =
                    mapOf(
                        "AGY_CACHE_DIR" to "/tmp/hud-cache",
                        "AGY_STATUSLINE_DEBUG" to "1",
                    ),
                epochSeconds = 1795298400L,
            )
        HudRunner.run(arrayOf("statusline"), { sampleJson }, {}, envEnabled)
        assertEquals(1, envEnabled.appended.size)
        assertEquals("/tmp/hud-cache/payloads.jsonl", envEnabled.appended[0].first)
        assertTrue(envEnabled.appended[0].second.contains("2026-11-21T22:00:00Z"))

        val sentinelEnv =
            FakeHudEnvironment(
                envVars = mapOf("AGY_CACHE_DIR" to "/tmp/hud-cache"),
                existingFiles = setOf("/tmp/hud-cache/debug.on"),
            )
        HudRunner.run(arrayOf("statusline"), { sampleJson }, {}, sentinelEnv)
        assertEquals(1, sentinelEnv.appended.size)

        val failingOut = StringBuilder()
        val failingEnv =
            FakeHudEnvironment(
                envVars = mapOf("AGY_STATUSLINE_DEBUG" to "1"),
                throwOnAppend = true,
            )
        HudRunner.run(arrayOf("statusline"), { sampleJson }, { failingOut.append(it) }, failingEnv)
        assertTrue(failingOut.toString().contains("unknown"))
    }

    @Test
    fun routesSubcommandsCorrectly() {
        val payload = """{"agent_state":"working","cwd":"/workspace/agy","terminal_width":100}"""

        val defaultOut = StringBuilder()
        HudRunner.run(emptyArray(), { payload }, { defaultOut.append(it) }, FakeHudEnvironment())
        assertTrue(defaultOut.toString().contains("unknown"))
        assertTrue(defaultOut.toString().endsWith("\n"))

        val statusOut = StringBuilder()
        HudRunner.run(
            arrayOf("statusline"),
            { payload },
            { statusOut.append(it) },
            FakeHudEnvironment(envVars = mapOf("AGY_CLASSIC_MODE" to "1")),
        )
        assertTrue(statusOut.toString().contains("[RUN]"))
        assertTrue(statusOut.toString().contains("[MDL]"))

        val titleOut = StringBuilder()
        HudRunner.run(arrayOf("title"), { payload }, { titleOut.append(it) }, FakeHudEnvironment())
        assertEquals("⚙ working | agy\n", titleOut.toString())

        val helpOut = StringBuilder()
        HudRunner.run(arrayOf("--help"), { "" }, { helpOut.append(it) }, FakeHudEnvironment())
        assertTrue(helpOut.toString().contains("Usage: orbit-hud"))

        val unknownOut = StringBuilder()
        HudRunner.run(arrayOf("bogus"), { payload }, { unknownOut.append(it) }, FakeHudEnvironment())
        assertEquals("", unknownOut.toString())
        assertFalse(unknownOut.toString().contains("Usage:"))
    }

    @Test
    fun nowEnvOverrideDrivesIsoResetCountdown() {
        val payload =
            """{"agent_state":"idle","model":{"display_name":"Orchestrator (Neon)"},""" +
                """"quota":{"gemini-weekly":{"remaining_fraction":0.7,"reset_time":"2026-11-21T22:00:00.250Z"}},""" +
                """"terminal_width":120}"""
        val out = StringBuilder()
        HudRunner.run(
            args = arrayOf("statusline"),
            stdinProvider = { payload },
            stdoutConsumer = { out.append(it) },
            env =
                FakeHudEnvironment(
                    envVars = mapOf("AGY_STATUSLINE_NOW" to "1795212000"),
                    epochSeconds = 1L,
                ),
        )
        assertTrue(out.toString().contains("70%"))
        assertTrue(out.toString().contains("1d"))
    }
}
