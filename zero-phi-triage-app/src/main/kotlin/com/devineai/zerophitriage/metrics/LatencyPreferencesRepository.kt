package com.devineai.zerophitriage.metrics

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

val Context.latencyPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "latency_telemetry_prefs"
)

data class LatencyPreferences(
  val selectedModelName: String = DEFAULT_MODEL_NAME,
  val alertThresholdMs: Long = DEFAULT_ALERT_THRESHOLD_MS
) {
  companion object {
    const val DEFAULT_MODEL_NAME = "gemini-nano"
    const val DEFAULT_ALERT_THRESHOLD_MS = 1_500L
  }
}

class LatencyPreferencesRepository(
  private val dataStore: DataStore<Preferences>
) {
  val preferencesFlow: Flow<LatencyPreferences> = dataStore.data
    .catch { exception ->
      if (exception is IOException) {
        emit(emptyPreferences())
      } else {
        throw exception
      }
    }
    .map { prefs ->
      val savedModel = prefs[KEY_SELECTED_MODEL]
        ?.let { TelemetrySlugValidator.validate(it).getOrNull() }
        ?: LatencyPreferences.DEFAULT_MODEL_NAME
      val savedThreshold = prefs[KEY_ALERT_THRESHOLD_MS]
        ?.takeIf { it > 0L }
        ?: LatencyPreferences.DEFAULT_ALERT_THRESHOLD_MS
      LatencyPreferences(
        selectedModelName = savedModel,
        alertThresholdMs = savedThreshold
      )
    }

  suspend fun savePreferences(modelName: String, thresholdMs: Long) {
    val safeModel = TelemetrySlugValidator.requireSafeSlug(modelName, "selectedModelName")
    require(thresholdMs > 0L) { "Alert threshold must be greater than 0 ms." }
    dataStore.edit { prefs ->
      prefs[KEY_SELECTED_MODEL] = safeModel
      prefs[KEY_ALERT_THRESHOLD_MS] = thresholdMs
    }
  }

  private companion object {
    val KEY_SELECTED_MODEL = stringPreferencesKey("selected_model_name")
    val KEY_ALERT_THRESHOLD_MS = longPreferencesKey("latency_alert_threshold_ms")
  }
}
