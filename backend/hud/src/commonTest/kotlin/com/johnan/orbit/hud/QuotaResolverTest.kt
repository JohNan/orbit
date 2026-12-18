package com.johnan.orbit.hud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class QuotaResolverTest {
    private val baseBuckets =
        mapOf(
            "3p-5h" to QuotaBucket(remainingFraction = 0.25, resetInSeconds = 1800.0),
            "3p-weekly" to QuotaBucket(remainingFraction = 0.60, resetInSeconds = 100000.0),
            "gemini-5h" to QuotaBucket(remainingFraction = 0.80, resetInSeconds = 7200.0),
            "gemini-weekly" to QuotaBucket(remainingFraction = 0.90, resetInSeconds = 565200.0),
            "gemini-argon-wtu-weekly" to QuotaBucket(remainingFraction = 0.45, resetInSeconds = 200000.0),
        )

    @Test
    fun orchestratorNeonPrefersGenericGeminiOverThirdPartyAndArgon() {
        val payload =
            CliStatusPayload(
                model = ModelInfo(id = "orchestrator-neon", displayName = "Orchestrator (Neon)"),
                quota = baseBuckets,
            )
        val resolved = QuotaResolver.resolve(payload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-5h", resolved.fiveHour?.key)
        assertEquals(80, resolved.fiveHour?.remainingPercent)
        assertEquals("gemini-weekly", resolved.weekly?.key)
        assertEquals(90, resolved.weekly?.remainingPercent)
    }

    @Test
    fun orchestratorNeonUsesDedicatedNeonWeeklyWhenPresent() {
        val payload =
            CliStatusPayload(
                model = ModelInfo(id = "orchestrator-neon", displayName = "Orchestrator (Neon)"),
                quota =
                    baseBuckets +
                        mapOf(
                            "gemini-neon-wtu-weekly" to QuotaBucket(remainingFraction = 0.55, resetInSeconds = 3600.0),
                        ),
            )
        val resolved = QuotaResolver.resolve(payload, nowEpochSeconds = 1795212000L)
        assertNull(resolved.fiveHour)
        assertEquals("gemini-neon-wtu-weekly", resolved.weekly?.key)
        assertEquals(55, resolved.weekly?.remainingPercent)
    }

    @Test
    fun orchestratorCarbonAndHydrogenSelectGenericGemini() {
        val carbonPayload =
            CliStatusPayload(
                model = ModelInfo(id = "orchestrator-carbon", displayName = "Orchestrator (Carbon)"),
                quota = baseBuckets,
            )
        val hydrogenPayload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-4-hydrogen-high", displayName = "Gemini 4 Hydrogen (High)"),
                quota = baseBuckets,
            )
        val carbon = QuotaResolver.resolve(carbonPayload, nowEpochSeconds = 1795212000L)
        val hydrogen = QuotaResolver.resolve(hydrogenPayload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-5h", carbon.fiveHour?.key)
        assertEquals("gemini-weekly", carbon.weekly?.key)
        assertEquals("gemini-5h", hydrogen.fiveHour?.key)
        assertEquals("gemini-weekly", hydrogen.weekly?.key)
    }

    @Test
    fun geminiHeliumSelectsGenericGeminiWhenNoDedicatedBucket() {
        val payload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-helium-high", displayName = "Gemini Helium (High)"),
                quota =
                    baseBuckets +
                        mapOf(
                            "gemini-hydrogen-wtu-weekly" to QuotaBucket(remainingFraction = 0.30, resetInSeconds = 9000.0),
                        ),
            )
        val resolved = QuotaResolver.resolve(payload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-5h", resolved.fiveHour?.key)
        assertEquals("gemini-weekly", resolved.weekly?.key)
    }

    @Test
    fun geminiHeliumUsesDedicatedHeliumBucketAndDoesNotLeakToOtherSubfamilies() {
        val quotaWithHeliumWeekly =
            baseBuckets +
                mapOf(
                    "gemini-helium-wtu-weekly" to QuotaBucket(remainingFraction = 0.65, resetInSeconds = 4200.0),
                )
        val heliumPayload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-helium-high", displayName = "Gemini Helium (High)"),
                quota = quotaWithHeliumWeekly,
            )
        val helium = QuotaResolver.resolve(heliumPayload, nowEpochSeconds = 1795212000L)
        assertNull(helium.fiveHour)
        assertEquals("gemini-helium-wtu-weekly", helium.weekly?.key)
        assertEquals(65, helium.weekly?.remainingPercent)

        val neonPayload =
            CliStatusPayload(
                model = ModelInfo(id = "orchestrator-neon", displayName = "Orchestrator (Neon)"),
                quota = quotaWithHeliumWeekly,
            )
        val neon = QuotaResolver.resolve(neonPayload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-5h", neon.fiveHour?.key)
        assertEquals("gemini-weekly", neon.weekly?.key)

        val hydrogenPayload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-4-hydrogen-high", displayName = "Gemini 4 Hydrogen (High)"),
                quota = quotaWithHeliumWeekly,
            )
        val hydrogen = QuotaResolver.resolve(hydrogenPayload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-5h", hydrogen.fiveHour?.key)
        assertEquals("gemini-weekly", hydrogen.weekly?.key)

        val carbonPayload =
            CliStatusPayload(
                model = ModelInfo(id = "orchestrator-carbon", displayName = "Orchestrator (Carbon)"),
                quota = quotaWithHeliumWeekly,
            )
        val carbon = QuotaResolver.resolve(carbonPayload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-5h", carbon.fiveHour?.key)
        assertEquals("gemini-weekly", carbon.weekly?.key)

        val bothPayload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-helium-high", displayName = "Gemini Helium (High)"),
                quota =
                    quotaWithHeliumWeekly +
                        mapOf(
                            "gemini-helium-wtu-5h" to QuotaBucket(remainingFraction = 0.75, resetInSeconds = 3600.0),
                        ),
            )
        val both = QuotaResolver.resolve(bothPayload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-helium-wtu-5h", both.fiveHour?.key)
        assertEquals(75, both.fiveHour?.remainingPercent)
        assertEquals("gemini-helium-wtu-weekly", both.weekly?.key)
        assertEquals(65, both.weekly?.remainingPercent)

        val mixedFiveOnlyPayload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-helium-high", displayName = "Gemini Helium (High)"),
                quota =
                    linkedMapOf(
                        "gemini-helium-wtu-5h" to QuotaBucket(remainingFraction = 0.75, resetInSeconds = 3600.0),
                        "gemini-hydrogen-wtu-weekly" to QuotaBucket(remainingFraction = 0.30, resetInSeconds = 9000.0),
                        "gemini-weekly" to QuotaBucket(remainingFraction = 0.90, resetInSeconds = 565200.0),
                    ),
            )
        val mixedFiveOnly = QuotaResolver.resolve(mixedFiveOnlyPayload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-helium-wtu-5h", mixedFiveOnly.fiveHour?.key)
        assertEquals("gemini-weekly", mixedFiveOnly.weekly?.key)
    }

    @Test
    fun geminiArgonSelectsDedicatedArgonBuckets() {
        val weeklyOnlyPayload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-4-argon-high", displayName = "Gemini 4 Argon (High)"),
                quota = baseBuckets,
            )
        val weeklyOnly = QuotaResolver.resolve(weeklyOnlyPayload, nowEpochSeconds = 1795212000L)
        assertNull(weeklyOnly.fiveHour)
        assertEquals("gemini-argon-wtu-weekly", weeklyOnly.weekly?.key)

        val bothPayload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-4-argon-high", displayName = "Gemini 4 Argon (High)"),
                quota =
                    baseBuckets +
                        mapOf(
                            "gemini-argon-wtu-5h" to QuotaBucket(remainingFraction = 0.70, resetInSeconds = 5400.0),
                        ),
            )
        val both = QuotaResolver.resolve(bothPayload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-argon-wtu-5h", both.fiveHour?.key)
        assertEquals("gemini-argon-wtu-weekly", both.weekly?.key)
    }

    @Test
    fun claudeSonnetSelectsThirdPartyAndNeverLeaksGemini() {
        val withThirdParty =
            CliStatusPayload(
                model = ModelInfo(id = "claude-sonnet", displayName = "Claude Sonnet"),
                quota = baseBuckets,
            )
        val resolved = QuotaResolver.resolve(withThirdParty, nowEpochSeconds = 1795212000L)
        assertEquals("3p-5h", resolved.fiveHour?.key)
        assertEquals("3p-weekly", resolved.weekly?.key)

        val geminiOnly =
            CliStatusPayload(
                model = ModelInfo(id = "claude-sonnet", displayName = "Claude Sonnet"),
                quota =
                    mapOf(
                        "gemini-5h" to QuotaBucket(remainingFraction = 0.80),
                        "gemini-weekly" to QuotaBucket(remainingFraction = 0.90),
                    ),
            )
        val leakedCheck = QuotaResolver.resolve(geminiOnly, nowEpochSeconds = 1795212000L)
        assertNull(leakedCheck.fiveHour)
        assertNull(leakedCheck.weekly)
    }

    @Test
    fun unknownModelFallsBackToGenericGeminiWhenNoThirdParty() {
        val payload =
            CliStatusPayload(
                model = ModelInfo(id = "custom-experimental", displayName = "Custom Experimental"),
                quota =
                    mapOf(
                        "gemini-5h" to QuotaBucket(remainingFraction = 0.65),
                        "gemini-weekly" to QuotaBucket(remainingFraction = 0.75),
                        "gemini-argon-wtu-weekly" to QuotaBucket(remainingFraction = 0.40),
                    ),
            )
        val resolved = QuotaResolver.resolve(payload, nowEpochSeconds = 1795212000L)
        assertEquals("gemini-5h", resolved.fiveHour?.key)
        assertEquals("gemini-weekly", resolved.weekly?.key)
    }

    @Test
    fun zeroFractionAndDisabledAndResetFallbacks() {
        val payload =
            CliStatusPayload(
                model = ModelInfo(id = "gemini-4-hydrogen-high", displayName = "Gemini 4 Hydrogen (High)"),
                quota =
                    mapOf(
                        "gemini-5h" to QuotaBucket(remainingFraction = 0.0, resetInSeconds = 3600.4),
                        "gemini-hydrogen-wtu-weekly" to QuotaBucket(remainingFraction = 0.99, disabled = true),
                        "gemini-weekly" to
                            QuotaBucket(
                                remainingFraction = 0.50,
                                resetTime = "2026-11-21T22:00:00.250Z",
                            ),
                    ),
            )
        val resolved = QuotaResolver.resolve(payload, nowEpochSeconds = 1795212000L)
        val five = assertNotNull(resolved.fiveHour)
        val weekly = assertNotNull(resolved.weekly)

        assertEquals("gemini-5h", five.key)
        assertEquals(0, five.remainingPercent)
        assertEquals(3600L, five.resetSeconds)

        assertEquals("gemini-weekly", weekly.key)
        assertEquals(50, weekly.remainingPercent)
        assertEquals(86400L, weekly.resetSeconds)
        assertEquals("1d", QuotaResolver.formatReset(weekly.resetSeconds))
    }

    @Test
    fun formatResetAndShortFormatting() {
        val sixDaysThirteenHours = 6L * 86400L + 13L * 3600L + 15L * 60L
        assertEquals("6d 13h", QuotaResolver.formatReset(sixDaysThirteenHours))
        assertEquals("6d", QuotaResolver.formatResetShort(sixDaysThirteenHours))

        assertEquals("1h", QuotaResolver.formatReset(3600L))
        assertEquals("1h", QuotaResolver.formatResetShort(3600L))

        assertEquals("<1m", QuotaResolver.formatReset(45L))
        assertEquals("<1m", QuotaResolver.formatResetShort(45L))

        assertEquals("", QuotaResolver.formatReset(0L))
        assertEquals("", QuotaResolver.formatReset(null))
        assertEquals("", QuotaResolver.formatResetShort(-5L))
        assertEquals("", QuotaResolver.formatResetShort(null))
    }
}
