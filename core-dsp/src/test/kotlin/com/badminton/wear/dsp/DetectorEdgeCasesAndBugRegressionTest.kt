package com.badminton.wear.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.exp

class DetectorEdgeCasesAndBugRegressionTest {

    private val stepNs = 5_000_000L // 200 Hz

    @Test
    fun `batched FIFO delivery where gyro batch leads accel batch still captures full peak and promotes soft trigger`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val detector = BadmintonShotDetector(norm)

        val startTs = 1_000_000_000L
        val impactTs = startTs + 180_000_000L // i = 36

        // Synthesize a strong 12 G overhead smash where rising edge crosses soft jerk threshold at i=34 (~3.5 G)
        // and peaks at i=36 (~12 G).
        data class Sample(
            val ts: Long,
            val ax: Float, val ay: Float, val az: Float,
            val gx: Float, val gy: Float, val gz: Float,
            val gravX: Float
        )

        val samples = (0 until 60).map { i ->
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 20f) * (dtMs + 20f)) / (2f * 35f * 35f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 6f * 6f))
            val gravX = if (dtMs <= 0f) -8.5f else -8.5f + ((dtMs / 15f).coerceIn(0f, 1f)) * 4.0f
            val impactMs2 = 12f * DetectorConfig.GRAVITY_MS2 * impactEnv
            Sample(
                ts = ts,
                ax = gravX + 8f * swingEnv + impactMs2 * 0.2f,
                ay = 1.5f + 8f * swingEnv,
                az = 4.6f - 40f * swingEnv - impactMs2 * 0.95f,
                gx = 32f * swingEnv,
                gy = -12f * swingEnv,
                gz = 2f * swingEnv,
                gravX = gravX
            )
        }

        // Simulate realistic Wear OS FIFO batching:
        // Batch 1: ACC samples 0..34 (stops right on the rising edge, triggering pendingImpact)
        // Batch 2: GYR samples 0..42 (leads ACC by 40 ms — already past triggerTs + 15 ms!)
        // Batch 3: ACC samples 35..59 (contains the true 12 G peak at i=36!)
        // Batch 4: GYR samples 43..59
        val detected = mutableListOf<ShotEventData>()
        for (i in 0..34) {
            val s = samples[i]
            detector.onGravity(s.ts, s.gravX, 1.5f, 4.6f)
            detector.onAccelerometer(s.ts, s.ax, s.ay, s.az)?.let { detected.add(it) }
        }
        for (i in 0..42) {
            val s = samples[i]
            detector.onGyroscope(s.ts, s.gx, s.gy, s.gz)?.let { detected.add(it) }
        }
        for (i in 35 until 60) {
            val s = samples[i]
            detector.onGravity(s.ts, s.gravX, 1.5f, 4.6f)
            detector.onAccelerometer(s.ts, s.ax, s.ay, s.az)?.let { detected.add(it) }
        }
        for (i in 43 until 60) {
            val s = samples[i]
            detector.onGyroscope(s.ts, s.gx, s.gy, s.gz)?.let { detected.add(it) }
        }
        detector.flush()?.let { detected.add(it) }

        assertEquals(1, detected.size, "Expected 1 smash shot")
        val shot = detected.first()
        assertTrue(
            shot.peakAccelG >= 10.0f,
            "Gyro batch leading accel batch must not finalize before true accel peak arrives (got ${shot.peakAccelG} G)"
        )
        assertEquals(ShotCategory.SMASH, shot.shotCategory)
    }

    @Test
    fun `updateSettings resets gyro bias when hand or crown orientation changes`() {
        val rightNorm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val detector = BadmintonShotDetector(rightNorm)

        // Calibrate static gyro bias (+0.20 rad/s on X) in RIGHT / CROWN_RIGHT frame
        var ts = 1_000_000_000L
        for (i in 0 until 100) {
            detector.onAccelerometer(ts, 0f, 0f, DetectorConfig.GRAVITY_MS2)
            detector.onGyroscope(ts, 0.20f, -0.10f, 0.05f)
            ts += stepNs
        }
        assertTrue(detector.isGyroCalibrated)
        assertTrue(detector.gyroBiasNormRadPerSec > 0.20f)

        // Switch to LEFT / CROWN_LEFT (which flips canonical gyro X and Z signs!)
        detector.updateSettings(
            CoordinateNormalizer(RacketHand.LEFT, CrownOrientation.CROWN_LEFT),
            DetectorConfig()
        )

        assertFalse(
            detector.isGyroCalibrated,
            "Changing hand/crown orientation must invalidate stale gyro bias from the previous frame"
        )
        assertEquals(0f, detector.gyroBiasNormRadPerSec, 1e-5f)
    }

    @Test
    fun `reconstructClippedAxisPeak does not distort curvature when entry sample has opposite sign`() {
        // Rapid reversal from negative backswing (-12 rad/s) through zero to clipped positive smash (+34.9 rail, true +44)
        val rail = 34.9f
        val buf = ImuRingBuffer(64)
        // Samples:
        // 0: -12.0, 1: +25.0, 2: +34.9, 3: +34.9, 4: +34.9, 5: +28.0, 6: +16.0
        val vals = floatArrayOf(-12.0f, 25.0f, rail, rail, rail, 28.0f, 16.0f)
        for (i in vals.indices) {
            buf.push(i * stepNs, vals[i], 0f, 0f)
        }

        // Compare against a purely symmetric positive exit-only reference (where entry is 0f)
        val refBuf = ImuRingBuffer(64)
        val refVals = floatArrayOf(0.0f, 25.0f, rail, rail, rail, 28.0f, 16.0f)
        for (i in refVals.indices) {
            refBuf.push(i * stepNs, refVals[i], 0f, 0f)
        }

        val reconWithNegEntry = PeakReconstructor.reconstructClippedAxisPeak(buf, 0, 0, vals.lastIndex, rail)
        val reconRef = PeakReconstructor.reconstructClippedAxisPeak(refBuf, 0, 0, refVals.lastIndex, rail)

        assertEquals(
            reconRef,
            reconWithNegEntry,
            0.01f,
            "Negative opposite-sign sample before clipping must not be folded via abs() into the positive parabola fit"
        )
    }

    @Test
    fun `rail clipping substitution preserves sign and does not overwrite opposite-polarity rail samples`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val rail = 34.906586f

        fun runCase(negSpikeValue: Float): ShotEventData {
            val detector = BadmintonShotDetector(norm, DetectorConfig(gyroMaxRangeRadPerSec = rail))
            val startTs = 1_000_000_000L
            val impactTs = startTs + 180_000_000L // i = 36
            var shot: ShotEventData? = null

            for (i in 0 until 60) {
                val ts = startTs + i * stepNs
                val dtMs = (ts - impactTs) / 1_000_000f
                val swingEnv = exp(-((dtMs + 20f) * (dtMs + 20f)) / (2f * 30f * 30f))
                val impactEnv = exp(-(dtMs * dtMs) / (2f * 7f * 7f))

                // Inject a single negative spike at i=26 (-50ms before impact) while true positive plateau is around i=30..34
                val gx = if (i == 26) negSpikeValue else (43f * swingEnv).coerceIn(-rail, rail)
                val gy = -12f * swingEnv
                val gz = 2f * swingEnv

                // Strong -Z wrist linear accel at i=26: if -rail were wrongly flipped to +reconGx (~+43),
                // (omega x r)_z would flip from +23 to -23 and constructively add to v_wrist_z, inflating peak speed!
                val laz = if (i == 26) -120f else -40f * swingEnv
                val impactMs2 = 12f * DetectorConfig.GRAVITY_MS2 * impactEnv

                detector.onGravity(ts, -8.5f, 1.5f, 4.6f)
                detector.onLinearAcceleration(ts, 5f * swingEnv, 5f * swingEnv, laz)
                detector.onAccelerometer(ts, -8.5f + 5f * swingEnv, 1.5f + 5f * swingEnv, 4.6f + laz - impactMs2)?.let { shot = it }
                detector.onGyroscope(ts, gx, gy, gz)?.let { shot = it }
            }
            detector.flush()?.let { shot = it }
            return requireNotNull(shot)
        }

        val withNegRail = runCase(negSpikeValue = -rail)
        val withJustBelowNegRail = runCase(negSpikeValue = -rail * 0.95f)

        assertTrue(withNegRail.wasSensorClipped)
        assertEquals(
            withJustBelowNegRail.swingSpeedKmh,
            withNegRail.swingSpeedKmh,
            1.5f,
            "Opposite-polarity rail sample must not be overwritten with positive reconGx"
        )
    }

    @Test
    fun `un-interleaved 750 ms hardware FIFO batches in either ACC-first or GYR-first order match streaming detection`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val startTs = 2_000_000_000L
        val batchSamples = 150 // 750 ms @ 200 Hz (matches BadmintonTrackingService.TARGET_FIFO_LATENCY_US)
        // Place shot early in the 750 ms batch (t = 160 ms, i = 32):
        // With the old 64-sample (320 ms) ring buffer, samples at i=32 were evicted before the 150-sample batch finished.
        val impactTs = startTs + 160_000_000L

        data class Sample(
            val ts: Long,
            val ax: Float, val ay: Float, val az: Float,
            val lax: Float, val lay: Float, val laz: Float,
            val gx: Float, val gy: Float, val gz: Float,
            val gravX: Float, val gravY: Float, val gravZ: Float
        )

        val samples = (0 until batchSamples).map { i ->
            val ts = startTs + i * stepNs
            val dtMs = (ts - impactTs) / 1_000_000f
            val swingEnv = exp(-((dtMs + 20f) * (dtMs + 20f)) / (2f * 35f * 35f))
            val impactEnv = exp(-(dtMs * dtMs) / (2f * 7f * 7f))
            val gravX = if (dtMs <= 0f) -8.5f else -8.5f + ((dtMs / 15f).coerceIn(0f, 1f)) * 3.5f
            val gravY = 1.5f
            val gravZ = 4.6f
            val lax = 8f * swingEnv
            val lay = 10f * swingEnv
            val laz = -48f * swingEnv
            val impactMs2 = 12f * DetectorConfig.GRAVITY_MS2 * impactEnv
            Sample(
                ts = ts,
                ax = gravX + lax + impactMs2 * 0.2f,
                ay = gravY + lay,
                az = gravZ + laz - impactMs2 * 0.95f,
                lax = lax,
                lay = lay,
                laz = laz,
                gx = 31f * swingEnv,
                gy = -13f * swingEnv,
                gz = 2.5f * swingEnv,
                gravX = gravX,
                gravY = gravY,
                gravZ = gravZ
            )
        }

        // Reference: interleaved streaming delivery
        val streamingDetector = BadmintonShotDetector(norm)
        val streamingShots = mutableListOf<ShotEventData>()
        for (s in samples) {
            streamingDetector.onGravity(s.ts, s.gravX, s.gravY, s.gravZ)
            streamingDetector.onLinearAcceleration(s.ts, s.lax, s.lay, s.laz)
            streamingDetector.onAccelerometer(s.ts, s.ax, s.ay, s.az)?.let { streamingShots.add(it) }
            streamingDetector.onGyroscope(s.ts, s.gx, s.gy, s.gz)?.let { streamingShots.add(it) }
        }
        streamingDetector.flush()?.let { streamingShots.add(it) }
        assertEquals(1, streamingShots.size, "Streaming reference must detect 1 shot")
        val ref = streamingShots.single()

        // Case A: Full 750 ms GYR batch delivered BEFORE full 750 ms ACC batch
        val gyrFirstDetector = BadmintonShotDetector(norm)
        val gyrFirstShots = mutableListOf<ShotEventData>()
        for (s in samples) {
            gyrFirstDetector.onGravity(s.ts, s.gravX, s.gravY, s.gravZ)
        }
        for (s in samples) {
            gyrFirstDetector.onLinearAcceleration(s.ts, s.lax, s.lay, s.laz)
        }
        for (s in samples) {
            gyrFirstDetector.onGyroscope(s.ts, s.gx, s.gy, s.gz)?.let { gyrFirstShots.add(it) }
        }
        for (s in samples) {
            gyrFirstDetector.onAccelerometer(s.ts, s.ax, s.ay, s.az)?.let { gyrFirstShots.add(it) }
        }
        gyrFirstDetector.flush()?.let { gyrFirstShots.add(it) }
        assertEquals(1, gyrFirstShots.size, "GYR-first 750 ms FIFO batch must detect the shot without ring eviction")

        // Case B: Full 750 ms ACC batch delivered BEFORE full 750 ms GYR batch
        val accFirstDetector = BadmintonShotDetector(norm)
        val accFirstShots = mutableListOf<ShotEventData>()
        for (s in samples) {
            accFirstDetector.onGravity(s.ts, s.gravX, s.gravY, s.gravZ)
        }
        for (s in samples) {
            accFirstDetector.onLinearAcceleration(s.ts, s.lax, s.lay, s.laz)
        }
        for (s in samples) {
            accFirstDetector.onAccelerometer(s.ts, s.ax, s.ay, s.az)?.let { accFirstShots.add(it) }
        }
        for (s in samples) {
            accFirstDetector.onGyroscope(s.ts, s.gx, s.gy, s.gz)?.let { accFirstShots.add(it) }
        }
        accFirstDetector.flush()?.let { accFirstShots.add(it) }
        assertEquals(1, accFirstShots.size, "ACC-first 750 ms FIFO batch must wait for GYR batch and detect the shot")

        for ((label, batched) in listOf("GYR-first" to gyrFirstShots.single(), "ACC-first" to accFirstShots.single())) {
            assertEquals(ref.shotType, batched.shotType, "$label shotType mismatch")
            assertEquals(ref.shotHeight, batched.shotHeight, "$label shotHeight mismatch")
            assertEquals(ref.shotCategory, batched.shotCategory, "$label shotCategory mismatch")
            assertEquals(ref.peakAccelG, batched.peakAccelG, 0.05f, "$label peakAccelG mismatch")
            assertEquals(
                ref.peakAngularVelocityRadPerSec,
                batched.peakAngularVelocityRadPerSec,
                0.2f,
                "$label peakGyro mismatch"
            )
            assertEquals(ref.swingSpeedKmh, batched.swingSpeedKmh, 1.0f, "$label swingSpeedKmh mismatch")
        }
    }

    @Test
    fun `false-positive bump early in ACC-first 750 ms FIFO batch does not swallow subsequent real smash`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val startTs = 3_000_000_000L
        val batchSamples = 150 // 750 ms @ 200 Hz
        val stompTs = startTs + 60_000_000L // t = 60 ms: 6.5 G footstep/bump with no gyro swing
        val smashTs = startTs + 300_000_000L // t = 300 ms: real 12 G overhead smash

        data class Sample(
            val ts: Long,
            val ax: Float, val ay: Float, val az: Float,
            val lax: Float, val lay: Float, val laz: Float,
            val gx: Float, val gy: Float, val gz: Float,
            val gravX: Float, val gravY: Float, val gravZ: Float
        )

        val samples = (0 until batchSamples).map { i ->
            val ts = startTs + i * stepNs
            val stompDtMs = (ts - stompTs) / 1_000_000f
            val smashDtMs = (ts - smashTs) / 1_000_000f
            val stompEnv = exp(-(stompDtMs * stompDtMs) / (2f * 4f * 4f))
            val swingEnv = exp(-((smashDtMs + 20f) * (smashDtMs + 20f)) / (2f * 35f * 35f))
            val impactEnv = exp(-(smashDtMs * smashDtMs) / (2f * 7f * 7f))

            val gravX = if (smashDtMs <= 0f) -8.5f else -8.5f + ((smashDtMs / 15f).coerceIn(0f, 1f)) * 3.5f
            val gravY = 1.5f
            val gravZ = 4.6f
            val lax = 8f * swingEnv
            val lay = 10f * swingEnv
            val laz = -48f * swingEnv
            val stompMs2 = 6.5f * DetectorConfig.GRAVITY_MS2 * stompEnv
            val smashMs2 = 12f * DetectorConfig.GRAVITY_MS2 * impactEnv
            Sample(
                ts = ts,
                ax = gravX + lax + smashMs2 * 0.2f,
                ay = gravY + lay,
                az = gravZ + laz - stompMs2 - smashMs2 * 0.95f,
                lax = lax,
                lay = lay,
                laz = laz,
                gx = 31f * swingEnv,
                gy = -13f * swingEnv,
                gz = 2.5f * swingEnv,
                gravX = gravX,
                gravY = gravY,
                gravZ = gravZ
            )
        }

        val shots = mutableListOf<ShotEventData>()
        val detector = BadmintonShotDetector(norm, onShotDetected = { shots.add(it) })
        // Deliver full 750 ms ACC batch BEFORE GYR (with gravity & linear accel available)
        for (s in samples) detector.onGravity(s.ts, s.gravX, s.gravY, s.gravZ)
        for (s in samples) detector.onLinearAcceleration(s.ts, s.lax, s.lay, s.laz)
        for (s in samples) detector.onAccelerometer(s.ts, s.ax, s.ay, s.az)
        for (s in samples) detector.onGyroscope(s.ts, s.gx, s.gy, s.gz)
        detector.flush()

        assertEquals(1, shots.size, "Early false-positive bump must not swallow real smash in same ACC-first batch")
        assertEquals(ShotCategory.SMASH, shots.single().shotCategory)
        assertTrue(shots.single().peakAccelG >= 10.0f)
    }

    @Test
    fun `two rapid rally shots inside a single ACC-first 750 ms FIFO batch are both detected`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val startTs = 4_000_000_000L
        val batchSamples = 150 // 750 ms @ 200 Hz
        val shot1Ts = startTs + 150_000_000L // t = 150 ms
        val shot2Ts = startTs + 600_000_000L // t = 600 ms (450 ms later > 380 ms cooldown)

        data class Sample(
            val ts: Long,
            val ax: Float, val ay: Float, val az: Float,
            val gx: Float, val gy: Float, val gz: Float
        )

        val samples = (0 until batchSamples).map { i ->
            val ts = startTs + i * stepNs
            val dt1 = (ts - shot1Ts) / 1_000_000f
            val dt2 = (ts - shot2Ts) / 1_000_000f
            val swing1 = exp(-((dt1 + 20f) * (dt1 + 20f)) / (2f * 30f * 30f))
            val imp1 = exp(-(dt1 * dt1) / (2f * 6f * 6f))
            val swing2 = exp(-((dt2 + 20f) * (dt2 + 20f)) / (2f * 30f * 30f))
            val imp2 = exp(-(dt2 * dt2) / (2f * 6f * 6f))
            val swing = swing1 + swing2
            val impMs2 = 10f * DetectorConfig.GRAVITY_MS2 * (imp1 + imp2)
            Sample(
                ts = ts,
                ax = 0.5f + 6f * swing,
                ay = 1.0f + 6f * swing,
                az = 9.7f - 30f * swing - impMs2,
                gx = 26f * swing1 - 24f * swing2,
                gy = -10f * swing1 + 10f * swing2,
                gz = 2f * swing
            )
        }

        val shots = mutableListOf<ShotEventData>()
        val detector = BadmintonShotDetector(norm, onShotDetected = { shots.add(it) })
        // ACC-first un-interleaved 750 ms batch
        for (s in samples) detector.onGravity(s.ts, 0.5f, 1.0f, 9.7f)
        for (s in samples) detector.onAccelerometer(s.ts, s.ax, s.ay, s.az)
        for (s in samples) detector.onGyroscope(s.ts, s.gx, s.gy, s.gz)
        detector.flush()

        assertEquals(2, shots.size, "Both shots > 380 ms apart in one ACC-first 750 ms batch must be detected")
        assertEquals(ShotType.FOREHAND, shots[0].shotType)
        assertEquals(ShotType.BACKHAND, shots[1].shotType)
    }

    @Test
    fun `ACC and GYR arriving before gravity and linear accel in 750 ms FIFO flush wait for fresh orientation`() {
        val norm = CoordinateNormalizer(RacketHand.RIGHT, CrownOrientation.CROWN_RIGHT)
        val startTs = 5_000_000_000L
        val batchSamples = 150 // 750 ms per batch

        // Batch 1 (0..750 ms): neutral ready stance (gravX = +1.0 -> DRIVE/neutral, NOT overhead)
        // Batch 2 (750..1500 ms): arm raised overhead (gravX = -8.5 -> -5.0 plunge) with smash at t = 1050 ms
        val smashTs = startTs + 1_050_000_000L

        data class Sample(
            val ts: Long,
            val ax: Float, val ay: Float, val az: Float,
            val lax: Float, val lay: Float, val laz: Float,
            val gx: Float, val gy: Float, val gz: Float,
            val gravX: Float, val gravY: Float, val gravZ: Float
        )

        fun buildSamples(startIdx: Int, endIdx: Int): List<Sample> = (startIdx until endIdx).map { i ->
            val ts = startTs + i * stepNs
            val isBatch1 = i < batchSamples
            val dtMs = (ts - smashTs) / 1_000_000f
            val swingEnv = if (isBatch1) 0f else exp(-((dtMs + 20f) * (dtMs + 20f)) / (2f * 35f * 35f))
            val impactEnv = if (isBatch1) 0f else exp(-(dtMs * dtMs) / (2f * 7f * 7f))
            val gravX = when {
                isBatch1 -> 1.0f // ready stance in Batch 1
                dtMs <= 0f -> -8.5f // overhead in Batch 2 before impact
                else -> -8.5f + ((dtMs / 15f).coerceIn(0f, 1f)) * 3.5f // downward follow-through
            }
            val gravY = 1.5f
            val gravZ = if (isBatch1) 9.6f else 4.6f
            val lax = 8f * swingEnv
            val lay = 10f * swingEnv
            val laz = -48f * swingEnv
            val impactMs2 = 12f * DetectorConfig.GRAVITY_MS2 * impactEnv
            Sample(
                ts = ts,
                ax = gravX + lax + impactMs2 * 0.2f,
                ay = gravY + lay,
                az = gravZ + laz - impactMs2 * 0.95f,
                lax = lax,
                lay = lay,
                laz = laz,
                gx = 31f * swingEnv,
                gy = -13f * swingEnv,
                gz = 2.5f * swingEnv,
                gravX = gravX,
                gravY = gravY,
                gravZ = gravZ
            )
        }

        val batch1 = buildSamples(0, batchSamples)
        val batch2 = buildSamples(batchSamples, batchSamples * 2)

        val shots = mutableListOf<ShotEventData>()
        val detector = BadmintonShotDetector(norm, onShotDetected = { shots.add(it) })

        // Deliver in exact BadmintonTrackingService registration order: ACC -> GYR -> GRV -> LIN
        for (batch in listOf(batch1, batch2)) {
            for (s in batch) detector.onAccelerometer(s.ts, s.ax, s.ay, s.az)
            for (s in batch) detector.onGyroscope(s.ts, s.gx, s.gy, s.gz)
            for (s in batch) detector.onGravity(s.ts, s.gravX, s.gravY, s.gravZ)
            for (s in batch) detector.onLinearAcceleration(s.ts, s.lax, s.lay, s.laz)
        }
        detector.flush()

        assertEquals(1, shots.size, "Expected 1 smash in Batch 2")
        val shot = shots.single()
        assertEquals(
            ShotHeight.OVERHEAD,
            shot.shotHeight,
            "Must wait for Batch 2 gravity instead of classifying against stale Batch 1 ready-stance gravity"
        )
        assertEquals(
            ShotCategory.SMASH,
            shot.shotCategory,
            "Must wait for Batch 2 post-impact gravity to compute deltaGravityX for SMASH"
        )
    }
}
