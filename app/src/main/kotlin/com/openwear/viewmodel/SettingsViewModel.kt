package com.openwear.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openwear.ble.BleManager
import com.openwear.data.repository.AppUpdater
import com.openwear.data.repository.SettingsRepository
import com.openwear.data.repository.UpdateState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val bleManager: BleManager,
    private val appUpdater: AppUpdater
) : ViewModel() {

    val updateState: StateFlow<UpdateState> = appUpdater.state

    fun checkForUpdate() {
        viewModelScope.launch { appUpdater.checkForUpdate() }
    }

    fun installUpdate(apkUrl: String) {
        viewModelScope.launch { appUpdater.downloadAndInstall(apkUrl) }
    }

    val stepsGoal: StateFlow<Int> = settings.stepsGoal
    val heightCm: StateFlow<Int> = settings.heightCm
    val weightKg: StateFlow<Int> = settings.weightKg
    val isMetric: StateFlow<Boolean> = settings.isMetric
    val notifySteps: StateFlow<Boolean> = settings.notifySteps
    val notifyHr: StateFlow<Boolean> = settings.notifyHr

    val raiseToWake: StateFlow<Boolean> = settings.raiseToWake
    val clock24h: StateFlow<Boolean> = settings.clock24h
    val continuousHr24h: StateFlow<Boolean> = settings.continuousHr24h
    val autoSpo2: StateFlow<Boolean> = settings.autoSpo2
    val watchNotifications: StateFlow<Boolean> = settings.watchNotifications
    val sedentaryEnabled: StateFlow<Boolean> = settings.sedentaryEnabled
    val sedentaryIntervalMin: StateFlow<Int> = settings.sedentaryIntervalMin
    val drinkWaterEnabled: StateFlow<Boolean> = settings.drinkWaterEnabled
    val drinkWaterIntervalMin: StateFlow<Int> = settings.drinkWaterIntervalMin
    val dndEnabled: StateFlow<Boolean> = settings.dndEnabled
    val dndStartHour: StateFlow<Int> = settings.dndStartHour
    val dndEndHour: StateFlow<Int> = settings.dndEndHour
    val alarmEnabled: StateFlow<Boolean> = settings.alarmEnabled
    val alarmHour: StateFlow<Int> = settings.alarmHour
    val alarmMinute: StateFlow<Int> = settings.alarmMinute

    fun setStepsGoal(goal: Int) { settings.setStepsGoal(goal); bleManager.applyWatchSettings() }
    fun setHeightCm(h: Int) { settings.setHeightCm(h); bleManager.applyWatchSettings() }
    fun setWeightKg(w: Int) { settings.setWeightKg(w); bleManager.applyWatchSettings() }
    fun setIsMetric(m: Boolean) { settings.setIsMetric(m); bleManager.applyWatchSettings() }
    fun setNotifySteps(e: Boolean) = settings.setNotifySteps(e)
    fun setNotifyHr(e: Boolean) = settings.setNotifyHr(e)

    fun setRaiseToWake(e: Boolean) { settings.setRaiseToWake(e); bleManager.applyWatchSettings() }
    fun setClock24h(e: Boolean) { settings.setClock24h(e); bleManager.applyWatchSettings() }
    fun setContinuousHr24h(e: Boolean) { settings.setContinuousHr24h(e); bleManager.applyWatchSettings() }
    fun setAutoSpo2(e: Boolean) { settings.setAutoSpo2(e); bleManager.applyWatchSettings() }
    fun setWatchNotifications(e: Boolean) = settings.setWatchNotifications(e)
    fun setSedentaryEnabled(e: Boolean) { settings.setSedentaryEnabled(e); bleManager.applyWatchSettings() }
    fun setSedentaryIntervalMin(m: Int) { settings.setSedentaryIntervalMin(m); bleManager.applyWatchSettings() }
    fun setDrinkWaterEnabled(e: Boolean) { settings.setDrinkWaterEnabled(e); bleManager.applyWatchSettings() }
    fun setDrinkWaterIntervalMin(m: Int) { settings.setDrinkWaterIntervalMin(m); bleManager.applyWatchSettings() }
    fun setDndEnabled(e: Boolean) { settings.setDndEnabled(e); bleManager.applyWatchSettings() }
    fun setDndStartHour(h: Int) { settings.setDndStartHour(h); bleManager.applyWatchSettings() }
    fun setDndEndHour(h: Int) { settings.setDndEndHour(h); bleManager.applyWatchSettings() }
    fun setAlarmEnabled(e: Boolean) { settings.setAlarmEnabled(e); bleManager.applyWatchSettings() }
    fun setAlarmHour(h: Int) { settings.setAlarmHour(h); bleManager.applyWatchSettings() }
    fun setAlarmMinute(m: Int) { settings.setAlarmMinute(m); bleManager.applyWatchSettings() }
}
