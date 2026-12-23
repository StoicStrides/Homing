package app.homing.location

/**
 * A plain summary of how location sharing has been working, for the diagnostics page.
 * It contains counts and timings only, never positions, so it's safe to copy and share.
 */
data class DiagnosticsSummary(
    val periodHours: Int,
    val fixes: Int,
    val bySource: Map<String, Int>,
    val medianAccuracyM: Int?,
    val longestGapMinutes: Int,
    val gapsOver30Min: Int,
    val restartsByWatchdog: Int,
    val serviceStarts: Int,
    val rejectedJumps: Int,
    val rejectedDrift: Int = 0,
) {
    fun asText(): String = buildString {
        appendLine("Homing diagnostics, last $periodHours h")
        appendLine("Location updates: $fixes (" + bySource.entries.joinToString { "${it.key} ${it.value}" } + ")")
        appendLine("Typical accuracy: " + (medianAccuracyM?.let { "$it m" } ?: "no data"))
        appendLine("Longest gap: $longestGapMinutes min; gaps over 30 min: $gapsOver30Min")
        appendLine("Sharing started: $serviceStarts; restarted by watchdog: $restartsByWatchdog")
        appendLine("GPS glitches ignored: $rejectedJumps")
        append("Rough readings ignored while still or at known false spots: $rejectedDrift")
    }

    companion object {
        /**
         * [points] are (time, accuracy, source) for this phone, oldest first. [events] are diagnostic
         * event kinds with their times. Gaps are only counted while sharing was on and not paused,
         * so [pausedSpans] (start, end) are left out.
         */
        fun from(
            now: Long,
            periodHours: Int,
            points: List<Triple<Long, Float, String>>,
            events: List<Pair<Long, String>>,
            pausedSpans: List<Pair<Long, Long>> = emptyList(),
        ): DiagnosticsSummary {
            val since = now - periodHours * 3_600_000L
            val inPeriod = points.filter { it.first >= since }.sortedBy { it.first }
            val accuracies = inPeriod.map { it.second }.sorted()
            val gaps = inPeriod.zipWithNext { a, b -> a.first to b.first }
                .map { (start, end) -> (end - start) - pausedOverlap(start, end, pausedSpans) }
            val recentEvents = events.filter { it.first >= since }.map { it.second }
            return DiagnosticsSummary(
                periodHours = periodHours,
                fixes = inPeriod.size,
                bySource = inPeriod.groupingBy { it.third }.eachCount().toSortedMap(),
                medianAccuracyM = accuracies.takeIf { it.isNotEmpty() }?.let { it[it.size / 2].toInt() },
                longestGapMinutes = ((gaps.maxOrNull() ?: 0L) / 60_000).toInt(),
                gapsOver30Min = gaps.count { it > 30 * 60_000L },
                restartsByWatchdog = recentEvents.count { it == EVENT_WATCHDOG_RESTART },
                serviceStarts = recentEvents.count { it == EVENT_SERVICE_START },
                rejectedJumps = recentEvents.count { it == EVENT_REJECTED_JUMP },
                rejectedDrift = recentEvents.count { it == EVENT_REJECTED_DRIFT },
            )
        }

        private fun pausedOverlap(start: Long, end: Long, spans: List<Pair<Long, Long>>): Long =
            spans.sumOf { (ps, pe) -> (minOf(end, pe) - maxOf(start, ps)).coerceAtLeast(0) }

        const val EVENT_SERVICE_START = "service_start"
        const val EVENT_WATCHDOG_RESTART = "watchdog_restart"
        const val EVENT_REJECTED_JUMP = "rejected_jump"
        const val EVENT_REJECTED_DRIFT = "rejected_drift"
        const val EVENT_PAUSED = "paused"
        const val EVENT_RESUMED = "resumed"
    }
}
