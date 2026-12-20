package com.badminton.wear.service

import com.badminton.wear.dsp.ShotEventData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ActiveWorkoutState(
    val isTracking: Boolean = false,
    val isPaused: Boolean = false,
    val activeSessionId: Long? = null,
    val lastCompletedSessionId: Long? = null,
    val elapsedSeconds: Long = 0L,
    val heartRateBpm: Int = 0,
    val totalShots: Int = 0,
    val forehandCount: Int = 0,
    val backhandCount: Int = 0,
    val maxSwingSpeedKmh: Float = 0f,
    val lastShot: ShotEventData? = null,
    val isGyroCalibrated: Boolean = false,
    val isOnBreak: Boolean = false,
    val currentBreakSeconds: Long = 0L,
    val totalBreakSeconds: Long = 0L,
    val breakCount: Int = 0,
    val isDebugCsvActive: Boolean = false,
    val fifoDiagnosticNote: String = ""
)

/**
 * In-process singleton state bridge between [BadmintonTrackingService] and Wear OS Compose screens.
 */
class SessionStateHolder {
    private val _state = MutableStateFlow(ActiveWorkoutState())
    val state: StateFlow<ActiveWorkoutState> = _state.asStateFlow()

    fun update(transform: (ActiveWorkoutState) -> ActiveWorkoutState) {
        _state.update(transform)
    }

    fun resetForNewSession(sessionId: Long, debugCsvActive: Boolean, fifoNote: String) {
        _state.value = ActiveWorkoutState(
            isTracking = true,
            isPaused = false,
            activeSessionId = sessionId,
            lastCompletedSessionId = _state.value.lastCompletedSessionId,
            isDebugCsvActive = debugCsvActive,
            fifoDiagnosticNote = fifoNote
        )
    }

    fun markCompleted(sessionId: Long) {
        _state.update {
            it.copy(
                isTracking = false,
                isPaused = false,
                activeSessionId = null,
                lastCompletedSessionId = sessionId
            )
        }
    }
}
