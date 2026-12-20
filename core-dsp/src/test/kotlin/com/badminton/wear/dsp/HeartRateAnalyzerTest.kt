package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HeartRateAnalyzerTest {

    @Test
    fun `computes avg, max, min BPM and 60s HR recovery across water breaks`() {
        val samples = listOf(
            HeartRatePoint(10_000L, 145),
            HeartRatePoint(50_000L, 168),
            // Break 1 starts at 60s (172 bpm) -> drops to 142 bpm at 120s (recovery = 30 bpm)
            HeartRatePoint(60_000L, 172),
            HeartRatePoint(90_000L, 155),
            HeartRatePoint(120_000L, 142),
            HeartRatePoint(150_000L, 138),
            // Back to play -> 176 bpm
            HeartRatePoint(220_000L, 176),
            // Break 2 starts at 240s (174 bpm) -> drops to 150 bpm at 300s (recovery = 24 bpm)
            HeartRatePoint(240_000L, 174),
            HeartRatePoint(270_000L, 160),
            HeartRatePoint(300_000L, 150)
        )

        val breaks = listOf(
            RestBreakInterval(startElapsedMs = 60_000L, endElapsedMs = 160_000L),
            RestBreakInterval(startElapsedMs = 240_000L, endElapsedMs = 310_000L)
        )

        val summary = HeartRateAnalyzer.analyze(samples, breaks)
        assertEquals(176, summary.maxBpm)
        assertEquals(138, summary.minBpm)
        assertEquals(2, summary.measuredBreakRecoveries)
        assertEquals(27, summary.hrRecoveryBpm) // (30 + 24) / 2
    }

    @Test
    fun `returns null HR recovery when no breaks are present`() {
        val samples = listOf(
            HeartRatePoint(10_000L, 140),
            HeartRatePoint(30_000L, 150)
        )
        val summary = HeartRateAnalyzer.analyze(samples, emptyList())
        assertEquals(145, summary.avgBpm)
        assertEquals(150, summary.maxBpm)
        assertNull(summary.hrRecoveryBpm)
        assertEquals(0, summary.measuredBreakRecoveries)
    }
}
