package com.badminton.wear.dsp

/**
 * A detected or manually paused rest break (e.g., sitting on the bench and drinking water)
 * during a badminton session.
 */
data class RestBreakInterval(
    val startElapsedMs: Long,
    val endElapsedMs: Long,
    val durationMs: Long = (endElapsedMs - startElapsedMs).coerceAtLeast(0L),
    val isManual: Boolean = false
)

/**
 * Aggregated rally & rest-break structure computed from shot timestamps in a match or drill session.
 */
data class RallySummary(
    val totalRallies: Int,
    val avgShotsPerRally: Float,
    val longestRallyShots: Int,
    val activePlaySeconds: Float,
    val rallyTempoShotsPerMin: Float,
    val breakCount: Int = 0,
    val totalBreakSeconds: Float = 0f,
    val betweenRallyPauseSeconds: Float = 0f,
    val breaks: List<RestBreakInterval> = emptyList()
)

/**
 * Pure Kotlin rally and rest-break segmentation engine.
 *
 * Distinguishes three distinct session phases:
 * 1. **Active Rally**: consecutive shots separated by <= [maxInterShotGapMs] (default 5.5 s).
 * 2. **Between-Rally Pause**: short pauses between points (`maxInterShotGapMs < gap < minBreakGapMs`).
 * 3. **Rest / Water Break**: extended inactivity (`gap >= minBreakGapMs`, default 45 s) or explicit
 *    manual pause intervals, excluded from active play tempo.
 */
object RallyAnalyzer {

    const val DEFAULT_MAX_INTER_SHOT_GAP_MS: Long = 5_500L
    const val DEFAULT_REST_BREAK_THRESHOLD_MS: Long = 45_000L

    fun analyze(
        elapsedShotTimestampsMs: List<Long>,
        maxInterShotGapMs: Long = DEFAULT_MAX_INTER_SHOT_GAP_MS,
        minBreakGapMs: Long = DEFAULT_REST_BREAK_THRESHOLD_MS,
        totalSessionDurationMs: Long? = null,
        manualBreaks: List<RestBreakInterval> = emptyList()
    ): RallySummary {
        if (elapsedShotTimestampsMs.isEmpty()) {
            val cleanedManual = mergeOverlappingBreaks(manualBreaks)
            val totalManualBreakMs = cleanedManual.sumOf { it.durationMs }
            return RallySummary(
                totalRallies = 0,
                avgShotsPerRally = 0f,
                longestRallyShots = 0,
                activePlaySeconds = 0f,
                rallyTempoShotsPerMin = 0f,
                breakCount = cleanedManual.size,
                totalBreakSeconds = totalManualBreakMs / 1000f,
                betweenRallyPauseSeconds = 0f,
                breaks = cleanedManual
            )
        }

        val sorted = elapsedShotTimestampsMs.sorted()
        var totalRallies = 1
        var currentRallyShots = 1
        var longestRallyShots = 1
        var currentRallyStartMs = sorted.first()
        var prevTsMs = sorted.first()
        var activePlayMs = 0L
        var betweenRallyPauseMs = 0L
        val detectedBreaks = mutableListOf<RestBreakInterval>()

        for (i in 1 until sorted.size) {
            val ts = sorted[i]
            val gap = (ts - prevTsMs).coerceAtLeast(0L)
            if (gap > maxInterShotGapMs) {
                // Close previous rally (add nominal 1.2 s for single-shot rally)
                val rallyDur = (prevTsMs - currentRallyStartMs).coerceAtLeast(1_200L)
                activePlayMs += rallyDur
                if (currentRallyShots > longestRallyShots) {
                    longestRallyShots = currentRallyShots
                }

                if (gap >= minBreakGapMs) {
                    detectedBreaks.add(
                        RestBreakInterval(
                            startElapsedMs = prevTsMs,
                            endElapsedMs = ts,
                            durationMs = gap,
                            isManual = false
                        )
                    )
                } else {
                    betweenRallyPauseMs += gap
                }

                totalRallies++
                currentRallyShots = 1
                currentRallyStartMs = ts
            } else {
                currentRallyShots++
            }
            prevTsMs = ts
        }

        // Finalize last rally
        activePlayMs += (prevTsMs - currentRallyStartMs).coerceAtLeast(1_200L)
        if (currentRallyShots > longestRallyShots) {
            longestRallyShots = currentRallyShots
        }

        // Check trailing rest break at the end of session (e.g. player sat down before hitting Stop)
        if (totalSessionDurationMs != null && totalSessionDurationMs > prevTsMs) {
            val trailingGap = totalSessionDurationMs - prevTsMs
            if (trailingGap >= minBreakGapMs) {
                detectedBreaks.add(
                    RestBreakInterval(
                        startElapsedMs = prevTsMs,
                        endElapsedMs = totalSessionDurationMs,
                        durationMs = trailingGap,
                        isManual = false
                    )
                )
            }
        }

        // Merge any explicit manual breaks with auto-detected breaks without double-counting
        val mergedBreaks = mergeOverlappingBreaks(manualBreaks + detectedBreaks)
        val totalBreakMs = mergedBreaks.sumOf { it.durationMs }

        val activePlaySec = activePlayMs / 1000f
        val avgShots = sorted.size.toFloat() / totalRallies.toFloat()
        val tempo = if (activePlaySec > 0f) (sorted.size.toFloat() / activePlaySec) * 60f else 0f

        return RallySummary(
            totalRallies = totalRallies,
            avgShotsPerRally = avgShots,
            longestRallyShots = longestRallyShots,
            activePlaySeconds = activePlaySec,
            rallyTempoShotsPerMin = tempo,
            breakCount = mergedBreaks.size,
            totalBreakSeconds = totalBreakMs / 1000f,
            betweenRallyPauseSeconds = betweenRallyPauseMs / 1000f,
            breaks = mergedBreaks
        )
    }

    private fun mergeOverlappingBreaks(intervals: List<RestBreakInterval>): List<RestBreakInterval> {
        val valid = intervals
            .filter { it.endElapsedMs > it.startElapsedMs }
            .sortedBy { it.startElapsedMs }
        if (valid.isEmpty()) return emptyList()

        val result = mutableListOf<RestBreakInterval>()
        var current = valid.first()
        for (i in 1 until valid.size) {
            val next = valid[i]
            if (next.startElapsedMs <= current.endElapsedMs) {
                val mergedStart = minOf(current.startElapsedMs, next.startElapsedMs)
                val mergedEnd = maxOf(current.endElapsedMs, next.endElapsedMs)
                current = RestBreakInterval(
                    startElapsedMs = mergedStart,
                    endElapsedMs = mergedEnd,
                    durationMs = mergedEnd - mergedStart,
                    isManual = current.isManual || next.isManual
                )
            } else {
                result.add(current)
                current = next
            }
        }
        result.add(current)
        return result
    }
}
