package com.badminton.wear

import android.app.Application
import com.badminton.wear.data.db.BadmintonDatabase
import com.badminton.wear.data.export.DataLayerExporter
import com.badminton.wear.data.preferences.UserSettingsRepository
import com.badminton.wear.service.SessionStateHolder

class BadmintonApp : Application() {
    lateinit var settingsRepository: UserSettingsRepository
        private set
    lateinit var database: BadmintonDatabase
        private set
    lateinit var sessionStateHolder: SessionStateHolder
        private set
    lateinit var dataLayerExporter: DataLayerExporter
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = UserSettingsRepository(this)
        database = BadmintonDatabase.getInstance(this)
        sessionStateHolder = SessionStateHolder()
        dataLayerExporter = DataLayerExporter(this)
    }
}
