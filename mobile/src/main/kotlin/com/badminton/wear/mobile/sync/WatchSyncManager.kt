package com.badminton.wear.mobile.sync

import android.content.Context
import android.util.Log
import com.badminton.wear.mobile.data.db.MobileSessionDao
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await

data class WatchConnectionStatus(
    val isConnected: Boolean,
    val watchName: String? = null,
    val lastSyncMessage: String? = null
)

/**
 * Actively queries connected Wear OS nodes and pulls any pending `/badminton/session/` DataItems
 * from Google Play Services DataClient on demand.
 */
class WatchSyncManager(
    private val context: Context,
    private val dao: MobileSessionDao
) {
    companion object {
        private const val TAG = "WatchSyncManager"
    }

    suspend fun refreshConnectionAndSync(): WatchConnectionStatus {
        val watchName = runCatching {
            val nodes = Wearable.getNodeClient(context).connectedNodes.await()
            val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
            node?.displayName
        }.getOrNull()

        var syncedCount = 0
        val syncError = runCatching {
            val buffer = Wearable.getDataClient(context).dataItems.await()
            try {
                for (item in buffer) {
                    val path = item.uri.path ?: continue
                    if (!path.startsWith(PhoneDataLayerListenerService.DATA_PATH_SESSION_PREFIX)) continue
                    val json = DataMapItem.fromDataItem(item).dataMap
                        .getString(PhoneDataLayerListenerService.KEY_SESSION_JSON)
                        ?: continue
                    val parsed = SessionPayloadParser.parse(json)
                    dao.upsertSessionWithShots(parsed.session, parsed.shots, parsed.heartRateSamples)
                    syncedCount++
                }
            } finally {
                buffer.release()
            }
        }.exceptionOrNull()

        if (syncError != null) {
            Log.w(TAG, "DataClient manual sync note: ${syncError.message}")
        }

        val message = when {
            syncedCount > 0 -> "Synchronizované zápasy: $syncedCount"
            watchName != null -> "Pripojené k $watchName (žiadne nové zápasy)"
            else -> "Hodinky nie sú pripojené"
        }

        return WatchConnectionStatus(
            isConnected = watchName != null,
            watchName = watchName,
            lastSyncMessage = message
        )
    }
}
