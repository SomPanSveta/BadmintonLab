package com.badminton.wear.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.badminton.wear.dsp.CoordinateNormalizer
import com.badminton.wear.dsp.CrownOrientation
import com.badminton.wear.dsp.RacketHand
import com.badminton.wear.dsp.ShuttleType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.badmintonDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "badminton_user_settings"
)

data class UserSettings(
    val racketHand: RacketHand = RacketHand.RIGHT,
    val crownOrientation: CrownOrientation = CrownOrientation.CROWN_RIGHT,
    val sweetSpotRadiusMeters: Float = 0.58f,
    val shuttleType: ShuttleType = ShuttleType.FEATHER,
    val stringTensionLbs: Float = 24.0f,
    val debugCsvEnabled: Boolean = false,
    val onboardingCompleted: Boolean = false
)

class UserSettingsRepository(private val context: Context) {

    private object Keys {
        val RACKET_HAND = stringPreferencesKey("racket_hand")
        val CROWN_ORIENTATION = stringPreferencesKey("crown_orientation")
        val SWEET_SPOT_RADIUS = floatPreferencesKey("sweet_spot_radius_m")
        val SHUTTLE_TYPE = stringPreferencesKey("shuttle_type")
        val STRING_TENSION_LBS = floatPreferencesKey("string_tension_lbs")
        val DEBUG_CSV_ENABLED = booleanPreferencesKey("debug_csv_enabled")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }

    val settingsFlow: Flow<UserSettings> = context.badmintonDataStore.data.map { prefs ->
        val hand = prefs[Keys.RACKET_HAND]?.let {
            runCatching { RacketHand.valueOf(it) }.getOrNull()
        } ?: RacketHand.RIGHT

        val crown = prefs[Keys.CROWN_ORIENTATION]?.let {
            runCatching { CrownOrientation.valueOf(it) }.getOrNull()
        } ?: CoordinateNormalizer.recommendedCrownFor(hand)

        val shuttle = prefs[Keys.SHUTTLE_TYPE]?.let {
            runCatching { ShuttleType.valueOf(it) }.getOrNull()
        } ?: ShuttleType.FEATHER

        UserSettings(
            racketHand = hand,
            crownOrientation = crown,
            sweetSpotRadiusMeters = (prefs[Keys.SWEET_SPOT_RADIUS] ?: 0.58f).coerceIn(0.45f, 0.75f),
            shuttleType = shuttle,
            stringTensionLbs = (prefs[Keys.STRING_TENSION_LBS] ?: 24.0f).coerceIn(18f, 32f),
            debugCsvEnabled = prefs[Keys.DEBUG_CSV_ENABLED] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false
        )
    }

    suspend fun setRacketHand(hand: RacketHand, autoSelectRecommendedCrown: Boolean = true) {
        context.badmintonDataStore.edit { prefs ->
            prefs[Keys.RACKET_HAND] = hand.name
            if (autoSelectRecommendedCrown) {
                prefs[Keys.CROWN_ORIENTATION] = CoordinateNormalizer.recommendedCrownFor(hand).name
            }
        }
    }

    suspend fun setCrownOrientation(orientation: CrownOrientation) {
        context.badmintonDataStore.edit { prefs ->
            prefs[Keys.CROWN_ORIENTATION] = orientation.name
        }
    }

    suspend fun setSweetSpotRadius(radiusMeters: Float) {
        context.badmintonDataStore.edit { prefs ->
            prefs[Keys.SWEET_SPOT_RADIUS] = radiusMeters.coerceIn(0.45f, 0.75f)
        }
    }

    suspend fun setShuttleType(shuttleType: ShuttleType) {
        context.badmintonDataStore.edit { prefs ->
            prefs[Keys.SHUTTLE_TYPE] = shuttleType.name
        }
    }

    suspend fun setStringTensionLbs(tensionLbs: Float) {
        context.badmintonDataStore.edit { prefs ->
            prefs[Keys.STRING_TENSION_LBS] = tensionLbs.coerceIn(18f, 32f)
        }
    }

    suspend fun setDebugCsvEnabled(enabled: Boolean) {
        context.badmintonDataStore.edit { prefs ->
            prefs[Keys.DEBUG_CSV_ENABLED] = enabled
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.badmintonDataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_COMPLETED] = completed
        }
    }
}
