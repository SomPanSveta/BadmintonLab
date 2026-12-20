package com.badminton.wear.dsp

/** Dominant racket hand on which the Wear OS watch is worn. */
enum class RacketHand {
    RIGHT,
    LEFT
}

/**
 * Physical watch crown orientation relative to the user's view of the watch face.
 *
 * Pixel Watch 3 / Wear OS 7 recommendation:
 * - RIGHT hand -> [CROWN_RIGHT] (crown faces elbow)
 * - LEFT hand  -> [CROWN_LEFT]  (crown faces elbow)
 */
enum class CrownOrientation {
    CROWN_RIGHT,
    CROWN_LEFT
}

enum class ShotType {
    FOREHAND,
    BACKHAND
}

enum class ShotHeight {
    OVERHEAD,
    DRIVE,
    UNDERHAND
}

/**
 * Tuning parameters for [BadmintonShotDetector].
 */
data class DetectorConfig(
    /** Distance from wrist watch sensor to racket sweet-spot in meters. */
    val sweetSpotRadiusMeters: Float = 0.58f,
    /** Minimum total acceleration magnitude (m/s^2) to trigger an impact candidate (default 5.0 G). */
    val impactAccelThresholdMs2: Float = 5.0f * GRAVITY_MS2,
    /** Minimum peak gyroscope magnitude (rad/s) near impact (~458 deg/s). */
    val minPeakGyroRadPerSec: Float = 8.0f,
    /** Minimum mean gyroscope magnitude (rad/s) during pre-impact swing (~200 deg/s) to reject clapping/knocks. */
    val minPreSwingMeanGyroRadPerSec: Float = 3.5f,
    /** Post-impact refractory cooldown in nanoseconds (default 380 ms). */
    val cooldownNs: Long = 380_000_000L,
    /** Peak-alignment settle window after initial threshold crossing (default 15 ms). */
    val peakCaptureWindowNs: Long = 15_000_000L,
    /** Pre-impact window for FH/BH classification and wrist velocity integration (default 90 ms). */
    val preImpactWindowNs: Long = 90_000_000L,
    /** Upper clamp on integrated wrist translational speed (m/s) to bound short-window drift. */
    val maxWristSpeedMs: Float = 15.0f,
    /** Empirical shuttle-to-racket-head speed ratio (flagged as an estimate in UI). */
    val shuttleSpeedMultiplier: Float = 1.65f,
    /** Gravity X-axis threshold (m/s^2) separating overhead, mid/drive, and underhand planes. */
    val heightGravityThresholdMs2: Float = 4.5f
) {
    companion object {
        const val GRAVITY_MS2: Float = 9.80665f
    }
}

/**
 * Immutable physics result emitted when a valid badminton shot is detected.
 * Allocated only on confirmed shots (never per raw IMU sample).
 */
data class ShotEventData(
    val shotIndex: Int,
    val timestampNs: Long,
    val shotType: ShotType,
    val shotHeight: ShotHeight,
    val swingSpeedKmh: Float,
    val estimatedShuttleSpeedKmh: Float,
    val wristSpeedMs: Float,
    val peakAngularVelocityRadPerSec: Float,
    val peakAccelG: Float,
    val classificationScore: Float
) {
    fun shortLabel(): String {
        val side = if (shotType == ShotType.FOREHAND) "FH" else "BH"
        val plane = when (shotHeight) {
            ShotHeight.OVERHEAD -> "OVERHEAD"
            ShotHeight.DRIVE -> "DRIVE"
            ShotHeight.UNDERHAND -> "LOW"
        }
        return "$side $plane"
    }
}
