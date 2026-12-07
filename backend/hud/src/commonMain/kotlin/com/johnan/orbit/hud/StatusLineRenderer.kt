package com.johnan.orbit.hud

import kotlin.math.floor

data class StatusLineOptions(
    val classicMode: Boolean = false,
    val nowEpochSeconds: Long = 0L,
)

object StatusLineRenderer {
    private val CONTROL_CLEAN_REGEX = Regex("[\\u0000-\\u001F\\u007F]+")

    fun render(
        payload: CliStatusPayload,
        options: StatusLineOptions = StatusLineOptions(),
    ): String {
        val classic = options.classicMode
        val termWidth =
            payload.terminalWidth
                ?.takeIf { it.isFinite() }
                ?.toInt()
                ?.takeIf { it >= 1 }
                ?: 80
        val wrapWidth = if (termWidth >= 24) termWidth - 2 else termWidth

        val iconIdle = if (classic) "[IDLE]" else ""
        val iconThinking = if (classic) "[THINK]" else "󰟷"
        val iconWorking = if (classic) "[RUN]" else ""
        val iconTool = if (classic) "[TOOL]" else "󰒓"
        val iconReview = if (classic) "[REV]" else "󰍉"
        val iconInit = if (classic) "[INIT]" else ""
        val iconBlocked = if (classic) "[BLOCK]" else ""
        val iconError = if (classic) "[ERR]" else ""
        val iconModel = if (classic) "[MDL]" else "󰚩"
        val iconWorkers = if (classic) "[WRK]" else "󱙺"
        val iconCtx = if (classic) "[CTX]" else "󰘦"
        val iconReset = if (classic) "" else "󱎫"

        val statusIcon =
            if (payload.toolConfirmationPending == true) {
                "${AnsiText.FG_WARN}$iconBlocked${AnsiText.RESET}"
            } else {
                when (clean(payload.agentState).lowercase()) {
                    "idle", "ready" -> "${AnsiText.FG_READY}$iconIdle${AnsiText.RESET}"
                    "thinking" -> "${AnsiText.FG_THINKING}$iconThinking${AnsiText.RESET}"
                    "working", "running" -> "${AnsiText.FG_WORKING}$iconWorking${AnsiText.RESET}"
                    "tool_use" -> "${AnsiText.FG_WORKING}$iconTool${AnsiText.RESET}"
                    "reviewing" -> "${AnsiText.FG_THINKING}$iconReview${AnsiText.RESET}"
                    "authenticating", "initializing" -> "${AnsiText.FG_THINKING}$iconInit${AnsiText.RESET}"
                    "blocked" -> "${AnsiText.FG_CRIT}$iconBlocked${AnsiText.RESET}"
                    "error" -> "${AnsiText.FG_CRIT}$iconError${AnsiText.RESET}"
                    else -> "${AnsiText.FG_GRAY}$iconIdle${AnsiText.RESET}"
                }
            }

        val modelName = clean(payload.model?.displayName).ifEmpty { clean(payload.model?.id) }.ifEmpty { "unknown" }
        val modelFull = formatModel(iconModel, modelName)

        val activeSubagents = payload.subagents.orEmpty().count { it?.status == "running" || it?.status == "active" }
        val taskCount =
            payload.taskCount
                ?.takeIf { it.isFinite() }
                ?.toInt()
                ?.coerceAtLeast(0)
                ?: 0
        val workerCount = activeSubagents + taskCount
        val workersFull = if (workerCount > 0) "${AnsiText.FG_THINKING}$iconWorkers $workerCount${AnsiText.RESET}" else ""
        val workersCompact =
            when {
                workerCount <= 0 -> ""
                classic -> "${AnsiText.FG_THINKING}W:$workerCount${AnsiText.RESET}"
                else -> "${AnsiText.FG_THINKING}$iconWorkers$workerCount${AnsiText.RESET}"
            }

        val rawPct = payload.contextWindow?.usedPercentage?.takeIf { it.isFinite() } ?: 0.0
        val ctxPct = floor(rawPct).toInt().coerceIn(0, 100)
        val ctxColor =
            when {
                ctxPct >= 90 -> AnsiText.FG_CRIT
                ctxPct >= 75 -> AnsiText.FG_WARN
                else -> AnsiText.FG_GRAY
            }
        val ctxT0 = "${AnsiText.FG_GRAY}$iconCtx: $ctxColor${AnsiText.drawBar(ctxPct, 5)} $ctxPct%${AnsiText.RESET}"
        val ctxT1 = "${AnsiText.FG_GRAY}$iconCtx $ctxColor$ctxPct%${AnsiText.RESET}"
        val ctxT2 =
            if (classic) {
                "${AnsiText.FG_GRAY}C:$ctxColor$ctxPct%${AnsiText.RESET}"
            } else {
                "${AnsiText.FG_GRAY}$iconCtx$ctxColor$ctxPct%${AnsiText.RESET}"
            }

        val quotaPair = QuotaResolver.resolve(payload, options.nowEpochSeconds)
        val quotaT0 = buildQuotaComposite(quotaPair, tier = 0, classic = classic, iconReset = iconReset)
        val quotaT1 by lazy(LazyThreadSafetyMode.NONE) {
            buildQuotaComposite(quotaPair, tier = 1, classic = classic, iconReset = iconReset)
        }
        val quotaT2 by lazy(LazyThreadSafetyMode.NONE) {
            buildQuotaComposite(quotaPair, tier = 2, classic = classic, iconReset = iconReset)
        }
        val quotaT3 by lazy(LazyThreadSafetyMode.NONE) {
            buildQuotaComposite(quotaPair, tier = 3, classic = classic, iconReset = iconReset)
        }

        val left0 = AnsiText.joinSegments(" | ", statusIcon, modelFull, workersFull)
        val right0 = AnsiText.joinSegments(" | ", ctxT0, quotaT0)
        AnsiText.alignLeftRight(left0, right0, wrapWidth, minGap = 2)?.let { return it }

        val left1 = AnsiText.joinSegments(" | ", statusIcon, modelFull, workersCompact)
        val right1 = AnsiText.joinSegments(" | ", ctxT1, quotaT1)
        AnsiText.alignLeftRight(left1, right1, wrapWidth, minGap = 2)?.let { return it }

        val row1 =
            buildRow1Fallback(
                wrapWidth = wrapWidth,
                statusIcon = statusIcon,
                iconModel = iconModel,
                modelName = modelName,
                modelFull = modelFull,
                workerCount = workerCount,
                workersFull = workersFull,
                workersCompact = workersCompact,
            )

        val row2 =
            AnsiText.alignLeftRight(ctxT0, quotaT0, wrapWidth, minGap = 2)
                ?: AnsiText.alignLeftRight(ctxT1, quotaT1, wrapWidth, minGap = 2)
                ?: AnsiText.alignLeftRight(ctxT2, quotaT2, wrapWidth, minGap = 1)
                ?: AnsiText.alignLeftRight(ctxT2, quotaT3, wrapWidth, minGap = 1)
                ?: AnsiText.joinSegments(" ", ctxT2, quotaT3)

        return "$row1\n$row2"
    }

