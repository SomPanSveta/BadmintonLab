package com.badminton.wear.mobile.sync

import com.badminton.wear.mobile.data.db.MobileSessionEntity
import com.badminton.wear.mobile.data.db.MobileShotEntity
import org.json.JSONObject
import kotlin.math.sin

object SessionPayloadParser {

    fun parse(jsonString: String): Pair<MobileSessionEntity, List<MobileShotEntity>> {
        val root = JSONObject(jsonString)
        val session = MobileSessionEntity(
            watchSessionId = root.getLong("watchSessionId"),
            startedAtEpochMs = root.getLong("startedAtEpochMs"),
            endedAtEpochMs = root.optLong("endedAtEpochMs", System.currentTimeMillis()),
            durationSeconds = root.optLong("durationSeconds", 0L),
            racketHand = root.optString("racketHand", "RIGHT"),
            crownOrientation = root.optString("crownOrientation", "CROWN_RIGHT"),
            sweetSpotRadiusMeters = root.optDouble("sweetSpotRadiusMeters", 0.58).toFloat(),
            totalShots = root.optInt("totalShots", 0),
            forehandCount = root.optInt("forehandCount", 0),
            backhandCount = root.optInt("backhandCount", 0),
            maxSwingSpeedKmh = root.optDouble("maxSwingSpeedKmh", 0.0).toFloat(),
            avgSwingSpeedKmh = root.optDouble("avgSwingSpeedKmh", 0.0).toFloat(),
            avgHeartRateBpm = root.optInt("avgHeartRateBpm", 0)
        )

        val shotsArray = root.optJSONArray("shots")
        val shots = mutableListOf<MobileShotEntity>()
        if (shotsArray != null) {
            for (i in 0 until shotsArray.length()) {
                val obj = shotsArray.getJSONObject(i)
                shots.add(
                    MobileShotEntity(
                        sessionId = 0L,
                        shotIndex = obj.optInt("shotIndex", i + 1),
                        timestampNs = obj.optLong("timestampNs", 0L),
                        elapsedSessionMs = obj.optLong("elapsedSessionMs", 0L),
                        shotType = obj.optString("shotType", "FOREHAND"),
                        shotHeight = obj.optString("shotHeight", "DRIVE"),
                        swingSpeedKmh = obj.optDouble("swingSpeedKmh", 0.0).toFloat(),
                        estimatedShuttleSpeedKmh = obj.optDouble("estimatedShuttleSpeedKmh", 0.0).toFloat(),
                        wristSpeedMs = obj.optDouble("wristSpeedMs", 0.0).toFloat(),
                        peakAngularVelocityRadPerSec = obj.optDouble("peakAngularVelocityRadPerSec", 0.0).toFloat(),
                        peakAccelG = obj.optDouble("peakAccelG", 0.0).toFloat()
                    )
                )
            }
        }
        return session to shots
    }

    /**
     * Generates a realistic sample match so the user can explore all charts and shot breakdowns
     * on the phone immediately before pairing their first live session.
     */
    fun createDemoSession(): Pair<MobileSessionEntity, List<MobileShotEntity>> {
        val now = System.currentTimeMillis()
        val durationSec = 2460L // 41 min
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
            // Slight realistic fatigue drop in 2nd half (~6%)
            val fatigueFactor = 1.0f - (progress * 0.09f)
            val baseSpeed = when {
                isForehand && height == "OVERHEAD" -> 136f + (sin(idx * 1.3) * 14.0).toFloat()
                isForehand -> 112f + (sin(idx * 0.9) * 10.0).toFloat()
                else -> 96f + (sin(idx * 1.1) * 11.0).toFloat()
            }
            val speedKmh = (baseSpeed * fatigueFactor).coerceIn(68f, 158f)
            val omega = ((speedKmh / 3.6f) * 0.72f) / 0.58f
            val wristMs = (speedKmh / 3.6f) * 0.28f

            MobileShotEntity(
                sessionId = 0L,
                shotIndex = idx,
                timestampNs = idx * 50_000_000_000L,
                elapsedSessionMs = (progress * durationSec * 1000L).toLong(),
                shotType = if (isForehand) "FOREHAND" else "BACKHAND",
                shotHeight = height,
                swingSpeedKmh = speedKmh,
                estimatedShuttleSpeedKmh = speedKmh * 1.65f,
                wristSpeedMs = wristMs,
                peakAngularVelocityRadPerSec = omega,
                peakAccelG = (7.2f + (speedKmh - 80f) / 14f).coerceIn(5.5f, 15.2f)
            )
        }

        val fhCount = shots.count { it.shotType == "FOREHAND" }
        val bhCount = shots.size - fhCount
        val maxSpeed = shots.maxOf { it.swingSpeedKmh }
        val avgSpeed = shots.map { it.swingSpeedKmh }.average().toFloat()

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
            avgHeartRateBpm = 149
        )
        return session to shots
    }
}
