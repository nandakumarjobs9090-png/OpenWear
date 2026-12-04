package com.openwear.ble

import android.bluetooth.le.ScanResult
import android.bluetooth.BluetoothDevice

/**
 * Represents a raw BLE notification packet received from the watch.
 */
data class BlePacket(
    val timestamp: Long = System.currentTimeMillis(),
    val serviceUuid: String,
    val characteristicUuid: String,
    val data: ByteArray
) {
    val hexString: String get() = data.joinToString(" ") { "%02X".format(it) }
    val asciiString: String get() = data.map { if (it in 32..126) it.toInt().toChar() else '.' }.joinToString("")
    val length: Int get() = data.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BlePacket) return false
        return timestamp == other.timestamp &&
                serviceUuid == other.serviceUuid &&
                characteristicUuid == other.characteristicUuid &&
                data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = timestamp.hashCode()
        result = 31 * result + serviceUuid.hashCode()
        result = 31 * result + characteristicUuid.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}

/**
 * BLE connection state machine states.
 */
sealed class BleConnectionState {
    object Disconnected : BleConnectionState()
    object Scanning : BleConnectionState()
    data class Found(val device: BluetoothDevice) : BleConnectionState()
    data class Connecting(val device: BluetoothDevice) : BleConnectionState()
    data class Connected(val device: BluetoothDevice, val deviceName: String) : BleConnectionState()
    data class Error(val message: String) : BleConnectionState()
}

/**
 * Known DIZO Watch R BLE UUIDs
 */
object DizoUuids {
    // Talk Go (UTE / GloryFit) UUIDs observed in the user's BLE service discovery and packet capture.
    const val SERVICE_TALKGO_REALTIME = "000055ff-0000-1000-8000-00805f9b34fb"
    const val CHAR_TALKGO_CMD_WRITE = "000033f1-0000-1000-8000-00805f9b34fb"
    const val CHAR_TALKGO_REALTIME_NOTIFY = "000033f2-0000-1000-8000-00805f9b34fb"
    const val SERVICE_TALKGO_DATA = "000056ff-0000-1000-8000-00805f9b34fb"
    const val CHAR_TALKGO_DATA_WRITE = "000034f1-0000-1000-8000-00805f9b34fb"
    const val CHAR_TALKGO_DATA_NOTIFY = "000034f2-0000-1000-8000-00805f9b34fb"

    // Standard Battery Service
    const val SERVICE_BATTERY = "0000180f-0000-1000-8000-00805f9b34fb"
    const val CHAR_BATTERY_LEVEL = "00002a19-0000-1000-8000-00805f9b34fb"

    // Service UUIDs
    const val SERVICE_PRIMARY = "000001ff-3c17-d293-8e48-14fe2e4da212"
    const val SERVICE_SECONDARY = "0000d0ff-3c17-d293-8e48-14fe2e4da212"
    const val SERVICE_OTA = "00006287-3c17-d293-8e48-14fe2e4da212"
    const val SERVICE_FEE7 = "0000fee7-0000-1000-8000-00805f9b34fb"

    // Primary service characteristics
    const val CHAR_FF02_WRITE = "0000ff02-3c17-d293-8e48-14fe2e4da212"      // Write commands
    const val CHAR_FF03_NOTIFY = "0000ff03-3c17-d293-8e48-14fe2e4da212"     // Receive responses
    const val CHAR_FF04_RW = "0000ff04-3c17-d293-8e48-14fe2e4da212"        // Config/Commands

    // D0FF service characteristics
    const val CHAR_FFD1 = "0000ffd1-3c17-d293-8e48-14fe2e4da212"
    const val CHAR_FFD2 = "0000ffd2-3c17-d293-8e48-14fe2e4da212"
    const val CHAR_FFD8 = "0000ffd8-3c17-d293-8e48-14fe2e4da212"
    const val CHAR_FFF1 = "0000fff1-3c17-d293-8e48-14fe2e4da212"
    const val CHAR_FFF2 = "0000fff2-3c17-d293-8e48-14fe2e4da212"

    // FEE7 service characteristics (confirmed active notification)
    const val CHAR_FEA1_NOTIFY = "0000fea1-0000-1000-8000-00805f9b34fb"    // Active heartbeat/status
    const val CHAR_FEC9_READ = "0000fec9-0000-1000-8000-00805f9b34fb"

    // CCCD Descriptor UUID (standard BLE Client Characteristic Configuration)
    const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"

    // Device name filter
    const val DEVICE_NAME_FILTER = "DIZO"
    const val DEVICE_NAME_FULL = "DIZO Watch R"
}

/**
 * Aggregated daily steps decoded from 0xB1 / 0xB2 hourly records.
 */
data class DailyStepsSync(
    val date: String, // "yyyy-MM-dd"
    val totalSteps: Int,
    val isFullHistory: Boolean = false
)

/**
 * Aggregated sleep session decoded from 0x31 + 0x32 sleep packets.
 */
data class SleepSessionSync(
    val date: String, // "yyyy-MM-dd" of the morning after
    val startTimestamp: Long,
    val endTimestamp: Long,
    val totalMs: Long,
    val deepMs: Long,
    val lightMs: Long,
    val remMs: Long,
    val awakeMs: Long,
    val score: Int,
    val efficiency: Float
)

/**
 * Timestamped heart-rate sample decoded from 0xF7 10-minute history or 0xF7 03 auto push.
 */
data class HrHistorySample(
    val timestamp: Long,
    val bpm: Int
)

/**
 * Timestamped SpO2 sample decoded from 0x34 0xFA 10-minute history.
 */
data class Spo2HistorySample(
    val timestamp: Long,
    val percent: Int
)

/**
 * Live workout telemetry decoded from 14-byte 0xFD realtime packets.
 */
data class WorkoutRealtimeSync(
    val sportType: Int,
    val sportName: String,
    val hr: Int,
    val calories: Int,
    val paceSecPerKm: Int,
    val steps: Int,
    val distanceMeters: Float
)
