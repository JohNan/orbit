package com.johnan.orbit.hud

import kotlin.math.floor

data class ResolvedQuotaBucket(
    val key: String,
    val remainingPercent: Int,
    val resetSeconds: Long?,
)

data class ResolvedQuotaPair(
    val fiveHour: ResolvedQuotaBucket?,
    val weekly: ResolvedQuotaBucket?,
)

object QuotaResolver {
    private val W5 = Regex("(^|[-_])5h$", RegexOption.IGNORE_CASE)
    private val WW = Regex("(^|[-_])(weekly|7d|wk)$", RegexOption.IGNORE_CASE)
    private val GEMINI_MODEL_REGEX = Regex("gemini|orchestrator")
    private val THIRD_PARTY_MODEL_REGEX =
        Regex("claude|sonnet|opus|haiku|gpt|openai|codex|anthropic|llama|mistral|deepseek|qwen|grok|\\bo[134]\\b")

    private val FAM_ARGON = Regex("argon", RegexOption.IGNORE_CASE)
    private val FAM_NEON = Regex("neon", RegexOption.IGNORE_CASE)
    private val FAM_CARBON = Regex("carbon", RegexOption.IGNORE_CASE)
    private val FAM_HELIUM = Regex("helium", RegexOption.IGNORE_CASE)
    private val FAM_HYDROGEN = Regex("hydrogen", RegexOption.IGNORE_CASE)
    private val FAM_GEMINI = Regex("^gemini", RegexOption.IGNORE_CASE)
    private val FAM_3P = Regex("^3p", RegexOption.IGNORE_CASE)

    private val EXC_ARGON = Regex("argon", RegexOption.IGNORE_CASE)
    private val EXC_ARGON_GEMINI = Regex("argon|gemini", RegexOption.IGNORE_CASE)
    private val EXC_ARGON_WTU = Regex("argon|wtu", RegexOption.IGNORE_CASE)
    private val EXC_ALL_SUBFAM = Regex("argon|neon|carbon|helium|hydrogen|wtu", RegexOption.IGNORE_CASE)
    private val EXC_NEON_OTHER = Regex("argon|carbon|helium|hydrogen|wtu", RegexOption.IGNORE_CASE)
    private val EXC_CARBON_OTHER = Regex("argon|neon|helium|hydrogen|wtu", RegexOption.IGNORE_CASE)
    private val EXC_HELIUM_OTHER = Regex("argon|neon|carbon|hydrogen|wtu", RegexOption.IGNORE_CASE)
    private val EXC_HYDROGEN_OTHER = Regex("argon|neon|carbon|helium|wtu", RegexOption.IGNORE_CASE)

    fun resolve(
        payload: CliStatusPayload,
        nowEpochSeconds: Long,
    ): ResolvedQuotaPair {
        val buckets =
            payload.quota
                ?.entries
                ?.mapNotNull { (key, bucket) ->
                    val frac = bucket?.remainingFraction
                    if (bucket != null && bucket.disabled != true && frac != null && frac.isFinite()) {
                        key to bucket
                    } else {
                        null
                    }
                }.orEmpty()

        if (buckets.isEmpty()) {
            return ResolvedQuotaPair(fiveHour = null, weekly = null)
        }

        val mkey = "${payload.model?.displayName.orEmpty()} ${payload.model?.id.orEmpty()}".lowercase()
        val (fiveEntry, weeklyEntry) =
            when {
                "argon" in mkey -> {
                    resolveSubfamily(buckets, FAM_ARGON, EXC_ALL_SUBFAM, null)
                }

                "neon" in mkey -> {
                    resolveSubfamily(buckets, FAM_NEON, EXC_NEON_OTHER, EXC_ARGON)
                }

                "carbon" in mkey -> {
                    resolveSubfamily(buckets, FAM_CARBON, EXC_CARBON_OTHER, EXC_ARGON)
                }

                "helium" in mkey -> {
                    resolveSubfamily(buckets, FAM_HELIUM, EXC_HELIUM_OTHER, EXC_ARGON)
                }

                "hydrogen" in mkey -> {
                    resolveSubfamily(buckets, FAM_HYDROGEN, EXC_HYDROGEN_OTHER, EXC_ARGON)
                }

                GEMINI_MODEL_REGEX.containsMatchIn(mkey) -> {
                    val five =
                        pick(buckets, W5, FAM_GEMINI, EXC_ALL_SUBFAM)
                            ?: pick(buckets, W5, FAM_GEMINI, EXC_ARGON)
                            ?: pick(buckets, W5, FAM_GEMINI, null)
                    val wk =
                        pick(buckets, WW, FAM_GEMINI, EXC_ALL_SUBFAM)
                            ?: pick(buckets, WW, FAM_GEMINI, EXC_ARGON)
                            ?: pick(buckets, WW, FAM_GEMINI, null)
                    five to wk
                }

                THIRD_PARTY_MODEL_REGEX.containsMatchIn(mkey) -> {
                    pick(buckets, W5, FAM_3P, EXC_ARGON_GEMINI) to pick(buckets, WW, FAM_3P, EXC_ARGON_GEMINI)
                }

                else -> {
                    val p5 = pick(buckets, W5, FAM_3P, EXC_ARGON_GEMINI)
                    val pw = pick(buckets, WW, FAM_3P, EXC_ARGON_GEMINI)
                    if (p5 == null && pw == null) {
                        val f5 = pick(buckets, W5, FAM_GEMINI, EXC_ARGON_WTU) ?: pick(buckets, W5, null, null)
                        val fw = pick(buckets, WW, FAM_GEMINI, EXC_ARGON_WTU) ?: pick(buckets, WW, null, null)
                        f5 to fw
                    } else {
                        p5 to pw
                    }
                }
            }

        return ResolvedQuotaPair(
            fiveHour = fiveEntry?.toResolved(nowEpochSeconds),
            weekly = weeklyEntry?.toResolved(nowEpochSeconds),
        )
    }

