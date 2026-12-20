package com.badminton.wear.mobile.sync

import com.badminton.wear.dsp.HeartRateAnalyzer
import com.badminton.wear.dsp.HeartRatePoint
import com.badminton.wear.dsp.RallyAnalyzer
import com.badminton.wear.mobile.data.db.MobileHeartRateSampleEntity
import com.badminton.wear.mobile.data.db.MobileSessionEntity
import com.badminton.wear.mobile.data.db.MobileShotEntity
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sin

data class ParsedSessionPayload(
    val session: MobileSessionEntity,
    val shots: List<MobileShotEntity>,
    val heartRateSamples: List<MobileHeartRateSampleEntity>
)

object SessionPayloadParser {

    fun parse(jsonString: String): ParsedSessionPayload {
        val root = JSONObject(jsonString)

        val shotsArray = root.optJSONArray("shots")
        val shots = mutableListOf<MobileShotEntity>()
        if (shotsArray != null) {
            for (i in 0 until shotsArray.length()) {
                val obj = shotsArray.getJSONObject(i)
                val shotHeight = obj.optString("shotHeight", "DRIVE")
                val fallbackCategory = when (shotHeight) {
                    "OVERHEAD" -> "SMASH"
                    "UNDERHAND" -> "LIFT"
                    else -> "DRIVE"
                }
                shots.add(
                    MobileShotEntity(
                        sessionId = 0L,
                        shotIndex = obj.optInt("shotIndex", i + 1),
                        timestampNs = obj.optLong("timestampNs", 0L),
                        elapsedSessionMs = obj.optLong("elapsedSessionMs", 0L),
                        shotType = obj.optString("shotType", "FOREHAND"),
                        shotHeight = shotHeight,
                        shotCategory = obj.optString("shotCategory", "").ifBlank { fallbackCategory },
                        swingSpeedKmh = obj.optDouble("swingSpeedKmh", 0.0).toFloat(),
                        estimatedShuttleSpeedKmh = obj.optDouble("estimatedShuttleSpeedKmh", 0.0).toFloat(),
                        wristSpeedMs = obj.optDouble("wristSpeedMs", 0.0).toFloat(),
                        peakAngularVelocityRadPerSec = obj.optDouble("peakAngularVelocityRadPerSec", 0.0).toFloat(),
                        peakAccelG = obj.optDouble("peakAccelG", 0.0).toFloat(),
                        measurementQuality = obj.optDouble("measurementQuality", 1.0).toFloat(),
                        wasSensorClipped = obj.optBoolean("wasSensorClipped", false)
                    )
                )
            }
        }

        val hrArray = root.optJSONArray("heartRateSamples")
        val hrSamples = mutableListOf<MobileHeartRateSampleEntity>()
        if (hrArray != null) {
            for (i in 0 until hrArray.length()) {
                val obj = hrArray.getJSONObject(i)
                val bpm = obj.optInt("bpm", 0)
                if (bpm > 0) {
                    hrSamples.add(
                        MobileHeartRateSampleEntity(
                            sessionId = 0L,
                            elapsedSessionMs = obj.optLong("elapsedSessionMs", 0L),
                            bpm = bpm
                        )
                    )
                }
            }
        }

        val hrRecovery = if (root.has("hrRecoveryBpm") && !root.isNull("hrRecoveryBpm")) {
            root.optInt("hrRecoveryBpm")
        } else {
            null
        }

        val session = MobileSessionEntity(
            watchSessionId = root.getLong("watchSessionId"),
            startedAtEpochMs = root.getLong("startedAtEpochMs"),
            endedAtEpochMs = root.optLong("endedAtEpochMs", System.currentTimeMillis()),
            durationSeconds = root.optLong("durationSeconds", 0L),
            racketHand = root.optString("racketHand", "RIGHT"),
            crownOrientation = root.optString("crownOrientation", "CROWN_RIGHT"),
            sweetSpotRadiusMeters = root.optDouble("sweetSpotRadiusMeters", 0.58).toFloat(),
            totalShots = root.optInt("totalShots", shots.size),
            forehandCount = root.optInt("forehandCount", 0),
            backhandCount = root.optInt("backhandCount", 0),
            maxSwingSpeedKmh = root.optDouble("maxSwingSpeedKmh", 0.0).toFloat(),
            avgSwingSpeedKmh = root.optDouble("avgSwingSpeedKmh", 0.0).toFloat(),
            avgHeartRateBpm = root.optInt("avgHeartRateBpm", 0),
            maxHeartRateBpm = root.optInt("maxHeartRateBpm", hrSamples.maxOfOrNull { it.bpm } ?: 0),
            hrRecoveryBpm = hrRecovery,
            caloriesKcal = root.optInt("caloriesKcal", 0),
            breakCount = root.optInt("breakCount", 0),
            totalBreakSeconds = root.optLong("totalBreakSeconds", 0L),
            activePlaySeconds = root.optLong("activePlaySeconds", 0L)
        )

        return ParsedSessionPayload(session, shots, hrSamples)
    }

