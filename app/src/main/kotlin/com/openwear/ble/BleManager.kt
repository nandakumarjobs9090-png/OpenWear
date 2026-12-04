package com.openwear.ble

import android.bluetooth.*
import android.content.Context
import android.util.Log
import com.openwear.data.repository.SettingsRepository
import com.openwear.data.repository.WeatherData
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG = "OpenWear:BleManager"

@Singleton
class BleManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository
) {
    private var bluetoothGatt: BluetoothGatt? = null

    private val _connectionState = MutableStateFlow<BleConnectionState>(BleConnectionState.Disconnected)
    val connectionState: StateFlow<BleConnectionState> = _connectionState.asStateFlow()

    private val _packetFlow = MutableSharedFlow<BlePacket>(replay = 50, extraBufferCapacity = 200)
    val packetFlow: SharedFlow<BlePacket> = _packetFlow.asSharedFlow()

    /** Add readable GATT diagnostics to the in-app packet logger. */
    private fun diagnostic(message: String) {
        Log.i(TAG, "DIAG: $message")
        _packetFlow.tryEmit(
            BlePacket(
                serviceUuid = "diagnostic",
                characteristicUuid = "diagnostic",
                data = message.toByteArray(Charsets.UTF_8)
            )
        )
    }

    private val _heartRate = MutableStateFlow<Int?>(null)
    val heartRate: StateFlow<Int?> = _heartRate.asStateFlow()

    private val _steps = MutableStateFlow<Int?>(null)
    val steps: StateFlow<Int?> = _steps.asStateFlow()

    private val _spO2 = MutableStateFlow<Int?>(null)
    val spO2: StateFlow<Int?> = _spO2.asStateFlow()

    private val _battery = MutableStateFlow<Int?>(null)
    val battery: StateFlow<Int?> = _battery.asStateFlow()

    private val _calories = MutableStateFlow<Int?>(null)
    val calories: StateFlow<Int?> = _calories.asStateFlow()

    private val _distanceMeters = MutableStateFlow<Float?>(null)
    val distanceMeters: StateFlow<Float?> = _distanceMeters.asStateFlow()

    private val _dailyStepsFlow = MutableSharedFlow<DailyStepsSync>(replay = 10, extraBufferCapacity = 64)
    val dailyStepsFlow: SharedFlow<DailyStepsSync> = _dailyStepsFlow.asSharedFlow()

    private val _sleepSessionFlow = MutableSharedFlow<SleepSessionSync>(replay = 5, extraBufferCapacity = 32)
    val sleepSessionFlow: SharedFlow<SleepSessionSync> = _sleepSessionFlow.asSharedFlow()

    // Per-date hourly steps map so 0xB1/0xB2 hourly records aggregate into daily totals.
    private val hourlyStepsByDate = mutableMapOf<String, MutableMap<Int, Int>>()
    @Volatile private var pendingSleepDate: String? = null
    @Volatile private var lastWeather: WeatherData? = null

    private val writeQueue = ArrayDeque<Triple<String, String, ByteArray>>()
    @Volatile private var isWriting = false

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.d(TAG, "GATT connected. Discovering services...")
                    diagnostic("GATT CONNECTED; starting service discovery")
                    _connectionState.value = BleConnectionState.Connected(
                        gatt.device, gatt.device.name ?: "Unknown"
                    )
                    gatt.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    diagnostic("GATT DISCONNECTED; status=$status")
                    Log.d(TAG, "GATT disconnected (status=$status)")
                    writeQueue.clear()
                    isWriting = false
                    _connectionState.value = BleConnectionState.Disconnected
                    bluetoothGatt = null
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            diagnostic("SERVICE DISCOVERY callback status=$status (${if (status == BluetoothGatt.GATT_SUCCESS) "SUCCESS" else "FAILED"})")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Service discovery failed: $status")
                diagnostic("SERVICE DISCOVERY FAILED; disconnect and retry")
                return
            }
            Log.d(TAG, "Services discovered. Enabling notifications...")
            logAllServices(gatt)
            enableNotifications(gatt)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handlePacket(characteristic.service.uuid.toString().lowercase(), characteristic.uuid.toString().lowercase(), value)
        }

        @Deprecated("Used for API < 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            handlePacket(characteristic.service.uuid.toString().lowercase(), characteristic.uuid.toString().lowercase(), characteristic.value ?: return)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                handlePacket(characteristic.service.uuid.toString().lowercase(), characteristic.uuid.toString().lowercase(), value)
            }
        }

        @Deprecated("Used for API < 33")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                handlePacket(characteristic.service.uuid.toString().lowercase(), characteristic.uuid.toString().lowercase(), value)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            isWriting = false
            drainWriteQueue(gatt)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            diagnostic("MTU changed mtu=$mtu status=$status")
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            val charUuid = descriptor.characteristic.uuid.toString().lowercase()
            diagnostic("CCCD WRITE $charUuid status=$status (${if (status == BluetoothGatt.GATT_SUCCESS) "SUCCESS" else "FAILED"})")
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.d(TAG, "Notification enabled for: ${descriptor.characteristic.uuid}")
            }
            // Continue even after a failed descriptor write so all targets are tested.
            enableNextNotification(gatt)
        }
    }

    private val notificationQueue = mutableListOf<Pair<String, String>>() // serviceUuid, charUuid
    private var notificationIndex = 0

    fun connect(device: BluetoothDevice) {
        Log.d(TAG, "Connecting to ${device.name} (${device.address})")
        resetDailyData() // Clear stale data before new connection
        _connectionState.value = BleConnectionState.Connecting(device)
        bluetoothGatt?.close()
        notificationIndex = 0
        notificationQueue.clear()
        writeQueue.clear()
        isWriting = false
        hourlyStepsByDate.clear()
        pendingSleepDate = null
        bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    /** Clear all live data flows to null so the UI shows '--' until fresh BLE packets arrive. */
    fun resetDailyData() {
        _heartRate.value = null
        _steps.value = null
        _spO2.value = null
        _calories.value = null
        _distanceMeters.value = null
        Log.d(TAG, "Live data cache cleared — awaiting fresh BLE packets")
    }

    fun disconnect() {
        Log.d(TAG, "Disconnecting")
        writeQueue.clear()
        isWriting = false
        bluetoothGatt?.disconnect()
        bluetoothGatt?.close()
        bluetoothGatt = null
        _connectionState.value = BleConnectionState.Disconnected
    }

    fun getConnectedDevices(): List<BluetoothDevice> {
        return try {
            val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT) ?: emptyList()
        } catch (e: SecurityException) {
            Log.e(TAG, "Bluetooth permissions not granted yet for getConnectedDevices", e)
            emptyList()
        }
    }

    fun getBondedDevices(): List<BluetoothDevice> {
        return try {
            val adapter = BluetoothAdapter.getDefaultAdapter()
            adapter?.bondedDevices?.toList() ?: emptyList()
        } catch (e: SecurityException) {
            Log.e(TAG, "Bluetooth permissions not granted yet for getBondedDevices", e)
            emptyList()
        }
    }

    private fun enableNotifications(gatt: BluetoothGatt) {
        // Talk Go exposes a different GATT layout from the original Watch R.
        // Passively subscribe to discovered NOTIFY/INDICATE characteristics,
        // but deliberately exclude the Realtek DFU service and HID service.
        // No vendor commands or firmware-update writes are sent by this diagnostic.
        notificationQueue.clear()
        notificationIndex = 0

        val excludedServices = setOf(
            "00006287-3c17-d293-8e48-14fe2e4da212", // Realtek DFU service
            "00001812-0000-1000-8000-00805f9b34fb"  // HID service
        )

        gatt.services.forEach { service ->
            val serviceUuid = service.uuid.toString().lowercase()
            if (serviceUuid in excludedServices) {
                diagnostic("PASSIVE SUBSCRIBE SKIPPED service=$serviceUuid (DFU/HID safety exclusion)")
                return@forEach
            }
            service.characteristics.forEach { characteristic ->
                val props = characteristic.properties
                val notify = (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                val indicate = (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                if (notify || indicate) {
                    val charUuid = characteristic.uuid.toString().lowercase()
                    val hasCccd = characteristic.getDescriptor(UUID.fromString(DizoUuids.CCCD)) != null
                    diagnostic("PASSIVE NOTIFY CANDIDATE service=$serviceUuid char=$charUuid notify=$notify indicate=$indicate cccd=$hasCccd")
                    if (hasCccd) notificationQueue.add(serviceUuid to charUuid)
                    else diagnostic("SKIP candidate without CCCD char=$charUuid")
                }
            }
        }
        diagnostic("PASSIVE notification targets queued=${notificationQueue.size}; no protocol writes will be sent")
        enableNextNotification(gatt)
    }

    private fun enableNextNotification(gatt: BluetoothGatt) {
        if (notificationIndex >= notificationQueue.size) {
            Log.d(TAG, "All notifications enabled (${notificationQueue.size} total)")
            onAllNotificationsEnabled(gatt)
            return
        }

        val (serviceUuid, charUuid) = notificationQueue[notificationIndex++]
        val characteristic = gatt
            .getService(UUID.fromString(serviceUuid))
            ?.getCharacteristic(UUID.fromString(charUuid)) ?: run {
            enableNextNotification(gatt)
            return
        }

        val localEnabled = gatt.setCharacteristicNotification(characteristic, true)
        diagnostic("setCharacteristicNotification char=$charUuid result=$localEnabled")
        val descriptor = characteristic.getDescriptor(UUID.fromString(DizoUuids.CCCD))
        descriptor?.let {
            it.value = if ((characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 &&
                (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            @Suppress("DEPRECATION")
            val started = gatt.writeDescriptor(it)
            diagnostic("writeDescriptor started=$started char=$charUuid")
            if (!started) enableNextNotification(gatt)
        } ?: run {
            diagnostic("CCCD 0x2902 MISSING for $charUuid")
            enableNextNotification(gatt)
        }
    }

    private fun handlePacket(serviceUuid: String, charUuid: String, data: ByteArray) {
        Log.d(TAG, "PKT [$charUuid] ${data.joinToString(" ") { "%02X".format(it) }}")

        val packet = BlePacket(
            serviceUuid = serviceUuid,
            characteristicUuid = charUuid,
            data = data
        )
        _packetFlow.tryEmit(packet)

        // Decode only packet formats matched to the actual service + characteristic.
        decodePacket(serviceUuid, charUuid, data)
    }

    private fun decodePacket(serviceUuid: String, charUuid: String, data: ByteArray) {
        if (data.isEmpty()) return

        if (serviceUuid == DizoUuids.SERVICE_TALKGO_REALTIME.lowercase() &&
            charUuid == DizoUuids.CHAR_TALKGO_REALTIME_NOTIFY.lowercase()
        ) {
            decodeTalkGoRealtime(data)
            return
        }

        if (serviceUuid == DizoUuids.SERVICE_TALKGO_DATA.lowercase() &&
            charUuid == DizoUuids.CHAR_TALKGO_DATA_NOTIFY.lowercase()
        ) {
            decodeTalkGoData(data)
            return
        }

        if (charUuid == DizoUuids.CHAR_BATTERY_LEVEL.lowercase()) {
            val pct = data[0].toInt() and 0xFF
            if (pct in 0..100) {
                _battery.value = pct
                Log.d(TAG, "Battery decoded from 0x2A19: $pct%")
            }
            return
        }

        when (charUuid) {
            DizoUuids.CHAR_FEA1_NOTIFY.lowercase() -> decodeFEA1(data)
            DizoUuids.CHAR_FF03_NOTIFY.lowercase() -> decodeFF03(data)
        }
    }

    private fun onAllNotificationsEnabled(gatt: BluetoothGatt) {
        val isTalkGo = gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) != null
        if (isTalkGo) {
            diagnostic("Talk Go (55FF/56FF) detected — starting time, user info, battery, steps, sleep & weather sync")
            gatt.requestMtu(247)
            runTalkGoInitialSync(gatt)
        } else {
            syncTime(gatt)
        }
    }

    private fun runTalkGoInitialSync(gatt: BluetoothGatt) {
        syncTime(gatt)
        syncUnitsAndClock()
        syncUserInfo()
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xA2.toByte()))
        requestSync()
        lastWeather?.let { syncWeather(it) }

        val batteryChar = gatt.getService(UUID.fromString(DizoUuids.SERVICE_BATTERY))
            ?.getCharacteristic(UUID.fromString(DizoUuids.CHAR_BATTERY_LEVEL))
        if (batteryChar != null) {
            gatt.readCharacteristic(batteryChar)
        }
    }

    /**
     * Decode Talk Go command notifications on 000055ff / 000033f2 (UTE / GloryFit protocol).
     */
    private fun decodeTalkGoRealtime(data: ByteArray) {
        val op = data[0].toInt() and 0xFF
        when (op) {
            0xE5 -> {
                // Live HR stream: E5 11 00 <bpm>
                if (data.size == 4 && (data[1].toInt() and 0xFF) == 0x11 && (data[2].toInt() and 0xFF) == 0x00) {
                    val bpm = data[3].toInt() and 0xFF
                    if (bpm == 0) {
                        _heartRate.value = null
                    } else if (bpm in 30..220) {
                        _heartRate.value = bpm
                        Log.d(TAG, "Talk Go live heart rate: $bpm bpm")
                    }
                }
            }
            0xF7 -> {
                // Auto HR sample: F7 03 yyyy MM dd HH bin <bpm>
                if (data.size >= 9 && (data[1].toInt() and 0xFF) == 0x03) {
                    val bpm = data[8].toInt() and 0xFF
                    if (bpm in 30..220) {
                        _heartRate.value = bpm
                        Log.d(TAG, "Talk Go auto HR sample: $bpm bpm")
                    }
                }
            }
            0xB1, 0xB2 -> {
                // Hourly steps record (18 bytes): op yyyy(BE) MM dd HH steps(BE) ...
                if (data.size == 18) {
                    val year = ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
                    val month = data[3].toInt() and 0xFF
                    val day = data[4].toInt() and 0xFF
                    val hour = (data[5].toInt() and 0xFF) % 24
                    val hourSteps = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)

                    if (year in 2020..2099 && month in 1..12 && day in 1..31) {
                        val dateStr = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
                        val dayMap = synchronized(hourlyStepsByDate) {
                            val map = hourlyStepsByDate.getOrPut(dateStr) { mutableMapOf() }
                            val prev = map[hour] ?: 0
                            // Guard against midnight/hour-rollover zero-push overwriting an existing hour total
                            if (op == 0xB2 || hourSteps >= prev) {
                                map[hour] = hourSteps
                            }
                            map.toMap()
                        }
                        val dailyTotal = dayMap.values.sum()
                        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        if (dateStr == todayStr) {
                            _steps.value = dailyTotal
                            _calories.value = settings.computeCalories(dailyTotal)
                            _distanceMeters.value = settings.computeDistanceMeters(dailyTotal)
                        }
                        _dailyStepsFlow.tryEmit(DailyStepsSync(date = dateStr, totalSteps = dailyTotal))
                        Log.d(TAG, "Talk Go steps [${if (op == 0xB1) "RT" else "HIST"}] $dateStr h=$hour hourSteps=$hourSteps dailyTotal=$dailyTotal")
                    }
                }
            }
            0x31 -> {
                // Sleep session header: 31 01 yyyy(BE) MM dd count
                if (data.size >= 7 && (data[1].toInt() and 0xFF) == 0x01) {
                    val year = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
                    val month = data[4].toInt() and 0xFF
                    val day = data[5].toInt() and 0xFF
                    if (year in 2020..2099 && month in 1..12 && day in 1..31) {
                        val dateStr = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
                        pendingSleepDate = dateStr
                        Log.d(TAG, "Talk Go sleep header for session date: $dateStr")
                    }
                }
            }
            0xA2 -> {
                // Battery: A2 <pct> [charging]
                if (data.size >= 2) {
                    val pct = data[1].toInt() and 0xFF
                    if (pct in 0..100) {
                        _battery.value = pct
                        Log.d(TAG, "Talk Go battery: $pct%")
                    }
                }
            }
            0x34 -> {
                // SpO2: 34 00 00 <spo2> or 34 11 00 <spo2>
                if (data.size >= 4 && (data[2].toInt() and 0xFF) == 0x00) {
                    val spo2 = data[3].toInt() and 0xFF
                    if (spo2 in 70..100) {
                        _spO2.value = spo2
                        Log.d(TAG, "Talk Go SpO2: $spo2%")
                    }
                }
            }
            else -> {
                Log.d(TAG, "Talk Go 33F2 packet: ${data.joinToString(" ") { "%02X".format(it) }}")
            }
        }
    }

    /**
     * Decode Talk Go data-channel notifications on 000056ff / 000034f2 (sleep stages, etc.).
     */
    private fun decodeTalkGoData(data: ByteArray) {
        val op = data[0].toInt() and 0xFF
        if (op == 0x32 && data.size >= 7 && (data.size - 1) % 6 == 0) {
            val sessionDateStr = pendingSleepDate ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val parts = sessionDateStr.split("-")
            if (parts.size != 3) return
            val baseCal = Calendar.getInstance().apply {
                set(Calendar.YEAR, parts[0].toInt())
                set(Calendar.MONTH, parts[1].toInt() - 1)
                set(Calendar.DAY_OF_MONTH, parts[2].toInt())
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }

            var deepMs = 0L
            var lightMs = 0L
            var remMs = 0L
            var awakeMs = 0L
            var startTs = Long.MAX_VALUE
            var endTs = 0L
            var afterMidnight = false

            var o = 1
            while (o + 5 < data.size) {
                val hh = (data[o].toInt() and 0xFF) % 24
                val mm = (data[o + 1].toInt() and 0xFF) % 60
                val stage = data[o + 2].toInt() and 0xFF
                val durMin = ((data[o + 4].toInt() and 0xFF) shl 8) or (data[o + 5].toInt() and 0xFF)
                val durMs = durMin * 60_000L

                val stageCal = (baseCal.clone() as Calendar).apply {
                    if (hh > 12 && !afterMidnight) {
                        add(Calendar.DAY_OF_YEAR, -1)
                    } else {
                        afterMidnight = true
                    }
                    set(Calendar.HOUR_OF_DAY, hh)
                    set(Calendar.MINUTE, mm)
                }
                val sStart = stageCal.timeInMillis
                val sEnd = sStart + durMs
                if (sStart < startTs) startTs = sStart
                if (sEnd > endTs) endTs = sEnd

                when (stage) {
                    1 -> deepMs += durMs
                    2 -> lightMs += durMs
                    3 -> awakeMs += durMs
                    4 -> remMs += durMs
                    else -> lightMs += durMs
                }
                o += 6
            }

            val totalSleepMs = deepMs + lightMs + remMs
            if (totalSleepMs > 0 && startTs != Long.MAX_VALUE) {
                val totalSpanMs = (totalSleepMs + awakeMs).coerceAtLeast(1L)
                val efficiency = (totalSleepMs.toFloat() / totalSpanMs.toFloat()).coerceIn(0f, 1f)
                val durationScore = ((totalSleepMs / (8f * 3600_000f)) * 70f).coerceIn(0f, 70f)
                val score = (durationScore + efficiency * 30f).roundToInt().coerceIn(0, 100)

                val session = SleepSessionSync(
                    date = sessionDateStr,
                    startTimestamp = startTs,
                    endTimestamp = endTs,
                    totalMs = totalSleepMs,
                    deepMs = deepMs,
                    lightMs = lightMs,
                    remMs = remMs,
                    awakeMs = awakeMs,
                    score = score,
                    efficiency = efficiency
                )
                _sleepSessionFlow.tryEmit(session)
                Log.d(TAG, "Talk Go sleep decoded: date=$sessionDateStr totalMin=${totalSleepMs / 60_000} deep=${deepMs / 60_000} light=${lightMs / 60_000} awake=${awakeMs / 60_000}")
            }
        } else {
            Log.d(TAG, "Talk Go 34F2 packet: ${data.joinToString(" ") { "%02X".format(it) }}")
        }
    }

    /**
     * Decode FEA1 live status packets using the layout documented in README.md.
     * For a 10-byte 0x07 frame:
     *   [0]    = 0x07 packet type
     *   [1]    = heart rate (bpm)
     *   [4]    = battery percentage
     *   [7-8]  = steps, unsigned 16-bit little-endian
     *
     * Keep this decoder conservative: only publish fields documented by the
     * current protocol notes. Other packet types remain best-effort until
     * confirmed from a Talk Go packet capture.
     */
    private fun decodeFEA1(data: ByteArray) {
        if (data.isEmpty()) return

        val packetType = data[0].toInt() and 0xFF
        when (packetType) {
            0x07 -> {
                if (data.size >= 2) {
                    val hr = data[1].toInt() and 0xFF
                    if (hr in 30..220) {
                        _heartRate.value = hr
                        Log.d(TAG, "Heart rate decoded from status frame: $hr bpm")
                    }
                }
                if (data.size >= 5) {
                    val battery = data[4].toInt() and 0xFF
                    if (battery in 0..100) {
                        _battery.value = battery
                        Log.d(TAG, "Battery decoded from status frame: $battery%")
                    }
                }
                if (data.size >= 9) {
                    val steps = (data[7].toInt() and 0xFF) or
                        ((data[8].toInt() and 0xFF) shl 8)
                    _steps.value = steps
                    Log.d(TAG, "Steps decoded from status frame: $steps")
                }
            }
            0x08 -> {
                // Retain the existing possible standalone HR frame as a fallback.
                if (data.size >= 2) {
                    val hr = data[1].toInt() and 0xFF
                    if (hr in 30..220) {
                        _heartRate.value = hr
                        Log.d(TAG, "Heart rate decoded from 0x08 frame: $hr bpm")
                    }
                }
            }
            0x05 -> {
                // Unverified packet hypothesis; retain for diagnostics only.
                if (data.size >= 2) {
                    val battery = data[1].toInt() and 0xFF
                    if (battery in 0..100) {
                        _battery.value = battery
                        Log.d(TAG, "Possible battery packet: $battery%")
                    }
                }
            }
            0x0A -> {
                // Unverified packet hypothesis; retain for diagnostics only.
                if (data.size >= 3) {
                    val spo2 = data[2].toInt() and 0xFF
                    if (spo2 in 80..100) {
                        _spO2.value = spo2
                        Log.d(TAG, "Possible SpO2 packet: $spo2%")
                    }
                }
            }
        }
    }

    /**
     * Decode FF03 response packets from primary service.
     * Format TBD — log for analysis.
     */
    private fun decodeFF03(data: ByteArray) {
        if (data.isEmpty()) return
        val type = data[0].toInt() and 0xFF
        Log.d(TAG, "FF03 response type=0x${"%02X".format(type)} data=${data.size}bytes")
        // Protocol being decoded — expand as more packets are captured
    }

    private fun enqueueWrite(serviceUuid: String, charUuid: String, data: ByteArray) {
        synchronized(writeQueue) {
            writeQueue.addLast(Triple(serviceUuid, charUuid, data))
        }
        bluetoothGatt?.let { drainWriteQueue(it) }
    }

    private fun drainWriteQueue(gatt: BluetoothGatt) {
        val next = synchronized(writeQueue) {
            if (isWriting || writeQueue.isEmpty()) return
            isWriting = true
            writeQueue.removeFirst()
        }
        val (serviceUuid, charUuid, data) = next
        val characteristic = gatt
            .getService(UUID.fromString(serviceUuid))
            ?.getCharacteristic(UUID.fromString(charUuid))
        if (characteristic == null) {
            isWriting = false
            drainWriteQueue(gatt)
            return
        }

        val started = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic,
                data,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = data
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
        if (!started) {
            Log.w(TAG, "writeCharacteristic failed to start for $charUuid opcode=0x${"%02X".format(data.firstOrNull() ?: 0)}")
            isWriting = false
            drainWriteQueue(gatt)
        }
    }

    /**
     * Write a command to the watch.
     */
    fun writeCommand(serviceUuid: String, charUuid: String, data: ByteArray) {
        enqueueWrite(serviceUuid, charUuid, data)
    }

    /**
     * Sync current time to the watch.
     * Talk Go (UTE/GloryFit) uses 0xA3 [year_hi] [year_lo] [month] [day] [hour] [minute] [second] on 55FF/33F1.
     */
    private fun syncTime(gatt: BluetoothGatt) {
        val calendar = Calendar.getInstance()
        val year = calendar.get(Calendar.YEAR)
        val month = (calendar.get(Calendar.MONTH) + 1).toByte()
        val day = calendar.get(Calendar.DAY_OF_MONTH).toByte()
        val hour = calendar.get(Calendar.HOUR_OF_DAY).toByte()
        val minute = calendar.get(Calendar.MINUTE).toByte()
        val second = calendar.get(Calendar.SECOND).toByte()

        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) != null) {
            val cmd = byteArrayOf(
                0xA3.toByte(),
                ((year shr 8) and 0xFF).toByte(),
                (year and 0xFF).toByte(),
                month,
                day,
                hour,
                minute,
                second
            )
            Log.d(TAG, "Talk Go syncing time (0xA3): $year-$month-$day $hour:$minute:$second")
            enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, cmd)
        } else {
            val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK).toByte()
            val cmd = byteArrayOf(
                0x01,
                ((year shr 8) and 0xFF).toByte(),
                (year and 0xFF).toByte(),
                month,
                day,
                hour,
                minute,
                second,
                dayOfWeek
            )
            enqueueWrite(DizoUuids.SERVICE_PRIMARY, DizoUuids.CHAR_FF02_WRITE, cmd)
        }
    }

    private fun syncUnitsAndClock() {
        val distUnit = if (settings.isMetric.value) 0x01 else 0x02 // 1=km, 2=mi
        val clockFmt = 0x01 // 1=24h, 2=12h
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0xA0.toByte(), distUnit.toByte(), clockFmt.toByte())
        )
    }

    private fun syncUserInfo() {
        val height = settings.heightCm.value.coerceIn(100, 250)
        val weight = settings.weightKg.value.coerceIn(20, 250)
        val goal = settings.stepsGoal.value.coerceIn(1000, 50000)
        val cmd = byteArrayOf(
            0xA9.toByte(),
            ((height shr 8) and 0xFF).toByte(), (height and 0xFF).toByte(),
            ((weight shr 8) and 0xFF).toByte(), (weight and 0xFF).toByte(),
            0x05, 0x00, 0x00,
            ((goal shr 8) and 0xFF).toByte(), (goal and 0xFF).toByte(),
            0x01, 0xFF.toByte(), 0x00, 30,
            0x01, 0x00, 0x02, 0x01, 0x00
        )
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, cmd)
    }

    /**
     * Push 2-day weather forecast to the watch via Talk Go opcode 0xCA.
     */
    fun syncWeather(weather: WeatherData) {
        lastWeather = weather
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return

        val condToday = wmoToUteWeatherCode(weather.weatherCode).toByte()
        val curTemp = encodeUteTemp(weather.temperatureCelsius.roundToInt())
        val lowToday = encodeUteTemp(weather.tempMinToday.roundToInt())
        val highToday = encodeUteTemp(weather.tempMaxToday.roundToInt())
        val condTomorrow = wmoToUteWeatherCode(weather.weatherCodeTomorrow).toByte()
        val lowTomorrow = encodeUteTemp(weather.tempMinTomorrow.roundToInt())
        val highTomorrow = encodeUteTemp(weather.tempMaxTomorrow.roundToInt())

        val cmd = byteArrayOf(
            0xCA.toByte(),
            condToday, 0x00, curTemp, lowToday, highToday,
            0x00, 0x00, 0x00, 0x00,
            condTomorrow, 0x00, lowTomorrow, highTomorrow
        )
        Log.d(TAG, "Talk Go pushing weather (0xCA): cur=${weather.temperatureCelsius}C code=$condToday")
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, cmd)
    }

    private fun encodeUteTemp(tempC: Int): Byte {
        return if (tempC < 0) ((abs(tempC) and 0x7F) or 0x80).toByte() else (tempC and 0x7F).toByte()
    }

    private fun wmoToUteWeatherCode(wmo: Int): Int = when (wmo) {
        0 -> 1          // Sunny / Clear
        1, 2 -> 2       // Cloudy
        3 -> 3          // Overcast
        45, 48 -> 12    // Fog / Haze
        51, 53, 55, 61, 80 -> 4 // Light rain
        63, 65, 81, 82 -> 5     // Rain / Showers
        71, 73, 75, 77, 85, 86 -> 8 // Snow
        95, 96, 99 -> 6 // Thunderstorm
        else -> 2
    }

    /**
     * Request historical data sync from the watch (steps, sleep, HR, SpO2).
     */
    fun requestSync() {
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) != null) {
            Log.d(TAG, "Talk Go requesting steps (B2 FA) and sleep (31 01) sync")
            enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xB2.toByte(), 0xFA.toByte()))
            enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0x31, 0x01))
        } else {
            writeCommand(DizoUuids.SERVICE_PRIMARY, DizoUuids.CHAR_FF02_WRITE, byteArrayOf(0x03, 0x01))
            writeCommand(DizoUuids.SERVICE_PRIMARY, DizoUuids.CHAR_FF02_WRITE, byteArrayOf(0x03, 0x02))
            writeCommand(DizoUuids.SERVICE_PRIMARY, DizoUuids.CHAR_FF02_WRITE, byteArrayOf(0x03, 0x03))
            writeCommand(DizoUuids.SERVICE_PRIMARY, DizoUuids.CHAR_FF02_WRITE, byteArrayOf(0x03, 0x04))
        }
    }

    /**
     * Request device info (battery, firmware version).
     */
    private fun requestDeviceInfo(gatt: BluetoothGatt) {
        val service = gatt.getService(UUID.fromString(DizoUuids.SERVICE_SECONDARY))
        val ffd2 = service?.getCharacteristic(UUID.fromString(DizoUuids.CHAR_FFD2))
        ffd2?.let { gatt.readCharacteristic(it) }
    }

    private fun logAllServices(gatt: BluetoothGatt) {
        diagnostic("DISCOVERED SERVICES count=${gatt.services.size}")
        gatt.services.forEach { service ->
            Log.d(TAG, "Service: ${service.uuid}")
            diagnostic("SERVICE ${service.uuid}")
            service.characteristics.forEach { char ->
                val p = char.properties
                val flags = buildList {
                    if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("READ")
                    if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("WRITE")
                    if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("WRITE_NO_RESPONSE")
                    if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("NOTIFY")
                    if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("INDICATE")
                }.joinToString("|").ifEmpty { "NONE" }
                Log.d(TAG, "  Char: ${char.uuid} props=${char.properties}")
                diagnostic("CHAR ${char.uuid} properties=$p flags=$flags cccd=${char.getDescriptor(UUID.fromString(DizoUuids.CCCD)) != null}")
            }
        }
    }

    private fun getServiceForChar(charUuid: String): String {
        return when (charUuid) {
            DizoUuids.CHAR_FEA1_NOTIFY.lowercase(), DizoUuids.CHAR_FEC9_READ.lowercase() -> DizoUuids.SERVICE_FEE7
            DizoUuids.CHAR_FF02_WRITE.lowercase(),
            DizoUuids.CHAR_FF03_NOTIFY.lowercase(),
            DizoUuids.CHAR_FF04_RW.lowercase() -> DizoUuids.SERVICE_PRIMARY
            DizoUuids.CHAR_FFD1.lowercase(),
            DizoUuids.CHAR_FFD2.lowercase(),
            DizoUuids.CHAR_FFD8.lowercase(),
            DizoUuids.CHAR_FFF1.lowercase(),
            DizoUuids.CHAR_FFF2.lowercase() -> DizoUuids.SERVICE_SECONDARY
            else -> "unknown"
        }
    }
}
