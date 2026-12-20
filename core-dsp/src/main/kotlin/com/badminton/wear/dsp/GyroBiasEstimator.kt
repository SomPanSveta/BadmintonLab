package com.badminton.wear.dsp

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Zero-allocation online gyroscope zero-bias estimator.
 *
 * Detects stationary wrist intervals (total acceleration near 1 G and low angular rate
 * sustained for at least [minStillSamples]) and smoothly tracks per-axis gyro drift
 * in the canonical wrist coordinate frame.
 *
 * Brief zero-crossings during an active swing are ignored because stillness must persist
 * continuously for [minStillSamples] (~200 ms at 200 Hz) before bias updates are applied.
 */
class GyroBiasEstimator(
    private val stillAccelToleranceMs2: Float = 0.45f,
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
    }

    /** Records latest canonical accelerometer magnitude for stillness gating. Zero allocation. */
    fun onAccelerometer(cx: Float, cy: Float, cz: Float) {
        latestAccelMagMs2 = sqrt(cx * cx + cy * cy + cz * cz)
        hasAccel = true
    }

    /**
     * Updates the bias estimate if the wrist is stationary. Zero allocation.
     * Inputs [gx], [gy], [gz] must be in the canonical wrist coordinate frame.
     */
    fun onGyroscope(gx: Float, gy: Float, gz: Float) {
        val accelStill = !hasAccel ||
            abs(latestAccelMagMs2 - DetectorConfig.GRAVITY_MS2) <= stillAccelToleranceMs2
        val gyroMag = sqrt(gx * gx + gy * gy + gz * gz)
        val gyroStill = gyroMag <= stillGyroThresholdRadPerSec

        if (accelStill && gyroStill) {
            consecutiveStillSamples++
            if (consecutiveStillSamples >= minStillSamples) {
                totalCalibratedSamples++
                if (totalCalibratedSamples == 1) {
                    // Seed directly on first confirmed still sample
                    biasX = gx.coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                    biasY = gy.coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                    biasZ = gz.coerceIn(-maxAbsBiasRadPerSec, maxAbsBiasRadPerSec)
                } else {
                    // Fast initial averaging for first 25 samples, then smooth EMA tracking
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
}
