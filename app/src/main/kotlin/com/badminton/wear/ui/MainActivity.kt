package com.badminton.wear.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.wear.ambient.AmbientLifecycleObserver
import com.badminton.wear.BadmintonApp
import com.badminton.wear.ui.navigation.BadmintonNavHost
import com.badminton.wear.ui.permissions.PermissionGate
import com.badminton.wear.ui.theme.BadmintonTheme

/**
 * Single-activity Wear OS Compose host with Always-On / 1 Hz LTPO Ambient mode support.
 */
class MainActivity : ComponentActivity() {

    private var isAmbient by mutableStateOf(false)

    private val ambientCallback = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            isAmbient = true
        }

        override fun onExitAmbient() {
            isAmbient = false
        }

        override fun onUpdateAmbient() {
            // Compose observes live StateFlow; 1 Hz LTPO refresh renders updated metrics cleanly
        }
    }

    private lateinit var ambientObserver: AmbientLifecycleObserver

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ambientObserver = AmbientLifecycleObserver(this, ambientCallback)
        lifecycle.addObserver(ambientObserver)

        val app = application as BadmintonApp

        setContent {
            BadmintonTheme {
                PermissionGate {
                    BadmintonNavHost(
                        app = app,
                        isAmbient = isAmbient
                    )
                }
            }
        }
    }
}
