package com.badminton.wear.dsp

/**
 * Timestamped heart rate sample recorded during a badminton session.
 */
data class HeartRatePoint(
    val elapsedSessionMs: Long,
    val bpm: Int
)

/**
 * Aggregated heart rate & post-rally/water-break recovery metrics.
 */
data class HeartRateSummary(
    val avgBpm: Int,
    val maxBpm: Int,
    val minBpm: Int,
    /** Average heart rate drop (bpm) within the first 60s of rest/water breaks (null if no break has HR data). */
    val hrRecoveryBpm: Int?,
    /** Number of rest breaks that contributed to [hrRecoveryBpm]. */
    val measuredBreakRecoveries: Int
)

/**
 * Pure Kotlin heart rate & HR-recovery analyzer.
 * Computes HR Recovery across rest/water breaks (e.g., sitting on the bench drinking water):
 * for each break >= 45 s, compares peak/start HR near break onset against the lowest/settled HR
 * around 60 s into the break (or at break end if shorter than 60 s).
 */
object HeartRateAnalyzer {

    private const val RECOVERY_WINDOW_MS = 60_000L
    private const val ONSET_TOLERANCE_MS = 15_000L

    fun analyze(
        samples: List<HeartRatePoint>,
        breaks: List<RestBreakInterval> = emptyList()
    ): HeartRateSummary {
        val valid = samples.filter { it.bpm > 0 }.sortedBy { it.elapsedSessionMs }
        if (valid.isEmpty()) {
            return HeartRateSummary(
                avgBpm = 0,
                maxBpm = 0,
                minBpm = 0,
                hrRecoveryBpm = null,
                measuredBreakRecoveries = 0
            )
        }

        val avg = valid.map { it.bpm }.average().toInt()
        val max = valid.maxOf { it.bpm }
        val min = valid.minOf { it.bpm }

        var recoverySum = 0
        var recoveryCount = 0

        for (brk in breaks) {
            if (brk.durationMs < RallyAnalyzer.DEFAULT_REST_BREAK_THRESHOLD_MS) continue

            // Find HR near break start [start - 15s, start + 10s]
            val startWindow = valid.filter {
                it.elapsedSessionMs in (brk.startElapsedMs - ONSET_TOLERANCE_MS)..(brk.startElapsedMs + 10_000L)
            }
            val startBpm = startWindow.maxOfOrNull { it.bpm } ?: continue

            // Target evaluation point: min(start + 60s, break end)
            val targetMs = minOf(brk.startElapsedMs + RECOVERY_WINDOW_MS, brk.endElapsedMs)
            val endWindow = valid.filter {
                it.elapsedSessionMs in (targetMs - ONSET_TOLERANCE_MS)..(targetMs + ONSET_TOLERANCE_MS)
            }
            val settledBpm = endWindow.minOfOrNull { it.bpm } ?: continue

            val drop = (startBpm - settledBpm).coerceAtLeast(0)
            recoverySum += drop
            recoveryCount++
        }

        val avgRecovery = if (recoveryCount > 0) recoverySum / recoveryCount else null
        return HeartRateSummary(
            avgBpm = avg,
            maxBpm = max,
            minBpm = min,
            hrRecoveryBpm = avgRecovery,
            measuredBreakRecoveries = recoveryCount
        )
    }
}