    fun formatReset(seconds: Long?): String {
        if (seconds == null || seconds <= 0L) return ""
        val d = seconds / 86400L
        val h = (seconds % 86400L) / 3600L
        val m = (seconds % 3600L) / 60L
        return when {
            d > 0L -> if (h == 0L) "${d}d" else "${d}d ${h}h"
            h > 0L -> if (m == 0L) "${h}h" else "${h}h ${m}m"
            m > 0L -> "${m}m"
            else -> "<1m"
        }
    }

    fun formatResetShort(seconds: Long?): String {
        if (seconds == null || seconds <= 0L) return ""
        val d = seconds / 86400L
        val h = (seconds % 86400L) / 3600L
        val m = (seconds % 3600L) / 60L
        return when {
            d > 0L -> "${d}d"
            h > 0L -> "${h}h"
            m > 0L -> "${m}m"
            else -> "<1m"
        }
    }

    private fun resolveSubfamily(
        buckets: List<Pair<String, QuotaBucket>>,
        famRegex: Regex,
        excOtherRegex: Regex,
        fbExcRegex: Regex?,
    ): Pair<Pair<String, QuotaBucket>?, Pair<String, QuotaBucket>?> {
        val f5 = pick(buckets, W5, famRegex, null)
        val fw = pick(buckets, WW, famRegex, null)
        return if (f5 == null && fw == null) {
            val five = pick(buckets, W5, FAM_GEMINI, excOtherRegex) ?: pick(buckets, W5, FAM_GEMINI, fbExcRegex)
            val wk = pick(buckets, WW, FAM_GEMINI, excOtherRegex) ?: pick(buckets, WW, FAM_GEMINI, fbExcRegex)
            five to wk
        } else if (f5 != null && fw == null) {
            f5 to (pick(buckets, WW, FAM_GEMINI, excOtherRegex) ?: pick(buckets, WW, FAM_GEMINI, EXC_ARGON))
        } else {
            f5 to fw
        }
    }

    private fun pick(
        buckets: List<Pair<String, QuotaBucket>>,
        winRegex: Regex,
        famRegex: Regex?,
        excRegex: Regex?,
    ): Pair<String, QuotaBucket>? =
        buckets.firstOrNull { (key, _) ->
            winRegex.containsMatchIn(key) &&
                (famRegex == null || famRegex.containsMatchIn(key)) &&
                (excRegex == null || !excRegex.containsMatchIn(key))
        }

    private fun Pair<String, QuotaBucket>.toResolved(nowEpochSeconds: Long): ResolvedQuotaBucket {
        val (key, bucket) = this
        val fraction = (bucket.remainingFraction ?: 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        val remainingPercent = floor(fraction * 100.0).toInt()
        val finiteResetSec = bucket.resetInSeconds?.takeIf { it.isFinite() && it > 0.0 }
        val resetSeconds =
            when {
                finiteResetSec != null -> {
                    floor(finiteResetSec).toLong()
                }

                !bucket.resetTime.isNullOrBlank() && nowEpochSeconds > 0L -> {
                    Iso8601Parser
                        .parseUtcEpochSeconds(bucket.resetTime)
                        ?.let { (it - nowEpochSeconds).takeIf { delta -> delta > 0L } }
                }

                else -> {
                    null
                }
            }
        return ResolvedQuotaBucket(
            key = key,
            remainingPercent = remainingPercent,
            resetSeconds = resetSeconds,
        )
    }
}
