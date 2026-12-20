package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sin

class RestBreakAndDrinkingTest {

    @Test
    fun `detects automatic water breaks of at least 45s while keeping short point pauses separate`() {
        // Rally 1: 0s..6s (4 shots)
        // Short pause between points: 14s (6s -> 20s)
        // Rally 2: 20s..25s (3 shots)
        // Water break on bench: 95s (25s -> 120s)
        // Rally 3: 120s..124s (3 shots)
        val timestampsMs = listOf(
            0L, 2_000L, 4_000L, 6_000L,
            20_000L, 22_500L, 25_000L,
            120_000L, 122_000L, 124_000L
        )

        val summary = RallyAnalyzer.analyze(
            elapsedShotTimestampsMs = timestampsMs,
            totalSessionDurationMs = 130_000L
        )

        assertEquals(3, summary.totalRallies)
        assertEquals(1, summary.breakCount)
        assertEquals(95.0f, summary.totalBreakSeconds, 0.1f)
        assertEquals(14.0f, summary.betweenRallyPauseSeconds, 0.1f)
        assertEquals(15.0f, summary.activePlaySeconds, 0.1f)
        assertEquals(25_000L, summary.breaks.first().startElapsedMs)
        assertEquals(120_000L, summary.breaks.first().endElapsedMs)
    }

    @Test
    fun `merges overlapping manual and automatic breaks without double counting`() {
        val timestampsMs = listOf(10_000L, 12_000L, 130_000L, 132_000L)
        val manualBreak = RestBreakInterval(
            startElapsedMs = 20_000L,
            endElapsedMs = 115_000L,
            isManual = true
        )

        val summary = RallyAnalyzer.analyze(
            elapsedShotTimestampsMs = timestampsMs,
            manualBreaks = listOf(manualBreak)
        )

        assertEquals(1, summary.breakCount)
        assertTrue(summary.breaks.first().isManual)
        assertEquals(118.0f, summary.totalBreakSeconds, 0.1f)
    }

    @Test
    fun `drinking water from a bottle and placing it on bench does not trigger false shots`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )
        val stepNs = 5_000_000L // 200 Hz
        val detected = mutableListOf<ShotEventData>()

        // Simulate 4 seconds: lift bottle to mouth, tilt wrist to drink (~1.8 rad/s),
        // lower bottle, and set it down on bench with a gentle 2.8 G tap
        for (i in 0 until 800) {
            val ts = 1_000_000_000L + i * stepNs
            val tSec = i * 0.005f
            val liftWave = sin(PI * tSec / 1.5).toFloat().coerceAtLeast(0f)
            val benchTap = if (i in 620..622) 18.0f else 0f // ~2.8 G combined tap

            val gravX = -3.0f * liftWave + 4.0f * (1f - liftWave)
            val gravY = 2.0f
            val gravZ = 8.0f
            val lax = 1.5f * liftWave
            val lay = 0.8f * liftWave
            val laz = 2.0f * liftWave + benchTap
            val gx = 1.8f * liftWave
            val gy = 1.2f * liftWave
            val gz = 0.5f * liftWave

            detector.onGravity(ts, gravX, gravY, gravZ)
            detector.onLinearAcceleration(ts, lax, lay, laz)
            detector.onAccelerometer(ts, gravX + lax, gravY + lay, gravZ + laz)?.let { detected.add(it) }
            detector.onGyroscope(ts, gx, gy, gz)?.let { detected.add(it) }
        }
        detector.flush()?.let { detected.add(it) }

        assertEquals(0, detected.size, "Drinking water and setting bottle down must not trigger shots")
    }
}