    private fun buildRow1Fallback(
        wrapWidth: Int,
        statusIcon: String,
        iconModel: String,
        modelName: String,
        modelFull: String,
        workerCount: Int,
        workersFull: String,
        workersCompact: String,
    ): String {
        if (workerCount > 0) {
            val baseLeft = AnsiText.joinSegments(" | ", statusIcon, modelFull)
            AnsiText.alignLeftRight(baseLeft, workersFull, wrapWidth, minGap = 1)?.let { return it }
            AnsiText.alignLeftRight(baseLeft, workersCompact, wrapWidth, minGap = 1)?.let { return it }

            val remModel =
                wrapWidth -
                    AnsiText.visibleLength(statusIcon) -
                    3 -
                    AnsiText.codePointCount(iconModel) -
                    1 -
                    1 -
                    AnsiText.visibleLength(workersCompact)
            if (remModel >= 4) {
                val truncatedLeft =
                    AnsiText.joinSegments(" | ", statusIcon, formatModel(iconModel, AnsiText.truncateText(modelName, remModel)))
                AnsiText.alignLeftRight(truncatedLeft, workersCompact, wrapWidth, minGap = 1)?.let { return it }
            }
        }

        val cand = AnsiText.joinSegments(" | ", statusIcon, modelFull)
        if (AnsiText.visibleLength(cand) <= wrapWidth) return cand

        val remModel = wrapWidth - AnsiText.visibleLength(statusIcon) - 3 - AnsiText.codePointCount(iconModel) - 1
        return if (remModel >= 2) {
            AnsiText.joinSegments(" | ", statusIcon, formatModel(iconModel, AnsiText.truncateText(modelName, remModel)))
        } else {
            statusIcon
        }
    }

