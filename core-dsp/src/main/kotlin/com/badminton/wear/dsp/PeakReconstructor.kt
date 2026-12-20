package com.badminton.wear.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Zero-allocation peak refinement and time-varying parabolic rail-clipping reconstruction
 * utilities for 200 Hz IMU data.
 */
object PeakReconstructor {

    /**
     * Sub-sample parabolic interpolation around a discrete local maximum `(yPrev, yPeak, yNext)`.
     * Recovers inter-sample peak amplitude lost between 5 ms (200 Hz) ticks, capped safely at +8%.
     */
    fun refineDiscretePeak(yPrev: Float, yPeak: Float, yNext: Float): Float {
        if (yPeak <= yPrev || yPeak <= yNext || yPeak <= 0f) return yPeak
        val denom = yPrev - 2f * yPeak + yNext
        if (denom >= -1e-6f) return yPeak
        val delta = (0.5f * (yPrev - yNext) / denom).coerceIn(-0.5f, 0.5f)
        val refined = yPeak - 0.25f * (yPrev - yNext) * delta
        return refined.coerceIn(yPeak, yPeak * 1.08f)
    }

    /**
     * Detects a flat-top rail-clipped plateau on a single buffered axis within `[startIdx..endIdx]`
     * and returns the reconstructed signed peak value (or `0f` if unclipped).
     *
     * When [outProfile] (`FloatArray` of size >= 4) is provided, also populates the time-varying
     * parabolic arch parameters so callers can evaluate `evaluateClippedArch(tsNs, centerTsNs, outProfile)`
     * at each individual timestamp instead of substituting a flat constant across the plateau:
     * - `outProfile[0]`: signed reconstructed peak (`0f` if unclipped)
     * - `outProfile[1]`: `railAbs` (minimum floor on plateau)
     * - `outProfile[2]`: quadratic curvature `a >= 0` (`rad/s^3`) such that `|y(t)| = |peak| - a * dt^2`
     * - `outProfile[3]`: plateau half-width in seconds
     * Returns the plateau center timestamp `centerTsNs` via [outCenterTsNs] (`LongArray` of size >= 1) if given.
     */
    fun reconstructClippedAxisPeak(
        buffer: ImuRingBuffer,
        axis: Int, // 0 = X, 1 = Y, 2 = Z
        startIdx: Int,
        endIdx: Int,
        maxRange: Float,
        maxOvershootFraction: Float = 0.45f,
        outProfile: FloatArray? = null,
        outCenterTsNs: LongArray? = null
    ): Float {
        if (outProfile != null && outProfile.size >= 4) {
            outProfile[0] = 0f; outProfile[1] = 0f; outProfile[2] = 0f; outProfile[3] = 0f
        }
        if (outCenterTsNs != null && outCenterTsNs.isNotEmpty()) {
            outCenterTsNs[0] = 0L
        }
        if (maxRange <= 0f || endIdx - startIdx < 3) return 0f

        val clipThreshold = maxRange * 0.98f
        val flatnessTol = maxRange * 0.015f

        // Find longest contiguous flat-top clipped plateau
        var bestStart = -1
        var bestEnd = -1
        var curStart = -1

        for (i in startIdx..endIdx) {
            val v = axisValue(buffer, axis, i)
            val isAtRail = abs(v) >= clipThreshold
            val sameSignAndFlat = if (curStart >= 0) {
                val prev = axisValue(buffer, axis, i - 1)
                (v * prev > 0f) && abs(v - prev) <= flatnessTol
            } else {
                true
            }

            if (isAtRail && sameSignAndFlat) {
                if (curStart < 0) curStart = i
                if (i - curStart > bestEnd - bestStart) {
                    bestStart = curStart
                    bestEnd = i
                }
            } else {
                curStart = if (isAtRail) i else -1
            }
        }

        // Require at least 2 consecutive flat-top rail samples to avoid false positives on unclipped peaks
        if (bestStart < 0 || bestEnd - bestStart < 1) return 0f

        val railVal = axisValue(buffer, axis, bestStart)
        val railAbs = abs(railVal)
        val sign = if (railVal >= 0f) 1f else -1f
        val tStart = buffer.timestampAt(bestStart)
        val tEnd = buffer.timestampAt(bestEnd)
        val centerTsNs = tStart + (tEnd - tStart) / 2L

        var peakEstSum = 0f
        var peakEstCount = 0

        if (bestStart - 2 >= startIdx) {
            val i1 = bestStart - 2
            val i2 = bestStart - 1
            val y1 = axisValue(buffer, axis, i1) * sign
            val y2 = axisValue(buffer, axis, i2) * sign
            val dt1 = (buffer.timestampAt(i1) - centerTsNs) * 1e-9f
            val dt2 = (buffer.timestampAt(i2) - centerTsNs) * 1e-9f
            val denom = dt1 * dt1 - dt2 * dt2
            if (denom > 1e-7f && y2 > y1 && y1 > 0.1f) {
                val maxCap = railAbs + maxRange * maxOvershootFraction
                val yPeakQuad = (y2 + ((y2 - y1) / denom) * dt2 * dt2).coerceIn(railAbs, maxCap)
                val logCurv = (ln(y2.toDouble()) - ln(y1.toDouble())) / denom.toDouble()
                val yPeakGauss = exp(ln(y2.toDouble()) + logCurv * dt2 * dt2).toFloat().coerceIn(railAbs, maxCap)
                val yPeak = 0.60f * yPeakQuad + 0.40f * yPeakGauss
                if (yPeak > railAbs) {
                    peakEstSum += yPeak
                    peakEstCount++
                }
            }
        }

        if (bestEnd + 2 <= endIdx) {
            val i1 = bestEnd + 1
            val i2 = bestEnd + 2
            val y1 = axisValue(buffer, axis, i1) * sign
            val y2 = axisValue(buffer, axis, i2) * sign
            val dt1 = (buffer.timestampAt(i1) - centerTsNs) * 1e-9f
            val dt2 = (buffer.timestampAt(i2) - centerTsNs) * 1e-9f
            val denom = dt2 * dt2 - dt1 * dt1
            if (denom > 1e-7f && y1 > y2 && y2 > 0.1f) {
                val maxCap = railAbs + maxRange * maxOvershootFraction
                val yPeakQuad = (y1 + ((y1 - y2) / denom) * dt1 * dt1).coerceIn(railAbs, maxCap)
                val logCurv = (ln(y1.toDouble()) - ln(y2.toDouble())) / denom.toDouble()
                val yPeakGauss = exp(ln(y1.toDouble()) + logCurv * dt1 * dt1).toFloat().coerceIn(railAbs, maxCap)
                val yPeak = 0.60f * yPeakQuad + 0.40f * yPeakGauss
                if (yPeak > railAbs) {
                    peakEstSum += yPeak
                    peakEstCount++
                }
            }
        }

        val plateauSpanSec = (tEnd - tStart) * 1e-9f
        val sampleStepSec = if (bestEnd > bestStart) {
            plateauSpanSec / (bestEnd - bestStart).toFloat()
        } else {
            0.005f
        }
        val halfWidthSec = (0.5f * (plateauSpanSec + sampleStepSec)).coerceIn(0.0025f, 0.045f)

        val reconAbs: Float
        if (peakEstCount > 0) {
            reconAbs = (peakEstSum / peakEstCount.toFloat())
                .coerceIn(railAbs, railAbs + maxRange * maxOvershootFraction)
        } else {
            // Fallback slope-duration estimate
            var entrySlope = 0f
            if (bestStart > startIdx) {
                val prevIdx = bestStart - 1
                val dtIn = (buffer.timestampAt(bestStart) - buffer.timestampAt(prevIdx)) * 1e-9f
                if (dtIn > 1e-4f && dtIn < 0.05f) {
                    val prevProj = (axisValue(buffer, axis, prevIdx) * sign).coerceAtLeast(0f)
                    entrySlope = (railAbs - prevProj).coerceAtLeast(0f) / dtIn
                }
            }
            var exitSlope = 0f
            if (bestEnd < endIdx) {
                val nextIdx = bestEnd + 1
                val dtOut = (buffer.timestampAt(nextIdx) - buffer.timestampAt(bestEnd)) * 1e-9f
                if (dtOut > 1e-4f && dtOut < 0.05f) {
                    val nextProj = (axisValue(buffer, axis, nextIdx) * sign).coerceAtLeast(0f)
                    exitSlope = (railAbs - nextProj).coerceAtLeast(0f) / dtOut
                }
            }

            val avgSlope = when {
                entrySlope > 0f && exitSlope > 0f -> 0.5f * (entrySlope + exitSlope)
                entrySlope > 0f -> entrySlope
                exitSlope > 0f -> exitSlope
                else -> return railVal
            }

            val effectiveDurationSec = (plateauSpanSec + sampleStepSec).coerceIn(0.004f, 0.080f)
            val overshoot = (0.25f * avgSlope * effectiveDurationSec)
                .coerceIn(0f, maxRange * maxOvershootFraction)
            reconAbs = railAbs + overshoot
        }

        val signedPeak = sign * reconAbs
        if (outProfile != null && outProfile.size >= 4) {
            val curvatureA = ((reconAbs - railAbs) / (halfWidthSec * halfWidthSec)).coerceAtLeast(0f)
            outProfile[0] = signedPeak
            outProfile[1] = railAbs
            outProfile[2] = curvatureA
            outProfile[3] = halfWidthSec
        }
        if (outCenterTsNs != null && outCenterTsNs.isNotEmpty()) {
            outCenterTsNs[0] = centerTsNs
        }
        return signedPeak
    }

    /**
     * Evaluates the reconstructed parabolic arch at [tsNs] so staggered multi-axis clipping
     * peaks preserve their exact phase offset instead of forming artificial simultaneous plateaus.
     */
    fun evaluateClippedArch(
        tsNs: Long,
        centerTsNs: Long,
        profile: FloatArray
    ): Float {
        val signedPeak = profile[0]
        if (signedPeak == 0f) return 0f
        val sign = if (signedPeak >= 0f) 1f else -1f
        val peakAbs = abs(signedPeak)
        val railAbs = profile[1]
        val curvatureA = profile[2]
        val dtSec = (tsNs - centerTsNs) * 1e-9f
        val mag = (peakAbs - curvatureA * dtSec * dtSec).coerceIn(railAbs, peakAbs)
        return sign * mag
    }

    private fun axisValue(buffer: ImuRingBuffer, axis: Int, idx: Int): Float = when (axis) {
        0 -> buffer.xAt(idx)
        1 -> buffer.yAt(idx)
        else -> buffer.zAt(idx)
    }
}
