package com.badminton.wear.mobile.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.badminton.wear.mobile.BadmintonMobileApp
import com.badminton.wear.mobile.ui.screens.DashboardScreen
import com.badminton.wear.mobile.ui.screens.ProgressScreen
import com.badminton.wear.mobile.ui.screens.SessionDetailScreen
import com.badminton.wear.mobile.ui.theme.BadmintonMobileTheme
import com.badminton.wear.mobile.ui.theme.MobileColors

class MobileMainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as BadmintonMobileApp

        setContent {
            BadmintonMobileTheme {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route
                val showBottomBar = currentRoute == "dashboard" || currentRoute == "progress"

                Scaffold(
                    containerColor = MobileColors.Background,
                    bottomBar = {
                        if (showBottomBar) {
                            NavigationBar(containerColor = MobileColors.Surface) {
                                NavigationBarItem(
                                    selected = currentRoute == "dashboard",
                                    onClick = {
                                        navController.navigate("dashboard") {
                                            popUpTo("dashboard") { inclusive = true }
                                            launchSingleTop = true
                                        }
                                    },
                                    icon = { Icon(Icons.Default.History, contentDescription = "Zápasy") },
                                    label = { Text("Zápasy") }
                                )
                                NavigationBarItem(
                                    selected = currentRoute == "progress",
                                    onClick = {
                                        navController.navigate("progress") {
                                            popUpTo("dashboard") { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(Icons.AutoMirrored.Filled.ShowChart, contentDescription = "Trendy") },
                                    label = { Text("Trendy") }
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    NavHost(
                        navController = navController,
                        startDestination = "dashboard",
                        modifier = Modifier.padding(innerPadding)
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
                        composable("progress") {
                            ProgressScreen(dao = app.database.sessionDao())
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
}
