package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.exp

class ShotClassificationAndRallyTest {

    private val stepNs = 5_000_000L // 200 Hz

    @Test
    fun `detects delicate soft net shot via jerk trigger path`() {
        val detector = BadmintonShotDetector(
            normalizer = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        )

        val startTs = 1_000_000_000L
        val impactTs = startTs + 180_000_000L
        var shot: ShotEventData? = null

        for (i in 0 until 60) {
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 20f) * (dtMs + 20f)) / (2f * 45f * 45f))
            // Crisp 3.4 G shuttle tap with high jerk (> 1500 m/s^3) but below 5.0 G power threshold
            val tapEnv = exp(-(dtMs * dtMs) / (2f * 4f * 4f))
            val tapMs2 = 28.0f * tapEnv

            val ax = 7.2f + 4f * swingEnv
            val ay = 2.0f + 3f * swingEnv
            val az = 6.2f - 8f * swingEnv - tapMs2

            detector.onGravity(ts, 7.2f, 2.0f, 6.2f) // underhand/low net stance
            detector.onLinearAcceleration(ts, 4f * swingEnv, 3f * swingEnv, -8f * swingEnv)
            detector.onAccelerometer(ts, ax, ay, az)?.let { shot = it }
            // Gentle wrist touch (~6.2 rad/s peak, ~3.5 rad/s pre-swing)
            detector.onGyroscope(ts, 6.2f * swingEnv, -2.5f * swingEnv, 1.0f * swingEnv)?.let { shot = it }
        }
        detector.flush()?.let { shot = it }

        assertNotNull(shot, "Soft net shot with sharp jerk impulse should be detected")
        assertEquals(ShotType.FOREHAND, shot!!.shotType)
        assertEquals(ShotHeight.UNDERHAND, shot!!.shotHeight)
        assertEquals(ShotCategory.NET, shot!!.shotCategory)
        assertEquals("FH NET", shot!!.detailedLabel())
        assertTrue(shot!!.peakAccelG < 5.0f, "Expected soft shot below 5 G power threshold, got ${shot!!.peakAccelG}")
    }

    @Test
    fun `distinguishes overhead smash vs clear vs drop`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)

        fun simulateOverhead(
            peakGyroX: Float,
            peakAccelG: Float,
            postImpactGravX: Float
        ): ShotEventData {
            val det = BadmintonShotDetector(norm)
            val startTs = 1_000_000_000L
            val impactTs = startTs + 180_000_000L
            var shot: ShotEventData? = null
            for (i in 0 until 60) {
                val ts = startTs + i * stepNs
                val dtMs = (ts - impactTs) / 1_000_000f
                val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 40f * 40f))
                val impactEnv = exp(-(dtMs * dtMs) / (2f * 7f * 7f))
                val gravX = if (dtMs <= 0f) -8.5f else -8.5f + ((dtMs / 15f).coerceIn(0f, 1f)) * (postImpactGravX - (-8.5f))
                val impactMs2 = peakAccelG * DetectorConfig.GRAVITY_MS2 * impactEnv

                det.onGravity(ts, gravX, 1.5f, 4.5f)
                det.onLinearAcceleration(ts, 8f * swingEnv, 8f * swingEnv, -40f * swingEnv)
                det.onAccelerometer(ts, gravX + 8f * swingEnv, 1.5f, 4.5f - 40f * swingEnv - impactMs2)?.let { shot = it }
                det.onGyroscope(ts, peakGyroX * swingEnv, -10f * swingEnv, 2f * swingEnv)?.let { shot = it }
            }
            det.flush()?.let { shot = it }
            return requireNotNull(shot)
        }

        // 1. Smash: high speed + steep downward arm plunge (gravX rises from -8.5 to -4.5)
        val smash = simulateOverhead(peakGyroX = 36f, peakAccelG = 12f, postImpactGravX = -4.5f)
        assertEquals(ShotCategory.SMASH, smash.shotCategory)
        assertEquals("FH SMASH", smash.detailedLabel())

        // 2. Clear: strong speed + arm stays high / lifts upward (gravX stays -8.8)
        val clear = simulateOverhead(peakGyroX = 30f, peakAccelG = 10f, postImpactGravX = -8.8f)
        assertEquals(ShotCategory.CLEAR, clear.shotCategory)
        assertEquals("FH CLEAR", clear.detailedLabel())

        // 3. Drop: gentle overhead touch (low angular speed)
        val drop = simulateOverhead(peakGyroX = 11f, peakAccelG = 5.5f, postImpactGravX = -7.5f)
        assertEquals(ShotCategory.DROP, drop.shotCategory)
        assertEquals("FH DROP", drop.detailedLabel())
    }

    @Test
    fun `shuttle type and string tension adjust estimated shuttle speed properly`() {
        val defaultCfg = DetectorConfig()
        assertEquals(1.65f, defaultCfg.effectiveShuttleMultiplier(), 0.0001f)

        val nylonCfg = DetectorConfig(shuttleType = ShuttleType.NYLON, stringTensionLbs = 24f)
        assertTrue(nylonCfg.effectiveShuttleMultiplier() < defaultCfg.effectiveShuttleMultiplier())

        val highTensionFeatherCfg = DetectorConfig(shuttleType = ShuttleType.FEATHER, stringTensionLbs = 28f)
        assertTrue(highTensionFeatherCfg.effectiveShuttleMultiplier() > defaultCfg.effectiveShuttleMultiplier())
    }

    @Test
    fun `rally analyzer segments rallies and computes tempo accurately`() {
        // Empty case
        val empty = RallyAnalyzer.analyze(emptyList())
        assertEquals(0, empty.totalRallies)
        assertEquals(0, empty.longestRallyShots)

        // Single shot
        val single = RallyAnalyzer.analyze(listOf(5_000L))
        assertEquals(1, single.totalRallies)
        assertEquals(1, single.longestRallyShots)

        // 3 rallies: [0, 1.5s, 3.0s, 4.5s] (4 shots), gap 12s, [16.5s, 18.0s] (2 shots), gap 10s, [28s, 29s, 30s, 31s, 32s] (5 shots)
        val timestamps = listOf(
            0L, 1_500L, 3_000L, 4_500L,
            16_500L, 18_000L,
            28_000L, 29_000L, 30_000L, 31_000L, 32_000L
        )
        val summary = RallyAnalyzer.analyze(timestamps.shuffled())
        assertEquals(3, summary.totalRallies)
        assertEquals(5, summary.longestRallyShots)
        assertEquals(11f / 3f, summary.avgShotsPerRally, 0.01f)
        // Active play = 4.5s + 1.5s + 4.0s = 10.0s -> tempo = 11 / 10 * 60 = 66 shots/min
        assertEquals(10.0f, summary.activePlaySeconds, 0.05f)
        assertEquals(66.0f, summary.rallyTempoShotsPerMin, 0.5f)
    }
}