    fun toJsonObject(
        session: MobileSessionEntity,
        shots: List<MobileShotEntity>,
        hrSamples: List<MobileHeartRateSampleEntity>
    ): JSONObject {
        val shotsArray = JSONArray()
        for (shot in shots) {
            shotsArray.put(
                JSONObject().apply {
                    put("shotIndex", shot.shotIndex)
                    put("timestampNs", shot.timestampNs)
                    put("elapsedSessionMs", shot.elapsedSessionMs)
                    put("shotType", shot.shotType)
                    put("shotHeight", shot.shotHeight)
                    put("shotCategory", shot.shotCategory)
                    put("swingSpeedKmh", shot.swingSpeedKmh.toDouble())
                    put("estimatedShuttleSpeedKmh", shot.estimatedShuttleSpeedKmh.toDouble())
                    put("wristSpeedMs", shot.wristSpeedMs.toDouble())
                    put("peakAngularVelocityRadPerSec", shot.peakAngularVelocityRadPerSec.toDouble())
                    put("peakAccelG", shot.peakAccelG.toDouble())
                    put("measurementQuality", shot.measurementQuality.toDouble())
                    put("wasSensorClipped", shot.wasSensorClipped)
                }
            )
        }

        val hrArray = JSONArray()
        for (sample in hrSamples) {
            hrArray.put(
                JSONObject().apply {
                    put("elapsedSessionMs", sample.elapsedSessionMs)
                    put("bpm", sample.bpm)
                }
            )
        }

        return JSONObject().apply {
            put("watchSessionId", session.watchSessionId)
            put("startedAtEpochMs", session.startedAtEpochMs)
            put("endedAtEpochMs", session.endedAtEpochMs)
            put("durationSeconds", session.durationSeconds)
            put("racketHand", session.racketHand)
            put("crownOrientation", session.crownOrientation)
            put("sweetSpotRadiusMeters", session.sweetSpotRadiusMeters.toDouble())
            put("totalShots", session.totalShots)
            put("forehandCount", session.forehandCount)
            put("backhandCount", session.backhandCount)
            put("maxSwingSpeedKmh", session.maxSwingSpeedKmh.toDouble())
            put("avgSwingSpeedKmh", session.avgSwingSpeedKmh.toDouble())
            put("avgHeartRateBpm", session.avgHeartRateBpm)
            put("maxHeartRateBpm", session.maxHeartRateBpm)
            if (session.hrRecoveryBpm != null) {
                put("hrRecoveryBpm", session.hrRecoveryBpm)
            }
            put("caloriesKcal", session.caloriesKcal)
            put("breakCount", session.breakCount)
            put("totalBreakSeconds", session.totalBreakSeconds)
            put("activePlaySeconds", session.activePlaySeconds)
            put("shots", shotsArray)
            put("heartRateSamples", hrArray)
        }
    }