    private fun formatModel(
        iconModel: String,
        name: String,
    ): String = "${AnsiText.FG_WORKING}$iconModel $name${AnsiText.RESET}"

    private fun buildQuotaComposite(
        pair: ResolvedQuotaPair,
        tier: Int,
        classic: Boolean,
        iconReset: String,
    ): String {
        if (pair.fiveHour == null && pair.weekly == null) {
            return "${AnsiText.FG_GRAY}N/A${AnsiText.RESET}"
        }
        val sep = if (tier <= 1) " | " else " "
        val seg5 =
            when {
                pair.fiveHour != null -> {
                    buildQuotaSegment("5H", pair.fiveHour, tier, classic, iconReset)
                }

                pair.weekly != null -> {
                    val naLabel = if (tier <= 0) "5H: N/A" else "5H:N/A"
                    "${AnsiText.FG_GRAY}$naLabel${AnsiText.RESET}"
                }

                else -> {
                    ""
                }
            }
        val segW =
            if (pair.weekly != null) {
                buildQuotaSegment("7D", pair.weekly, tier, classic, iconReset)
            } else {
                ""
            }
        return AnsiText.joinSegments(sep, seg5, segW)
    }

    private fun buildQuotaSegment(
        label: String,
        bucket: ResolvedQuotaBucket,
        tier: Int,
        classic: Boolean,
        iconReset: String,
    ): String {
        val pct = bucket.remainingPercent
        val color =
            when {
                pct <= 15 -> AnsiText.FG_CRIT
                pct <= 40 -> AnsiText.FG_WARN
                else -> AnsiText.FG_READY
            }
        return when (tier) {
            0 -> {
                val base = "${AnsiText.FG_GRAY}$label: $color$pct%${AnsiText.RESET}"
                val rst = QuotaResolver.formatReset(bucket.resetSeconds)
                when {
                    rst.isEmpty() -> base
                    classic -> "$base${AnsiText.FG_GRAY} $rst${AnsiText.RESET}"
                    else -> "$base${AnsiText.FG_GRAY} $iconReset $rst${AnsiText.RESET}"
                }
            }

            1 -> {
                val base = "${AnsiText.FG_GRAY}$label: $color$pct%${AnsiText.RESET}"
                val rst = QuotaResolver.formatResetShort(bucket.resetSeconds)
                if (rst.isEmpty()) base else "$base${AnsiText.FG_GRAY} $rst${AnsiText.RESET}"
            }

            2 -> {
                val base = "${AnsiText.FG_GRAY}$label:$color$pct%${AnsiText.RESET}"
                val rst = QuotaResolver.formatResetShort(bucket.resetSeconds)
                if (rst.isEmpty()) base else "$base${AnsiText.FG_GRAY}($rst)${AnsiText.RESET}"
            }

            else -> {
                "${AnsiText.FG_GRAY}$label:$color$pct%${AnsiText.RESET}"
            }
        }
    }

    private fun clean(value: String?): String = value?.replace(CONTROL_CLEAN_REGEX, " ")?.trim().orEmpty()
}
