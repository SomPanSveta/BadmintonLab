package com.badminton.wear.mobile

import android.app.Application
import com.badminton.wear.mobile.data.db.MobileBadmintonDatabase
import com.badminton.wear.mobile.sync.WatchSyncManager

class BadmintonMobileApp : Application() {
    lateinit var database: MobileBadmintonDatabase
        private set
    lateinit var watchSyncManager: WatchSyncManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = MobileBadmintonDatabase.getInstance(this)
        watchSyncManager = WatchSyncManager(this, database.sessionDao())
    }
}