    /**
     * Generates a realistic sample match (including 2 water breaks, HR curve, HR recovery & calories)
     * so the user can explore all charts and shot breakdowns immediately.
     */
    fun createDemoSession(): ParsedSessionPayload {
        val now = System.currentTimeMillis()
        val durationSec = 460L // ~7m 40s condensed match demo with 2 water breaks
        val startedAt = now - durationSec * 1000L

        val total = 48
        val shots = (1..total).map { idx ->
            val progress = idx.toFloat() / total
            val isForehand = (idx % 3 != 0)
            val height = when {
                isForehand && idx % 2 == 0 -> "OVERHEAD"
                idx % 5 == 0 -> "UNDERHAND"
                else -> "DRIVE"
            }
            val fatigueFactor = 1.0f - (progress * 0.08f)
            val baseSpeed = when {
                isForehand && height == "OVERHEAD" -> 136f + (sin(idx * 1.3) * 14.0).toFloat()
                isForehand -> 112f + (sin(idx * 0.9) * 10.0).toFloat()
                else -> 96f + (sin(idx * 1.1) * 11.0).toFloat()
            }
            val speedKmh = (baseSpeed * fatigueFactor).coerceIn(68f, 158f)
            val omega = ((speedKmh / 3.6f) * 0.72f) / 0.58f
            val wristMs = (speedKmh / 3.6f) * 0.28f

            val category = when {
                height == "OVERHEAD" && speedKmh >= 122f -> "SMASH"
                height == "OVERHEAD" && speedKmh >= 85f -> "CLEAR"
                height == "OVERHEAD" -> "DROP"
                height == "UNDERHAND" && idx % 10 == 0 -> "NET"
                height == "UNDERHAND" -> "LIFT"
                else -> "DRIVE"
            }

            // Cluster demo shots into 8 rallies with 2 water breaks (120s after rally 3, 135s after rally 6)
            val rallyIndex = (idx - 1) / 6
            val shotInRally = (idx - 1) % 6
            val waterBreakOffsetMs = when {
                rallyIndex >= 6 -> 255_000L
                rallyIndex >= 3 -> 120_000L
                else -> 0L
            }
            val demoElapsedMs = rallyIndex * 22_000L + shotInRally * 1_800L + waterBreakOffsetMs

            MobileShotEntity(
                sessionId = 0L,
                shotIndex = idx,
                timestampNs = demoElapsedMs * 1_000_000L,
                elapsedSessionMs = demoElapsedMs,
                shotType = if (isForehand) "FOREHAND" else "BACKHAND",
                shotHeight = height,
                shotCategory = category,
                swingSpeedKmh = speedKmh,
                estimatedShuttleSpeedKmh = speedKmh * 1.65f,
                wristSpeedMs = wristMs,
                peakAngularVelocityRadPerSec = omega,
                peakAccelG = (7.2f + (speedKmh - 80f) / 14f).coerceIn(5.5f, 15.2f),
                measurementQuality = 0.96f,
                wasSensorClipped = speedKmh >= 150f
            )
        }

        val rallySummary = RallyAnalyzer.analyze(
            elapsedShotTimestampsMs = shots.map { it.elapsedSessionMs },
            totalSessionDurationMs = durationSec * 1000L
        )

        // Generate realistic HR curve every 10s with clear drops during the 2 water breaks
        val hrSamples = (0L..durationSec step 10L).map { sec ->
            val ms = sec * 1000L
            val inBreak = rallySummary.breaks.firstOrNull { ms in it.startElapsedMs..it.endElapsedMs }
            val bpm = if (inBreak != null) {
                val breakProgress = ((ms - inBreak.startElapsedMs).toFloat() / 60_000f).coerceIn(0f, 1.4f)
                (172f - 28f * breakProgress).toInt().coerceIn(124, 174)
            } else {
                (154f + 16f * sin(sec * 0.08).toFloat() + (sec.toFloat() / durationSec) * 10f)
                    .toInt().coerceIn(132, 179)
            }
            MobileHeartRateSampleEntity(
                sessionId = 0L,
                elapsedSessionMs = ms,
                bpm = bpm
            )
        }

        val hrSummary = HeartRateAnalyzer.analyze(
            samples = hrSamples.map { HeartRatePoint(it.elapsedSessionMs, it.bpm) },
            breaks = rallySummary.breaks
        )

        val fhCount = shots.count { it.shotType == "FOREHAND" }
        val bhCount = shots.size - fhCount
        val maxSpeed = shots.maxOf { it.swingSpeedKmh }
        val avgSpeed = shots.map { it.swingSpeedKmh }.average().toFloat()
        val breakSec = rallySummary.totalBreakSeconds.toLong()

        val session = MobileSessionEntity(
            watchSessionId = -now,
            startedAtEpochMs = startedAt,
            endedAtEpochMs = now,
            durationSeconds = durationSec,
            racketHand = "RIGHT",
            crownOrientation = "CROWN_RIGHT",
            sweetSpotRadiusMeters = 0.58f,
            totalShots = shots.size,
            forehandCount = fhCount,
            backhandCount = bhCount,
            maxSwingSpeedKmh = maxSpeed,
            avgSwingSpeedKmh = avgSpeed,
            avgHeartRateBpm = hrSummary.avgBpm,
            maxHeartRateBpm = hrSummary.maxBpm,
            hrRecoveryBpm = hrSummary.hrRecoveryBpm,
            caloriesKcal = 185,
            breakCount = rallySummary.breakCount,
            totalBreakSeconds = breakSec,
            activePlaySeconds = (durationSec - breakSec).coerceAtLeast(0L)
        )
        return ParsedSessionPayload(session, shots, hrSamples)
    }
}
