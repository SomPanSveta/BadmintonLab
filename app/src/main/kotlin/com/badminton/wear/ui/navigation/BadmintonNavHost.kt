package com.badminton.wear.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.badminton.wear.BadmintonApp
import com.badminton.wear.service.BadmintonTrackingService
import com.badminton.wear.ui.screens.ActiveWorkoutScreen
import com.badminton.wear.ui.screens.OnboardingSettingsScreen
import com.badminton.wear.ui.screens.SensorInfoScreen
import com.badminton.wear.ui.screens.SessionSummaryScreen

object Routes {
    const val SETTINGS = "settings"
    const val SENSOR_INFO = "sensor_info"
    const val WORKOUT = "workout"
    const val SUMMARY = "summary/{sessionId}"

    fun summary(sessionId: Long): String = "summary/$sessionId"
}

@Composable
fun BadmintonNavHost(
    app: BadmintonApp,
    isAmbient: Boolean
) {
    val context = LocalContext.current
    val navController = rememberSwipeDismissableNavController()
    val workoutState by app.sessionStateHolder.state.collectAsStateWithLifecycle()
    val latestSession by app.database.sessionDao()
        .observeLatestSession()
        .collectAsStateWithLifecycle(initialValue = null)

    val startDestination = if (workoutState.isTracking) Routes.WORKOUT else Routes.SETTINGS

    SwipeDismissableNavHost(
        navController = navController,
        startDestination = startDestination
    ) {
        composable(Routes.SETTINGS) {
            OnboardingSettingsScreen(
                settingsRepository = app.settingsRepository,
                lastSessionId = workoutState.lastCompletedSessionId ?: latestSession?.id,
                onStartWorkout = {
                    BadmintonTrackingService.sendCommand(context, BadmintonTrackingService.ACTION_START)
                    navController.navigate(Routes.WORKOUT) {
                        launchSingleTop = true
                    }
                },
                onOpenSensorInfo = {
                    navController.navigate(Routes.SENSOR_INFO)
                },
                onOpenLastSummary = { sessionId ->
                    navController.navigate(Routes.summary(sessionId))
                }
            )
        }

        composable(Routes.SENSOR_INFO) {
            SensorInfoScreen()
        }

        composable(Routes.WORKOUT) {
            // Automatically navigate to post-session summary once service finalizes stop
            val completedId = workoutState.lastCompletedSessionId
            LaunchedEffect(workoutState.isTracking, completedId) {
                if (!workoutState.isTracking && completedId != null) {
                    navController.navigate(Routes.summary(completedId)) {
                        popUpTo(Routes.WORKOUT) { inclusive = true }
                    }
                }
            }

            ActiveWorkoutScreen(
                state = workoutState,
                isAmbient = isAmbient,
                onTogglePause = {
                    val action = if (workoutState.isPaused) {
                        BadmintonTrackingService.ACTION_RESUME
                    } else {
                        BadmintonTrackingService.ACTION_PAUSE
                    }
                    BadmintonTrackingService.sendCommand(context, action)
                },
                onStopWorkout = {
                    BadmintonTrackingService.sendCommand(context, BadmintonTrackingService.ACTION_STOP)
                }
            )
        }

        composable(
            route = Routes.SUMMARY,
            arguments = listOf(navArgument("sessionId") { type = NavType.LongType })
        ) { backStackEntry ->
            val sessionId = backStackEntry.arguments?.getLong("sessionId") ?: return@composable
            SessionSummaryScreen(
                sessionId = sessionId,
                sessionDao = app.database.sessionDao(),
                exporter = app.dataLayerExporter,
                onDone = {
                    navController.navigate(Routes.SETTINGS) {
                        popUpTo(Routes.SETTINGS) { inclusive = true }
                    }
                }
            )
        }
    }
}
