package com.openwear.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.openwear.BuildConfig
import com.openwear.data.repository.UpdateState
import com.openwear.ui.components.StatCard
import com.openwear.ui.theme.*
import com.openwear.viewmodel.SettingsViewModel

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val stepsGoal by viewModel.stepsGoal.collectAsState()
    val heightCm by viewModel.heightCm.collectAsState()
    val weightKg by viewModel.weightKg.collectAsState()
    val isMetric by viewModel.isMetric.collectAsState()
    val notifySteps by viewModel.notifySteps.collectAsState()
    val notifyHr by viewModel.notifyHr.collectAsState()

    val raiseToWake by viewModel.raiseToWake.collectAsState()
    val clock24h by viewModel.clock24h.collectAsState()
    val continuousHr24h by viewModel.continuousHr24h.collectAsState()
    val autoSpo2 by viewModel.autoSpo2.collectAsState()
    val watchNotifications by viewModel.watchNotifications.collectAsState()
    val sedentaryEnabled by viewModel.sedentaryEnabled.collectAsState()
    val sedentaryIntervalMin by viewModel.sedentaryIntervalMin.collectAsState()
    val drinkWaterEnabled by viewModel.drinkWaterEnabled.collectAsState()
    val drinkWaterIntervalMin by viewModel.drinkWaterIntervalMin.collectAsState()
    val dndEnabled by viewModel.dndEnabled.collectAsState()
    val dndStartHour by viewModel.dndStartHour.collectAsState()
    val dndEndHour by viewModel.dndEndHour.collectAsState()
    val alarmEnabled by viewModel.alarmEnabled.collectAsState()
    val alarmHour by viewModel.alarmHour.collectAsState()
    val alarmMinute by viewModel.alarmMinute.collectAsState()
    val updateState by viewModel.updateState.collectAsState()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .background(MaterialTheme.colorScheme.background),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 100.dp, top = 8.dp)
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    "Settings",
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    "Personalise your OpenWear experience",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Activity Goals
        item {
            SettingsSection(title = "Activity Goals", icon = Icons.Default.Flag, tint = TealPrimary) {
                NumberStepSetting(
                    label = "Daily Steps Goal",
                    value = stepsGoal,
                    step = 500,
                    min = 1000,
                    max = 30000,
                    unit = "steps",
                    onValueChange = viewModel::setStepsGoal
                )
            }
        }

        // User Profile
        item {
            SettingsSection(title = "User Profile", icon = Icons.Default.Person, tint = BluePrimary) {
                Text(
                    "Used to calculate calories burned and distance walked accurately.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                NumberStepSetting(
                    label = "Height",
                    value = heightCm,
                    step = 1,
                    min = 100,
                    max = 250,
                    unit = "cm",
                    onValueChange = viewModel::setHeightCm
                )
                Spacer(Modifier.height(12.dp))
                NumberStepSetting(
                    label = "Weight",
                    value = weightKg,
                    step = 1,
                    min = 30,
                    max = 200,
                    unit = "kg",
                    onValueChange = viewModel::setWeightKg
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Units", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            if (isMetric) "Metric (km, °C)" else "Imperial (mi, °F)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = isMetric,
                        onCheckedChange = viewModel::setIsMetric,
                        colors = SwitchDefaults.colors(checkedThumbColor = TealPrimary, checkedTrackColor = TealPrimary.copy(alpha = 0.4f))
                    )
                }
            }
        }

        // Notifications
        item {
            SettingsSection(title = "Notifications", icon = Icons.Default.Notifications, tint = OrangePrimary) {
                ToggleSetting(
                    label = "Daily Step Goal Alert",
                    description = "Notify when you reach your step goal",
                    checked = notifySteps,
                    onCheckedChange = viewModel::setNotifySteps
                )
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "Heart Rate Alert",
                    description = "Notify on abnormal heart rate readings",
                    checked = notifyHr,
                    onCheckedChange = viewModel::setNotifyHr
                )
            }
        }

        // Watch Controls & Reminders
        item {
            SettingsSection(title = "Watch Controls & Reminders", icon = Icons.Default.Watch, tint = TealPrimary) {
                ToggleSetting(
                    label = "Forward Phone Notifications",
                    description = "Push WhatsApp, SMS, and app alerts to watch",
                    checked = watchNotifications,
                    onCheckedChange = viewModel::setWatchNotifications
                )
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "24-Hour Clock",
                    description = "Use 24h time format on the watch",
                    checked = clock24h,
                    onCheckedChange = viewModel::setClock24h
                )
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "Raise-to-Wake",
                    description = "Turn on watch screen when raising your wrist",
                    checked = raiseToWake,
                    onCheckedChange = viewModel::setRaiseToWake
                )
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "24h Continuous Heart Rate",
                    description = "Record 10-minute HR bins throughout the day",
                    checked = continuousHr24h,
                    onCheckedChange = viewModel::setContinuousHr24h
                )
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "Auto SpO2 Monitoring",
                    description = "Periodically measure blood oxygen",
                    checked = autoSpo2,
                    onCheckedChange = viewModel::setAutoSpo2
                )
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "Do Not Disturb",
                    description = "Silence watch alerts & raise-to-wake during quiet hours",
                    checked = dndEnabled,
                    onCheckedChange = viewModel::setDndEnabled
                )
                if (dndEnabled) {
                    Spacer(Modifier.height(8.dp))
                    NumberStepSetting("DND Start Hour", dndStartHour, 1, 0, 23, "h", viewModel::setDndStartHour)
                    Spacer(Modifier.height(8.dp))
                    NumberStepSetting("DND End Hour", dndEndHour, 1, 0, 23, "h", viewModel::setDndEndHour)
                }
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "Watch Alarm",
                    description = "Daily vibrating alarm on the watch",
                    checked = alarmEnabled,
                    onCheckedChange = viewModel::setAlarmEnabled
                )
                if (alarmEnabled) {
                    Spacer(Modifier.height(8.dp))
                    NumberStepSetting("Alarm Hour", alarmHour, 1, 0, 23, "h", viewModel::setAlarmHour)
                    Spacer(Modifier.height(8.dp))
                    NumberStepSetting("Alarm Minute", alarmMinute, 5, 0, 55, "m", viewModel::setAlarmMinute)
                }
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "Sedentary Reminder",
                    description = "Remind you to move when idle (09:00–21:00)",
                    checked = sedentaryEnabled,
                    onCheckedChange = viewModel::setSedentaryEnabled
                )
                if (sedentaryEnabled) {
                    Spacer(Modifier.height(8.dp))
                    NumberStepSetting("Idle Interval", sedentaryIntervalMin, 15, 30, 180, "min", viewModel::setSedentaryIntervalMin)
                }
                Spacer(Modifier.height(12.dp))
                ToggleSetting(
                    label = "Drink Water Reminder",
                    description = "Hydration reminder on your watch (08:00–22:00)",
                    checked = drinkWaterEnabled,
                    onCheckedChange = viewModel::setDrinkWaterEnabled
                )
                if (drinkWaterEnabled) {
                    Spacer(Modifier.height(8.dp))
                    NumberStepSetting("Hydration Interval", drinkWaterIntervalMin, 15, 30, 180, "min", viewModel::setDrinkWaterIntervalMin)
                }
            }
        }

        // App Info & Self-Update
        item {
            SettingsSection(title = "About & Updates", icon = Icons.Default.SystemUpdate, tint = PurplePrimary) {
                InfoRow("Version", "1.0.0-alpha (Build #${BuildConfig.BUILD_NUMBER} · ${BuildConfig.GIT_SHA})")
                InfoRow("Watch Driver", "DIZO Watch R Talk Go")
                InfoRow("Protocol", "BLE GATT (55FF / 56FF)")
                Spacer(Modifier.height(10.dp))

                when (val st = updateState) {
                    is UpdateState.Idle -> {
                        Button(
                            onClick = viewModel::checkForUpdate,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Check for Update")
                        }
                    }
                    is UpdateState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Checking GitHub for new build...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is UpdateState.UpToDate -> {
                        Text(
                            "You're on the latest build.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TealPrimary
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = viewModel::checkForUpdate,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Check Again")
                        }
                    }
                    is UpdateState.Available -> {
                        Text(
                            "New Build #${st.buildNumber} (${st.sha}) available:",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = TealPrimary
                        )
                        Text(
                            st.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                        Button(
                            onClick = { viewModel.installUpdate(st.apkUrl) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Download & Install Update")
                        }
                    }
                    is UpdateState.Downloading -> {
                        Text("Downloading update... ${st.progress}%", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { st.progress / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    is UpdateState.Error -> {
                        Text(
                            st.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = OrangePrimary
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = viewModel::checkForUpdate,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Retry Update Check")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    icon: ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    content: @Composable ColumnScope.() -> Unit
) {
    StatCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 14.dp)
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        content()
    }
}

@Composable
private fun NumberStepSetting(
    label: String,
    value: Int,
    step: Int,
    min: Int,
    max: Int,
    unit: String,
    onValueChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                "$value $unit",
                style = MaterialTheme.typography.bodySmall,
                color = TealPrimary,
                fontWeight = FontWeight.SemiBold
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalIconButton(
                onClick = { if (value - step >= min) onValueChange(value - step) },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Default.Remove, null, modifier = Modifier.size(16.dp))
            }
            FilledTonalIconButton(
                onClick = { if (value + step <= max) onValueChange(value + step) },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun ToggleSetting(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = TealPrimary, checkedTrackColor = TealPrimary.copy(alpha = 0.4f))
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}
