package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.exp

class PeakReconstructorTest {

    private val stepNs = 5_000_000L // 200 Hz

    @Test
    fun `parabolic sub-sample refinement recovers true inter-sample vertex`() {
        // Parabola y(t) = 100 - 4*(t - 0.3)^2 sampled at t = -1, 0, +1:
        // y(-1) = 93.24, y(0) = 99.64, y(1) = 98.04 -> true peak = 100.0
        val refined = PeakReconstructor.refineDiscretePeak(93.24f, 99.64f, 98.04f)
        assertEquals(100.0f, refined, 0.02f)
    }

    @Test
    fun `reconstructs rail-clipped parabolic gyroscope peak accurately`() {
        // True parabola: y(t) = 45 - 0.04 * t_ms^2, rail clipped at +/- 34.9 rad/s
        val rail = 34.9f
        val buf = ImuRingBuffer(64)
        for (i in 0 until 40) {
            val tMs = (i - 20) * 5f
            val trueVal = (45f - 0.04f * tMs * tMs).coerceAtLeast(0f)
            val clippedVal = trueVal.coerceIn(-rail, rail)
            buf.push(i * stepNs, clippedVal, 0f, 0f)
        }

        val reconstructed = PeakReconstructor.reconstructClippedAxisPeak(
            buffer = buf,
            axis = 0,
            startIdx = 0,
            endIdx = buf.size - 1,
            maxRange = rail
        )

        assertTrue(
            reconstructed in 42.5f..47.5f,
            "Expected reconstructed peak near 45.0 rad/s, got $reconstructed"
        )
    }

    @Test
    fun `detector compensates clipped smash gyro and flags wasSensorClipped`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val rail = 34.906586f

        // Detector with unclipped reference (unlimited range) vs realistic +/-2000 dps clipped sensor
        val unclippedRef = BadmintonShotDetector(
            normalizer = norm,
            config = DetectorConfig(gyroMaxRangeRadPerSec = 0f, accelMaxRangeMs2 = 0f)
        )
        val clippedDetector = BadmintonShotDetector(
            normalizer = norm,
            config = DetectorConfig(gyroMaxRangeRadPerSec = rail)
        )
        val naiveClippedDetector = BadmintonShotDetector(
            normalizer = norm,
            config = DetectorConfig(gyroMaxRangeRadPerSec = 0f) // clipping compensation disabled
        )

        val startTs = 1_000_000_000L
        val impactTs = startTs + 180_000_000L
        var refShot: ShotEventData? = null
        var compensatedShot: ShotEventData? = null
        var naiveShot: ShotEventData? = null

        for (i in 0 until 60) {
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 25f) * (dtMs + 25f)) / (2f * 32f * 32f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 8f * 8f))

            val trueGx = 44.0f * swingEnv // exceeds 34.9 rad/s rail!
            val trueGy = -14.0f * swingEnv
            val trueGz = 2.0f * swingEnv
            val clippedGx = trueGx.coerceIn(-rail, rail)

            val lax = 8f * swingEnv
            val lay = 10f * swingEnv
            val laz = -55f * swingEnv
            val impactMs2 = 13f * DetectorConfig.GRAVITY_MS2 * impactEnv
            val ax = -8.5f + lax + impactMs2 * 0.2f
            val ay = 1.5f + lay + impactMs2 * 0.2f
            val az = 4.6f + laz - impactMs2 * 0.95f

            unclippedRef.onGravity(ts, -8.5f, 1.5f, 4.6f)
            unclippedRef.onLinearAcceleration(ts, lax, lay, laz)
            unclippedRef.onAccelerometer(ts, ax, ay, az)?.let { refShot = it }
            unclippedRef.onGyroscope(ts, trueGx, trueGy, trueGz)?.let { refShot = it }

            clippedDetector.onGravity(ts, -8.5f, 1.5f, 4.6f)
            clippedDetector.onLinearAcceleration(ts, lax, lay, laz)
            clippedDetector.onAccelerometer(ts, ax, ay, az)?.let { compensatedShot = it }
            clippedDetector.onGyroscope(ts, clippedGx, trueGy, trueGz)?.let { compensatedShot = it }

            naiveClippedDetector.onGravity(ts, -8.5f, 1.5f, 4.6f)
            naiveClippedDetector.onLinearAcceleration(ts, lax, lay, laz)
            naiveClippedDetector.onAccelerometer(ts, ax, ay, az)?.let { naiveShot = it }
            naiveClippedDetector.onGyroscope(ts, clippedGx, trueGy, trueGz)?.let { naiveShot = it }
        }
        unclippedRef.flush()?.let { refShot = it }
        clippedDetector.flush()?.let { compensatedShot = it }
        naiveClippedDetector.flush()?.let { naiveShot = it }

        assertNotNull(refShot)
        assertNotNull(compensatedShot)
        assertNotNull(naiveShot)

        assertFalse(refShot!!.wasSensorClipped)
        assertTrue(compensatedShot!!.wasSensorClipped, "Clipped smash must set wasSensorClipped = true")

        // Compensated speed must be significantly closer to true unclipped speed than naive clipped speed
        val compensatedError = kotlin.math.abs(compensatedShot!!.swingSpeedKmh - refShot!!.swingSpeedKmh)
        val naiveError = kotlin.math.abs(naiveShot!!.swingSpeedKmh - refShot!!.swingSpeedKmh)
        assertTrue(
            compensatedError < naiveError,
            "Compensated error ($compensatedError km/h) should be smaller than naive error ($naiveError km/h)"
        )
        assertTrue(
            compensatedShot!!.swingSpeedKmh > naiveShot!!.swingSpeedKmh + 8f,
            "Compensated speed (${compensatedShot!!.swingSpeedKmh}) should meaningfully recover lost clipped peak over naive (${naiveShot!!.swingSpeedKmh})"
        )
    }
}
