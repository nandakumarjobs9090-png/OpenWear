package com.openwear.data.repository

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("openwear_settings", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_STEPS_GOAL = "steps_goal"
        private const val KEY_HEIGHT_CM = "height_cm"
        private const val KEY_WEIGHT_KG = "weight_kg"
        private const val KEY_UNIT_METRIC = "unit_metric"
        private const val KEY_NOTIFY_STEPS = "notify_steps"
        private const val KEY_NOTIFY_HR = "notify_hr"
        private const val KEY_RAISE_TO_WAKE = "raise_to_wake"
        private const val KEY_CLOCK_24H = "clock_24h"
        private const val KEY_CONTINUOUS_HR = "continuous_hr_24h"
        private const val KEY_AUTO_SPO2 = "auto_spo2"
        private const val KEY_WATCH_NOTIFICATIONS = "watch_notifications"
        private const val KEY_SEDENTARY_ENABLED = "sedentary_enabled"
        private const val KEY_SEDENTARY_INTERVAL = "sedentary_interval"
        private const val KEY_DRINK_ENABLED = "drink_enabled"
        private const val KEY_DRINK_INTERVAL = "drink_interval"
        private const val KEY_DND_ENABLED = "dnd_enabled"
        private const val KEY_DND_START_HOUR = "dnd_start_hour"
        private const val KEY_DND_END_HOUR = "dnd_end_hour"
        private const val KEY_ALARM_ENABLED = "alarm_enabled"
        private const val KEY_ALARM_HOUR = "alarm_hour"
        private const val KEY_ALARM_MINUTE = "alarm_minute"
        private const val DEFAULT_STEPS_GOAL = 8000
        private const val DEFAULT_HEIGHT_CM = 170
        private const val DEFAULT_WEIGHT_KG = 70
    }

    private val _stepsGoal = MutableStateFlow(prefs.getInt(KEY_STEPS_GOAL, DEFAULT_STEPS_GOAL))
    val stepsGoal: StateFlow<Int> = _stepsGoal.asStateFlow()

    private val _heightCm = MutableStateFlow(prefs.getInt(KEY_HEIGHT_CM, DEFAULT_HEIGHT_CM))
    val heightCm: StateFlow<Int> = _heightCm.asStateFlow()

    private val _weightKg = MutableStateFlow(prefs.getInt(KEY_WEIGHT_KG, DEFAULT_WEIGHT_KG))
    val weightKg: StateFlow<Int> = _weightKg.asStateFlow()

    private val _isMetric = MutableStateFlow(prefs.getBoolean(KEY_UNIT_METRIC, true))
    val isMetric: StateFlow<Boolean> = _isMetric.asStateFlow()

    private val _notifySteps = MutableStateFlow(prefs.getBoolean(KEY_NOTIFY_STEPS, true))
    val notifySteps: StateFlow<Boolean> = _notifySteps.asStateFlow()

    private val _notifyHr = MutableStateFlow(prefs.getBoolean(KEY_NOTIFY_HR, false))
    val notifyHr: StateFlow<Boolean> = _notifyHr.asStateFlow()

    private val _raiseToWake = MutableStateFlow(prefs.getBoolean(KEY_RAISE_TO_WAKE, true))
    val raiseToWake: StateFlow<Boolean> = _raiseToWake.asStateFlow()

    private val _clock24h = MutableStateFlow(prefs.getBoolean(KEY_CLOCK_24H, true))
    val clock24h: StateFlow<Boolean> = _clock24h.asStateFlow()

    private val _continuousHr24h = MutableStateFlow(prefs.getBoolean(KEY_CONTINUOUS_HR, true))
    val continuousHr24h: StateFlow<Boolean> = _continuousHr24h.asStateFlow()

    private val _autoSpo2 = MutableStateFlow(prefs.getBoolean(KEY_AUTO_SPO2, false))
    val autoSpo2: StateFlow<Boolean> = _autoSpo2.asStateFlow()

    private val _watchNotifications = MutableStateFlow(prefs.getBoolean(KEY_WATCH_NOTIFICATIONS, true))
    val watchNotifications: StateFlow<Boolean> = _watchNotifications.asStateFlow()

    private val _sedentaryEnabled = MutableStateFlow(prefs.getBoolean(KEY_SEDENTARY_ENABLED, false))
    val sedentaryEnabled: StateFlow<Boolean> = _sedentaryEnabled.asStateFlow()

    private val _sedentaryIntervalMin = MutableStateFlow(prefs.getInt(KEY_SEDENTARY_INTERVAL, 60))
    val sedentaryIntervalMin: StateFlow<Int> = _sedentaryIntervalMin.asStateFlow()

    private val _drinkWaterEnabled = MutableStateFlow(prefs.getBoolean(KEY_DRINK_ENABLED, false))
    val drinkWaterEnabled: StateFlow<Boolean> = _drinkWaterEnabled.asStateFlow()

    private val _drinkWaterIntervalMin = MutableStateFlow(prefs.getInt(KEY_DRINK_INTERVAL, 60))
    val drinkWaterIntervalMin: StateFlow<Int> = _drinkWaterIntervalMin.asStateFlow()

    private val _dndEnabled = MutableStateFlow(prefs.getBoolean(KEY_DND_ENABLED, false))
    val dndEnabled: StateFlow<Boolean> = _dndEnabled.asStateFlow()

    private val _dndStartHour = MutableStateFlow(prefs.getInt(KEY_DND_START_HOUR, 22))
    val dndStartHour: StateFlow<Int> = _dndStartHour.asStateFlow()

    private val _dndEndHour = MutableStateFlow(prefs.getInt(KEY_DND_END_HOUR, 7))
    val dndEndHour: StateFlow<Int> = _dndEndHour.asStateFlow()

    private val _alarmEnabled = MutableStateFlow(prefs.getBoolean(KEY_ALARM_ENABLED, false))
    val alarmEnabled: StateFlow<Boolean> = _alarmEnabled.asStateFlow()

    private val _alarmHour = MutableStateFlow(prefs.getInt(KEY_ALARM_HOUR, 7))
    val alarmHour: StateFlow<Int> = _alarmHour.asStateFlow()

    private val _alarmMinute = MutableStateFlow(prefs.getInt(KEY_ALARM_MINUTE, 0))
    val alarmMinute: StateFlow<Int> = _alarmMinute.asStateFlow()

    /** Stride length in metres derived from height */
    val strideLengthM: Float get() = _heightCm.value * 0.415f / 100f

    fun setStepsGoal(goal: Int) {
        prefs.edit().putInt(KEY_STEPS_GOAL, goal).apply()
        _stepsGoal.value = goal
    }

    fun setHeightCm(height: Int) {
        prefs.edit().putInt(KEY_HEIGHT_CM, height).apply()
        _heightCm.value = height
    }

    fun setWeightKg(weight: Int) {
        prefs.edit().putInt(KEY_WEIGHT_KG, weight).apply()
        _weightKg.value = weight
    }

    fun setIsMetric(metric: Boolean) {
        prefs.edit().putBoolean(KEY_UNIT_METRIC, metric).apply()
        _isMetric.value = metric
    }

    fun setNotifySteps(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY_STEPS, enabled).apply()
        _notifySteps.value = enabled
    }

    fun setNotifyHr(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY_HR, enabled).apply()
        _notifyHr.value = enabled
    }

    fun setRaiseToWake(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RAISE_TO_WAKE, enabled).apply()
        _raiseToWake.value = enabled
    }

    fun setClock24h(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CLOCK_24H, enabled).apply()
        _clock24h.value = enabled
    }

    fun setContinuousHr24h(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CONTINUOUS_HR, enabled).apply()
        _continuousHr24h.value = enabled
    }

    fun setAutoSpo2(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SPO2, enabled).apply()
        _autoSpo2.value = enabled
    }

    fun setWatchNotifications(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WATCH_NOTIFICATIONS, enabled).apply()
        _watchNotifications.value = enabled
    }

    fun setSedentaryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SEDENTARY_ENABLED, enabled).apply()
        _sedentaryEnabled.value = enabled
    }

    fun setSedentaryIntervalMin(minutes: Int) {
        prefs.edit().putInt(KEY_SEDENTARY_INTERVAL, minutes).apply()
        _sedentaryIntervalMin.value = minutes
    }

    fun setDrinkWaterEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DRINK_ENABLED, enabled).apply()
        _drinkWaterEnabled.value = enabled
    }

    fun setDrinkWaterIntervalMin(minutes: Int) {
        prefs.edit().putInt(KEY_DRINK_INTERVAL, minutes).apply()
        _drinkWaterIntervalMin.value = minutes
    }

    fun setDndEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DND_ENABLED, enabled).apply()
        _dndEnabled.value = enabled
    }

    fun setDndStartHour(hour: Int) {
        prefs.edit().putInt(KEY_DND_START_HOUR, hour.coerceIn(0, 23)).apply()
        _dndStartHour.value = hour.coerceIn(0, 23)
    }

    fun setDndEndHour(hour: Int) {
        prefs.edit().putInt(KEY_DND_END_HOUR, hour.coerceIn(0, 23)).apply()
        _dndEndHour.value = hour.coerceIn(0, 23)
    }

    fun setAlarmEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALARM_ENABLED, enabled).apply()
        _alarmEnabled.value = enabled
    }

    fun setAlarmHour(hour: Int) {
        prefs.edit().putInt(KEY_ALARM_HOUR, hour.coerceIn(0, 23)).apply()
        _alarmHour.value = hour.coerceIn(0, 23)
    }

    fun setAlarmMinute(minute: Int) {
        prefs.edit().putInt(KEY_ALARM_MINUTE, minute.coerceIn(0, 59)).apply()
        _alarmMinute.value = minute.coerceIn(0, 59)
    }

    /** Compute calories burned from step count using MET-based formula */
    fun computeCalories(steps: Int): Int {
        val weightKg = _weightKg.value.toFloat()
        return (steps * weightKg * 0.0005f).toInt()
    }

    /** Compute distance in metres from step count using stride length formula */
    fun computeDistanceMeters(steps: Int): Float {
        return steps * strideLengthM
    }
}
