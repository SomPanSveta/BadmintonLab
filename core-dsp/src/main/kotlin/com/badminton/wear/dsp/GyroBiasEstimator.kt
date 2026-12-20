package com.badminton.wear.dsp

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Zero-allocation online gyroscope zero-bias estimator with 3-axis accelerometer directional
 * variance gating.
 *
 * Detects true stationary wrist intervals:
 * 1. Total acceleration magnitude near 1 G (`||a|| ≈ g`),
 * 2. Per-axis directional spread across recent samples below [maxAxisSpreadMs2] (rejects smooth
 *    pendulum/circular arm swings where `||a|| ≈ 1 G` while orientation is rotating!),
 * 3. Low angular rate sustained continuously for at least [minStillSamples].
 */
class GyroBiasEstimator(
    private val stillAccelToleranceMs2: Float = 0.45f,
    private val maxAxisSpreadMs2: Float = 0.55f,
    private val stillGyroThresholdRadPerSec: Float = 0.35f,
    private val minStillSamples: Int = 40,
    private val emaAlpha: Float = 0.04f,
    private val maxAbsBiasRadPerSec: Float = 0.35f
) {
    var biasX: Float = 0f
        private set
    var biasY: Float = 0f
        private set
    var biasZ: Float = 0f
        private set

    private var latestAccelMagMs2: Float = DetectorConfig.GRAVITY_MS2
    private var hasAccel: Boolean = false
    private var consecutiveStillSamples: Int = 0
    private var totalCalibratedSamples: Int = 0

    // 16-sample (80 ms @ 200 Hz) zero-allocation ring window for directional stillness check
    private val winAx = FloatArray(ACCEL_WIN_SIZE)
    private val winAy = FloatArray(ACCEL_WIN_SIZE)
    private val winAz = FloatArray(ACCEL_WIN_SIZE)
    private var winWrite = 0
    private var winCount = 0
    private var isDirectionallyStable = true

    val isCalibrated: Boolean
        get() = totalCalibratedSamples >= minStillSamples

    val biasMagnitudeRadPerSec: Float
        get() = sqrt(biasX * biasX + biasY * biasY + biasZ * biasZ)

    fun reset() {
        biasX = 0f
        biasY = 0f
        biasZ = 0f
        latestAccelMagMs2 = DetectorConfig.GRAVITY_MS2
        hasAccel = false
        consecutiveStillSamples = 0
        totalCalibratedSamples = 0
        winWrite = 0
        winCount = 0
        isDirectionallyStable = true
    }

    /** Records latest canonical accelerometer vector for magnitude & directional variance gating. */
    fun onAccelerometer(cx: Float, cy: Float, cz: Float) {
        latestAccelMagMs2 = sqrt(cx * cx + cy * cy + cz * cz)
        hasAccel = true

        val idx = winWrite and ACCEL_WIN_MASK
        winAx[idx] = cx
        winAy[idx] = cy
        winAz[idx] = cz
        winWrite = (winWrite + 1) and ACCEL_WIN_MASK
        if (winCount < ACCEL_WIN_SIZE) winCount++

        if (winCount >= 4) {
            var minX = Float.POSITIVE_INFINITY; var maxX = Float.NEGATIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
            for (i in 0 until winCount) {
                val x = winAx[i]; val y = winAy[i]; val z = winAz[i]
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            }
            val spread = maxOf(maxX - minX, maxOf(maxY - minY, maxZ - minZ))
            isDirectionallyStable = spread <= maxAxisSpreadMs2
        } else {
            isDirectionallyStable = true
        }
    }

    /**
     * Updates the bias estimate if the wrist is truly stationary. Zero allocation.
     * Inputs [gx], [gy], [gz] must be in the canonical wrist coordinate frame.
     */
    fun onGyroscope(gx: Float, gy: Float, gz: Float) {
        val accelStill = !hasAccel || (
            abs(latestAccelMagMs2 - DetectorConfig.GRAVITY_MS2) <= stillAccelToleranceMs2 &&
                isDirectionallyStable
            )
        val gyroMag = sqrt(gx * gx + gy * gy + gz * gz)
        val gyroStill = gyroMag <= stillGyroThresholdRadPerSec

        if (accelStill && gyroStill) {
            consecutiveStillSamples++
            if (consecutiveStillSamples >= minStillSamples) {
                totalCalibratedSamples++
                if (totalCalibratedSamples == 1) {
                    biasX = gx.coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                    biasY = gy.coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                    biasZ = gz.coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                } else {
                    val alpha = if (totalCalibratedSamples <= 25) {
                        1f / totalCalibratedSamples.toFloat()
                    } else {
                        emaAlpha
                    }
                    biasX = (biasX + alpha * (gx - biasX)).coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                    biasY = (biasY + alpha * (gy - biasY)).coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                    biasZ = (biasZ + alpha * (gz - biasZ)).coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                }
            }
        } else {
            consecutiveStillSamples = 0
        }
    }

    private companion object {
        const val ACCEL_WIN_SIZE = 16
        const val ACCEL_WIN_MASK = ACCEL_WIN_SIZE - 1
    }
}
