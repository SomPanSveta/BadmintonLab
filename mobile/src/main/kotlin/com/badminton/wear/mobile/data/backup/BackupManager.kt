package com.badminton.wear.mobile.data.backup

import android.content.Context
import android.net.Uri
import com.badminton.wear.mobile.data.db.MobileSessionDao
import com.badminton.wear.mobile.sync.SessionPayloadParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full-history JSON backup & non-destructive restore via Android Storage Access Framework (SAF)
 * — supports saving/restoring directly to Google Drive, OneDrive, or local phone storage.
 */
object BackupManager {

    private const val BACKUP_FORMAT_VERSION = 1

    data class RestoreResult(
        val importedSessions: Int,
        val totalShotsRestored: Int
    )

    suspend fun exportBackupToUri(
        context: Context,
        dao: MobileSessionDao,
        destinationUri: Uri
    ): Int = withContext(Dispatchers.IO) {
        val sessions = dao.getAllSessions()
        val sessionsArray = JSONArray()

        for (session in sessions) {
            val shots = dao.getShotsForSession(session.id)
            val hrSamples = dao.getHeartRateSamplesForSession(session.id)
            sessionsArray.put(SessionPayloadParser.toJsonObject(session, shots, hrSamples))
        }

        val root = JSONObject().apply {
            put("app", "BadmintonLab")
            put("formatVersion", BACKUP_FORMAT_VERSION)
            put("exportedAtEpochMs", System.currentTimeMillis())
            put("sessions", sessionsArray)
        }

        context.contentResolver.openOutputStream(destinationUri)?.use { stream ->
            stream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(root.toString(2))
            }
        } ?: error("Nepodarilo sa otvoriť cieľový súbor pre zápis zálohy.")

        sessions.size
    }

    suspend fun importBackupFromUri(
        context: Context,
        dao: MobileSessionDao,
        sourceUri: Uri
    ): RestoreResult = withContext(Dispatchers.IO) {
        val rawJson = context.contentResolver.openInputStream(sourceUri)?.use { stream ->
            stream.bufferedReader(Charsets.UTF_8).readText()
        } ?: error("Nepodarilo sa prečítať súbor zálohy.")

        val root = JSONObject(rawJson)
        val sessionsArray = root.optJSONArray("sessions")
            ?: error("Neplatný formát zálohy BadmintonLab.")

        var importedCount = 0
        var totalShots = 0

        for (i in 0 until sessionsArray.length()) {
            val sessionJson = sessionsArray.getJSONObject(i).toString()
            val parsed = SessionPayloadParser.parse(sessionJson)
            dao.upsertSessionWithShots(parsed.session, parsed.shots, parsed.heartRateSamples)
            importedCount++
            totalShots += parsed.shots.size
        }

        RestoreResult(importedSessions = importedCount, totalShotsRestored = totalShots)
    }
}
