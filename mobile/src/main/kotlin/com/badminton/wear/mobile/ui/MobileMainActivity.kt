package com.badminton.wear.mobile.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.badminton.wear.mobile.BadmintonMobileApp
import com.badminton.wear.mobile.ui.screens.DashboardScreen
import com.badminton.wear.mobile.ui.screens.SessionDetailScreen
import com.badminton.wear.mobile.ui.theme.BadmintonMobileTheme

class MobileMainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as BadmintonMobileApp

        setContent {
            BadmintonMobileTheme {
                val navController = rememberNavController()
                NavHost(
                    navController = navController,
                    startDestination = "dashboard"
                ) {
                    composable("dashboard") {
                        DashboardScreen(
                            dao = app.database.sessionDao(),
                            syncManager = app.watchSyncManager,
                            onOpenSession = { sessionId ->
                                navController.navigate("session/$sessionId")
                            }
                        )
                    }
                    composable(
                        route = "session/{sessionId}",
                        arguments = listOf(navArgument("sessionId") { type = NavType.LongType })
                    ) { entry ->
                        val sessionId = entry.arguments?.getLong("sessionId") ?: return@composable
                        SessionDetailScreen(
                            sessionId = sessionId,
                            dao = app.database.sessionDao(),
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
