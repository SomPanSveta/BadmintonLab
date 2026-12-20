package com.badminton.wear.mobile.sync

import android.net.Uri
import android.util.Log
import com.badminton.wear.mobile.BadmintonMobileApp
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File

/**
 * Background listener service on the Android phone that receives:
 * 1. Synced badminton sessions + all shot events via Wear OS `DataClient` (`/badminton/session/<id>`).
 * 2. Raw IMU CSV calibration files via Wear OS `ChannelClient` (`/badminton/imu_csv_export/<filename>`).
 */
class PhoneDataLayerListenerService : WearableListenerService() {

    companion object {
        private const val TAG = "PhoneDataListener"
        const val DATA_PATH_SESSION_PREFIX = "/badminton/session/"
        const val KEY_SESSION_JSON = "session_json"
        const val CHANNEL_PATH_IMU_CSV = "/badminton/imu_csv_export"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        val app = application as BadmintonMobileApp
        val dao = app.database.sessionDao()

        val payloads = mutableListOf<String>()
        for (event in dataEvents) {
            if (event.type == DataEvent.TYPE_CHANGED) {
                val path = event.dataItem.uri.path ?: continue
                if (path.startsWith(DATA_PATH_SESSION_PREFIX)) {
                    val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                    val json = dataMap.getString(KEY_SESSION_JSON)
                    if (!json.isNullOrBlank()) {
                        payloads.add(json)
                    }
                }
            }
        }

        if (payloads.isEmpty()) return

        serviceScope.launch {
            for (json in payloads) {
                runCatching {
                    val parsed = SessionPayloadParser.parse(json)
                    val localId = dao.upsertSessionWithShots(
                        parsed.session,
                        parsed.shots,
                        parsed.heartRateSamples
                    )
                    Log.i(
                        TAG,
                        "Saved synced watch session #${parsed.session.watchSessionId} -> local #$localId " +
                            "(${parsed.shots.size} shots, ${parsed.heartRateSamples.size} HR samples)"
                    )
                }.onFailure {
                    Log.e(TAG, "Failed parsing synced session payload: ${it.message}", it)
                }
            }
        }
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        val path = channel.path
        if (!path.startsWith(CHANNEL_PATH_IMU_CSV)) return

        val fileName = path.substringAfterLast('/').ifBlank {
            "badminton_imu_${System.currentTimeMillis()}.csv"
        }
        val exportDir = File(filesDir, "imu_exports").apply { if (!exists()) mkdirs() }
        val targetFile = File(exportDir, fileName)

        serviceScope.launch {
            runCatching {
                val channelClient = Wearable.getChannelClient(applicationContext)
                channelClient.receiveFile(channel, Uri.fromFile(targetFile), false).await()
                Log.i(TAG, "Receiving raw IMU CSV via ChannelClient -> ${targetFile.absolutePath}")

                // Try linking received CSV to matching watchSessionId (badminton_session_<id>.csv)
                val match = Regex("badminton_session_(\\d+)\\.csv").find(fileName)
                val watchSessionId = match?.groupValues?.getOrNull(1)?.toLongOrNull()
                if (watchSessionId != null) {
                    val dao = (application as BadmintonMobileApp).database.sessionDao()
                    val session = dao.findLatestByWatchSessionId(watchSessionId)
                    if (session != null) {
                        dao.attachCsvPath(session.id, targetFile.absolutePath)
                    }
                }
            }.onFailure {
                Log.e(TAG, "Failed receiving CSV file $fileName: ${it.message}", it)
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
