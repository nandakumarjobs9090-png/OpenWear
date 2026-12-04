package com.openwear.ble

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.openwear.data.repository.SettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

class OpenWearNotificationListener : NotificationListenerService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ListenerEntryPoint {
        fun bleManager(): BleManager
        fun settingsRepository(): SettingsRepository
    }

    private var lastSentKey: String? = null
    private var lastSentTime: Long = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        if ((sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val ep = EntryPointAccessors.fromApplication(applicationContext, ListenerEntryPoint::class.java)
        val settings = ep.settingsRepository()
        val bleManager = ep.bleManager()

        if (!settings.watchNotifications.value) return
        if (bleManager.connectionState.value !is BleConnectionState.Connected) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val formatted = listOf(title, text).filter { it.isNotEmpty() }.joinToString(": ")
        val now = System.currentTimeMillis()
        if (formatted == lastSentKey && now - lastSentTime < 2500L) return
        lastSentKey = formatted
        lastSentTime = now

        val appType = mapPackageToType(sbn.packageName)
        bleManager.sendWatchNotification(formatted, appType)
    }

    private fun mapPackageToType(pkg: String): Int = when {
        pkg.contains("whatsapp") -> 7
        pkg.contains("telegram") -> 24
        pkg.contains("instagram") -> 13
        pkg.contains("orca") || pkg.contains("facebook.katana") -> 5
        pkg.contains("twitter") || pkg == "com.twitter.android" -> 6
        pkg.contains("gm") || pkg.contains("mail") || pkg.contains("outlook") -> 19
        pkg.contains("messaging") || pkg.contains("mms") || pkg.contains("sms") -> 3
        pkg.contains("youtube") -> 23
        else -> 4
    }
}
