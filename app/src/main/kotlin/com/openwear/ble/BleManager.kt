package com.openwear.ble

import android.bluetooth.*
import android.content.Context
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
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

    private val _hrHistoryFlow = MutableSharedFlow<List<HrHistorySample>>(replay = 2, extraBufferCapacity = 64)
    val hrHistoryFlow: SharedFlow<List<HrHistorySample>> = _hrHistoryFlow.asSharedFlow()

    private val _spo2HistoryFlow = MutableSharedFlow<List<Spo2HistorySample>>(replay = 2, extraBufferCapacity = 64)
    val spo2HistoryFlow: SharedFlow<List<Spo2HistorySample>> = _spo2HistoryFlow.asSharedFlow()

    private val _workoutRealtime = MutableStateFlow<WorkoutRealtimeSync?>(null)
    val workoutRealtime: StateFlow<WorkoutRealtimeSync?> = _workoutRealtime.asStateFlow()

    private val _isWorkoutActive = MutableStateFlow(false)
    val isWorkoutActive: StateFlow<Boolean> = _isWorkoutActive.asStateFlow()

    private val _dialUploadProgress = MutableStateFlow<Float?>(null)
    val dialUploadProgress: StateFlow<Float?> = _dialUploadProgress.asStateFlow()

    private val _dialUploadStatus = MutableStateFlow<String?>(null)
    val dialUploadStatus: StateFlow<String?> = _dialUploadStatus.asStateFlow()

    // Per-date hourly steps map so 0xB1/0xB2 hourly records aggregate into daily totals.
    private val hourlyStepsByDate = mutableMapOf<String, MutableMap<Int, Int>>()
    @Volatile private var pendingSleepDate: String? = null
    @Volatile private var lastWeather: WeatherData? = null
    @Volatile private var activeRingtone: Ringtone? = null

    private sealed class BleGattOp(val serviceUuid: String, val charUuid: String) {
        class Read(serviceUuid: String, charUuid: String) : BleGattOp(serviceUuid, charUuid)
        class Write(
            serviceUuid: String,
            charUuid: String,
            val data: ByteArray,
            val onStarted: (() -> Unit)? = null,
            val streamEndCheck: ((ByteArray) -> Boolean)? = null
        ) : BleGattOp(serviceUuid, charUuid)
    }

    private val gattQueue = ArrayDeque<BleGattOp>()
    @Volatile private var activeOp: BleGattOp? = null
    @Volatile private var waitingForStreamEnd = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val streamTimeoutRunnable = Runnable {
        if (waitingForStreamEnd) {
            Log.w(TAG, "Stream end timeout; advancing GATT queue")
            waitingForStreamEnd = false
            activeOp = null
            bluetoothGatt?.let { drainGattQueue(it) }
        }
    }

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
                    clearGattQueue()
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
            val sUuid = characteristic.service.uuid.toString().lowercase()
            val cUuid = characteristic.uuid.toString().lowercase()
            if (status == BluetoothGatt.GATT_SUCCESS) {
                handleReadResult(sUuid, cUuid, value)
            }
            activeOp = null
            drainGattQueue(gatt)
        }

        @Deprecated("Used for API < 33")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val sUuid = characteristic.service.uuid.toString().lowercase()
            val cUuid = characteristic.uuid.toString().lowercase()
            if (status == BluetoothGatt.GATT_SUCCESS) {
                @Suppress("DEPRECATION")
                val value = characteristic.value
                if (value != null) {
                    handleReadResult(sUuid, cUuid, value)
                }
            }
            activeOp = null
            drainGattQueue(gatt)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val op = activeOp as? BleGattOp.Write
            op?.onStarted?.invoke()
            if (op?.streamEndCheck != null && status == BluetoothGatt.GATT_SUCCESS) {
                waitingForStreamEnd = true
                mainHandler.removeCallbacks(streamTimeoutRunnable)
                mainHandler.postDelayed(streamTimeoutRunnable, 5000L)
            } else {
                activeOp = null
                drainGattQueue(gatt)
            }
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
        clearGattQueue()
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
        clearGattQueue()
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
        // Phase 1 capability probe: feature bitmap (33F1), max packet len (34F1), battery (2A19)
        enqueueRead(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE)
        enqueueRead(DizoUuids.SERVICE_TALKGO_DATA, DizoUuids.CHAR_TALKGO_DATA_WRITE)
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_BATTERY))
                ?.getCharacteristic(UUID.fromString(DizoUuids.CHAR_BATTERY_LEVEL)) != null
        ) {
            enqueueRead(DizoUuids.SERVICE_BATTERY, DizoUuids.CHAR_BATTERY_LEVEL)
        }

        // Probe firmware version (A1), dial/screen config (26 01), and watch menu pages (F9 AA)
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xA1.toByte()))
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0x26, 0x01))
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xF9.toByte(), 0xAA.toByte()))

        // Sync time, units, profile, watch settings, battery, and history
        syncTime(gatt)
        applyWatchSettings()
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xA2.toByte()))
        requestSync()
        lastWeather?.let { syncWeather(it) }
    }

    /**
     * Decode Talk Go command notifications on 000055ff / 000033f2 (UTE / GloryFit protocol).
     */
    private fun decodeTalkGoRealtime(data: ByteArray) {
        val op = data[0].toInt() and 0xFF
        when (op) {
            0xA1 -> {
                val start = if (data.size > 2 && (data[1].toInt() and 0xFF) == 0x01) 2 else 1
                val ver = data.copyOfRange(start, data.size).toString(Charsets.US_ASCII)
                diagnostic("FW VERSION: $ver")
            }
            0x26 -> {
                val hex = data.joinToString(" ") { "%02X".format(it) }
                diagnostic("DIAL CONFIG (0x26): $hex")
                if (data.size >= 3 && (data[1].toInt() and 0xFF) == 0x03) {
                    val code = data[2].toInt() and 0xFF
                    when (code) {
                        0x00 -> {
                            _dialUploadProgress.value = 1f
                            _dialUploadStatus.value = "Watch face applied!"
                            diagnostic("DIAL UPLOAD COMPLETE")
                        }
                        0x04 -> Unit // 4 KiB flash block ack
                        else -> {
                            synchronized(gattQueue) {
                                gattQueue.removeAll { op ->
                                    op is BleGattOp.Write && op.data.isNotEmpty() && (
                                        (op.data[0].toInt() and 0xFF) == 0x27 ||
                                        (op.data.size >= 2 && (op.data[0].toInt() and 0xFF) == 0x26 && (op.data[1].toInt() and 0xFF) == 0x03)
                                    )
                                }
                            }
                            _dialUploadProgress.value = 0f
                            _dialUploadStatus.value = when (code) {
                                0x02 -> "Upload rejected: file too large/invalid (0x02)"
                                else -> "Upload rejected by watch (code 0x${"%02X".format(code)})"
                            }
                            diagnostic("DIAL UPLOAD FAILED: code 0x${"%02X".format(code)}")
                        }
                    }
                }
            }
            0xF9 -> {
                val hex = data.joinToString(" ") { "%02X".format(it) }
                diagnostic("WATCH PAGES (0xF9): $hex")
            }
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
                val sub = if (data.size >= 2) (data[1].toInt() and 0xFF) else -1
                when {
                    sub == 0x03 && data.size >= 9 -> {
                        // Auto HR sample: F7 03 yyyy MM dd HH bin <bpm>
                        val year = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
                        val month = data[4].toInt() and 0xFF
                        val day = data[5].toInt() and 0xFF
                        val hour = (data[6].toInt() and 0xFF) % 24
                        val binOrMin = data[7].toInt() and 0xFF
                        val bpm = data[8].toInt() and 0xFF
                        if (bpm in 30..220) {
                            _heartRate.value = bpm
                            if (year in 2020..2099 && month in 1..12 && day in 1..31) {
                                val cal = Calendar.getInstance().apply {
                                    set(year, month - 1, day, hour, if (binOrMin <= 5) binOrMin * 10 else binOrMin % 60, 0)
                                    set(Calendar.MILLISECOND, 0)
                                }
                                _hrHistoryFlow.tryEmit(listOf(HrHistorySample(cal.timeInMillis, bpm)))
                            }
                            Log.d(TAG, "Talk Go auto HR sample: $bpm bpm")
                        }
                    }
                    sub == 0x04 && data.size >= 11 -> {
                        val maxHr = data[8].toInt() and 0xFF
                        val minHr = data[9].toInt() and 0xFF
                        val avgHr = data[10].toInt() and 0xFF
                        diagnostic("DAILY HR SUMMARY (F7 04): min=$minHr max=$maxHr avg=$avgHr")
                    }
                    data.size == 18 && sub != 0xFD -> {
                        // 24h HR history record: F7 yyyy(BE) MM dd HH <12 x 10-min bins>
                        val year = ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
                        val month = data[3].toInt() and 0xFF
                        val day = data[4].toInt() and 0xFF
                        val hour = (data[5].toInt() and 0xFF) % 24
                        if (year in 2020..2099 && month in 1..12 && day in 1..31) {
                            val endCal = Calendar.getInstance().apply {
                                set(year, month - 1, day, hour, 0, 0)
                                set(Calendar.MILLISECOND, 0)
                            }
                            val samples = mutableListOf<HrHistorySample>()
                            var tMs = endCal.timeInMillis - 110 * 60_000L
                            for (i in 6..17) {
                                val v = data[i].toInt() and 0xFF
                                if (v in 30..220) {
                                    samples.add(HrHistorySample(tMs, v))
                                }
                                tMs += 10 * 60_000L
                            }
                            if (samples.isNotEmpty()) {
                                _hrHistoryFlow.tryEmit(samples)
                                Log.d(TAG, "Talk Go 24h HR bins decoded: ${samples.size} samples ending $year-$month-$day $hour:00")
                            }
                        }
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
                            if (op == 0xB2 || hourSteps >= prev) {
                                map[hour] = hourSteps
                            }
                            map.toMap()
                        }
                        val dailyTotal = dayMap.values.sum()
                        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        if (dateStr == todayStr && (op == 0xB2 || dailyTotal >= (_steps.value ?: 0))) {
                            _steps.value = dailyTotal
                            _calories.value = settings.computeCalories(dailyTotal)
                            _distanceMeters.value = settings.computeDistanceMeters(dailyTotal)
                        }
                        _dailyStepsFlow.tryEmit(
                            DailyStepsSync(date = dateStr, totalSteps = dailyTotal, isFullHistory = (op == 0xB2))
                        )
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
            0xD1 -> {
                // Find Phone from watch: D1 0A [01|00]
                if (data.size >= 2 && (data[1].toInt() and 0xFF) == 0x0A) {
                    val stop = data.size >= 4 && (data[3].toInt() and 0xFF) == 0x00
                    if (stop) {
                        stopFindPhoneAlert()
                    } else {
                        triggerFindPhoneAlert()
                    }
                }
            }
            0xFD -> {
                // Workout realtime telemetry (14 bytes): FD <type> <hr> <cal16> <pace_m> <pace_s> <steps24> <cnt16> <km> <km_frac2>
                if (data.size == 14) {
                    val sportType = data[1].toInt() and 0xFF
                    val hr = data[2].toInt() and 0xFF
                    val calories = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
                    val paceSec = (data[5].toInt() and 0xFF) * 60 + (data[6].toInt() and 0xFF)
                    val steps = ((data[7].toInt() and 0xFF) shl 16) or
                        ((data[8].toInt() and 0xFF) shl 8) or
                        (data[9].toInt() and 0xFF)
                    val distanceM = ((data[12].toInt() and 0xFF) + (data[13].toInt() and 0xFF) / 100f) * 1000f
                    if (hr in 30..220) _heartRate.value = hr
                    _workoutRealtime.value = WorkoutRealtimeSync(
                        sportType = sportType,
                        sportName = sportNameForType(sportType),
                        hr = hr,
                        calories = calories,
                        paceSecPerKm = paceSec,
                        steps = steps,
                        distanceMeters = distanceM
                    )
                }
            }
            0x34 -> {
                val sub = if (data.size >= 2) (data[1].toInt() and 0xFF) else -1
                if (sub == 0xFA && data.size == 20) {
                    // 24h SpO2 history: 34 FA yyyy(BE) MM dd HH mm <12 x 10-min bins>
                    val year = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
                    val month = data[4].toInt() and 0xFF
                    val day = data[5].toInt() and 0xFF
                    val hour = (data[6].toInt() and 0xFF) % 24
                    val minute = (data[7].toInt() and 0xFF) % 60
                    if (year in 2020..2099 && month in 1..12 && day in 1..31) {
                        val endCal = Calendar.getInstance().apply {
                            set(year, month - 1, day, hour, minute, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        val samples = mutableListOf<Spo2HistorySample>()
                        var tMs = endCal.timeInMillis - 110 * 60_000L
                        for (i in 8..19) {
                            val v = data[i].toInt() and 0xFF
                            if (v in 70..100) {
                                samples.add(Spo2HistorySample(tMs, v))
                            }
                            tMs += 10 * 60_000L
                        }
                        if (samples.isNotEmpty()) {
                            _spo2HistoryFlow.tryEmit(samples)
                            Log.d(TAG, "Talk Go 24h SpO2 bins decoded: ${samples.size} samples")
                        }
                    }
                } else if (data.size >= 4 && (data[2].toInt() and 0xFF) == 0x00) {
                    // Spot SpO2: 34 00 00 <spo2> or 34 11 00 <spo2>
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

        // Check if this packet completes an active historical stream fetch
        val opWrite = activeOp as? BleGattOp.Write
        if (waitingForStreamEnd && opWrite?.streamEndCheck?.invoke(data) == true) {
            waitingForStreamEnd = false
            mainHandler.removeCallbacks(streamTimeoutRunnable)
            activeOp = null
            bluetoothGatt?.let { drainGattQueue(it) }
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

    private fun clearGattQueue() {
        mainHandler.removeCallbacks(streamTimeoutRunnable)
        synchronized(gattQueue) {
            gattQueue.clear()
        }
        activeOp = null
        waitingForStreamEnd = false
    }

    private fun enqueueRead(serviceUuid: String, charUuid: String) {
        synchronized(gattQueue) {
            gattQueue.addLast(BleGattOp.Read(serviceUuid, charUuid))
        }
        bluetoothGatt?.let { drainGattQueue(it) }
    }

    private fun enqueueWrite(
        serviceUuid: String,
        charUuid: String,
        data: ByteArray,
        onStarted: (() -> Unit)? = null,
        streamEndCheck: ((ByteArray) -> Boolean)? = null
    ) {
        synchronized(gattQueue) {
            gattQueue.addLast(BleGattOp.Write(serviceUuid, charUuid, data, onStarted, streamEndCheck))
        }
        bluetoothGatt?.let { drainGattQueue(it) }
    }

    private fun drainGattQueue(gatt: BluetoothGatt) {
        val next = synchronized(gattQueue) {
            if (activeOp != null || gattQueue.isEmpty()) return
            val op = gattQueue.removeFirst()
            activeOp = op
            op
        }
        val characteristic = gatt
            .getService(UUID.fromString(next.serviceUuid))
            ?.getCharacteristic(UUID.fromString(next.charUuid))
        if (characteristic == null) {
            activeOp = null
            drainGattQueue(gatt)
            return
        }

        val started = when (next) {
            is BleGattOp.Read -> gatt.readCharacteristic(characteristic)
            is BleGattOp.Write -> {
                val writeType = if (next.charUuid.equals(DizoUuids.CHAR_TALKGO_DATA_WRITE, ignoreCase = true) &&
                    (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeCharacteristic(
                        characteristic,
                        next.data,
                        writeType
                    ) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.writeType = writeType
                    @Suppress("DEPRECATION")
                    characteristic.value = next.data
                    @Suppress("DEPRECATION")
                    gatt.writeCharacteristic(characteristic)
                }
            }
        }
        if (!started) {
            Log.w(TAG, "GATT op failed to start for ${next.charUuid}")
            activeOp = null
            drainGattQueue(gatt)
        }
    }

    private fun handleReadResult(serviceUuid: String, charUuid: String, data: ByteArray) {
        val hex = data.joinToString(" ") { "%02X".format(it) }
        when (charUuid) {
            DizoUuids.CHAR_TALKGO_CMD_WRITE.lowercase() -> {
                if (data.size == 20) {
                    val fl7 = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                    val words = mutableMapOf(7 to fl7)
                    val names = listOf(6, 5, 4, 3, 2, 1)
                    for (i in names.indices) {
                        val o = 2 + 3 * i
                        words[names[i]] = ((data[o].toInt() and 0xFF) shl 16) or
                            ((data[o + 1].toInt() and 0xFF) shl 8) or
                            (data[o + 2].toInt() and 0xFF)
                    }
                    val syncTs = ((words[4] ?: 0) and 8192) != 0
                    val sleepV2 = ((words[4] ?: 0) and 262144) != 0
                    val sportSync = ((words[5] ?: 0) and 2) != 0
                    val pwd = ((words[1] ?: 0) and 1) != 0
                    diagnostic("FEATURE BITMAP (33F1): FL1=0x${"%06X".format(words[1])} FL4=0x${"%06X".format(words[4])} FL5=0x${"%06X".format(words[5])} FL6=0x${"%06X".format(words[6])} sync_ts=$syncTs sleep_v2=$sleepV2 sport_sync=$sportSync pwd=$pwd raw=$hex")
                } else {
                    diagnostic("READ 33F1 (${data.size}B): $hex")
                }
            }
            DizoUuids.CHAR_TALKGO_DATA_WRITE.lowercase() -> {
                val maxLen = if (data.size >= 2) (((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)) else 0
                diagnostic("DATA CHANNEL (34F1): maxPacketLen=$maxLen raw=$hex")
            }
            else -> handlePacket(serviceUuid, charUuid, data)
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
        val clockFmt = if (settings.clock24h.value) 0x01 else 0x02 // 1=24h, 2=12h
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
        val raiseWrist = if (settings.raiseToWake.value) 0x01 else 0x00
        val tempUnit = if (settings.isMetric.value) 0x02 else 0x01 // 2=Celsius, 1=Fahrenheit
        val cmd = byteArrayOf(
            0xA9.toByte(),
            ((height shr 8) and 0xFF).toByte(), (height and 0xFF).toByte(),
            ((weight shr 8) and 0xFF).toByte(), (weight and 0xFF).toByte(),
            0x05, 0x00, 0x00,
            ((goal shr 8) and 0xFF).toByte(), (goal and 0xFF).toByte(),
            raiseWrist.toByte(), 0xFF.toByte(), 0x00, 30,
            0x01, 0x00, tempUnit.toByte(), 0x01, 0x00
        )
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, cmd)
    }

    /**
     * Push all user-configured watch settings, reminders, alarms, and DND to the watch.
     */
    fun applyWatchSettings() {
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return

        syncUnitsAndClock()
        syncUserInfo()

        // Daily steps goal (3F 04 01 <u32 BE>)
        val goal = settings.stepsGoal.value.coerceIn(1000, 50000)
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(
                0x3F, 0x04, 0x01,
                ((goal shr 24) and 0xFF).toByte(),
                ((goal shr 16) and 0xFF).toByte(),
                ((goal shr 8) and 0xFF).toByte(),
                (goal and 0xFF).toByte()
            )
        )

        // 24h continuous HR (F7 01 = on, F7 02 = off)
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0xF7.toByte(), if (settings.continuousHr24h.value) 0x01 else 0x02)
        )

        // Auto SpO2 (34 03 <on> 00 <interval_min>)
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0x34, 0x03, if (settings.autoSpo2.value) 0x01 else 0x00, 0x00, 0x1E)
        )

        // Sedentary reminder (D3 <on> <interval> 02 03 01 00 09 00 21 00 01)
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(
                0xD3.toByte(),
                if (settings.sedentaryEnabled.value) 0x01 else 0x00,
                settings.sedentaryIntervalMin.value.coerceIn(15, 180).toByte(),
                0x02, 0x03, 0x01, 0x00,
                0x09, 0x00, 0x15, 0x00, 0x01
            )
        )

        // Drink water reminder (D4 <on> <interval> 02 03 01 00 08 00 22 00 01)
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(
                0xD4.toByte(),
                if (settings.drinkWaterEnabled.value) 0x01 else 0x00,
                settings.drinkWaterIntervalMin.value.coerceIn(15, 180).toByte(),
                0x02, 0x03, 0x01, 0x00,
                0x08, 0x00, 0x16, 0x00, 0x01
            )
        )

        // Do Not Disturb (D7 <flags> <fromH> 00 <toH> 00 <switch>)
        val dndOn = settings.dndEnabled.value
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(
                0xD7.toByte(),
                if (dndOn) 0x0F else 0x00,
                settings.dndStartHour.value.toByte(), 0x00,
                settings.dndEndHour.value.toByte(), 0x00,
                if (dndOn) 0x01 else 0x00
            )
        )

        // Classic Alarm 0 (AB 7F <HH> <mm> <02|00> 0A <02|00> 00 00)
        val alarmOn = settings.alarmEnabled.value
        val alarmFlag = (if (alarmOn) 0x02 else 0x00).toByte()
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(
                0xAB.toByte(), 0x7F,
                settings.alarmHour.value.toByte(),
                settings.alarmMinute.value.toByte(),
                alarmFlag, 0x0A, alarmFlag, 0x00, 0x00
            )
        )
        diagnostic("WATCH SETTINGS APPLIED: 24h=${settings.clock24h.value} raise=${settings.raiseToWake.value} hr24=${settings.continuousHr24h.value} spo2=${settings.autoSpo2.value} dnd=$dndOn alarm=$alarmOn")
    }

    /**
     * Buzz/vibrate the watch to help locate it (AB 00 00 00 01 02 07 01).
     */
    fun findWatch() {
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return
        diagnostic("FIND WATCH (0xAB)")
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0xAB.toByte(), 0x00, 0x00, 0x00, 0x01, 0x02, 0x07, 0x01)
        )
    }

    /** Start or stop on-demand heart-rate measurement (D6 01 + E5 11 / E5 00). */
    fun setHrMeasurement(start: Boolean) {
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return
        if (start) {
            enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xD6.toByte(), 0x01))
            enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xE5.toByte(), 0x11))
        } else {
            enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xE5.toByte(), 0x00))
        }
    }

    /** Start or stop on-demand SpO2 measurement (34 11 / 34 00). */
    fun setSpo2Measurement(start: Boolean) {
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0x34, if (start) 0x11 else 0x00)
        )
    }

    /** Start a workout on the watch (FD 11 <sportType> 01). */
    fun startWorkout(sportType: Int) {
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return
        _isWorkoutActive.value = true
        _workoutRealtime.value = WorkoutRealtimeSync(sportType, sportNameForType(sportType), 0, 0, 0, 0, 0f)
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0xFD.toByte(), 0x11, sportType.toByte(), 0x01)
        )
    }

    /** Stop the active workout on the watch (FD 00 <sportType> 01). */
    fun stopWorkout(sportType: Int) {
        _isWorkoutActive.value = false
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return
        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0xFD.toByte(), 0x00, sportType.toByte(), 0x01)
        )
    }

    private fun sportNameForType(type: Int): String = when (type) {
        0x01 -> "Outdoor Run"
        0x02 -> "Cycling"
        0x09 -> "Walking"
        0x19 -> "Free Training"
        0x23 -> "Outdoor Walk"
        else -> "Workout #$type"
    }

    /**
     * Upload a compiled 360x360 watch face `.bin` to the watch (0x26 prepare/finish on 33F1, 0x27 sections on 34F1).
     */
    fun uploadWatchFace(data: ByteArray) {
        val gatt = bluetoothGatt ?: run {
            _dialUploadStatus.value = "Watch not connected"
            return
        }
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) {
            _dialUploadStatus.value = "Talk Go dial service not found"
            return
        }
        if (data.size > 1_048_576) {
            _dialUploadStatus.value = "Watch face too large (${data.size / 1024} KB > 1024 KB max)"
            diagnostic("DIAL UPLOAD ABORTED: ${data.size} bytes exceeds 1048576 byte limit")
            return
        }

        val chunkSize = 241
        val flashBlock = 4096
        val totalSections = (data.size + chunkSize - 1) / chunkSize
        _dialUploadProgress.value = 0f
        _dialUploadStatus.value = "Preparing watch (${data.size / 1024} KB)..."
        diagnostic("DIAL UPLOAD START: ${data.size} bytes in $totalSections sections")

        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0x26, 0x02),
            streamEndCheck = { p -> p.size >= 2 && (p[0].toInt() and 0xFF) == 0x26 && (p[1].toInt() and 0xFF) == 0x02 }
        )

        var block = 0
        for (sec in 0 until totalSections) {
            val off = sec * chunkSize
            val len = (data.size - off).coerceAtMost(chunkSize)
            val pkt = ByteArray(3 + len)
            pkt[0] = 0x27
            pkt[1] = ((sec shr 8) and 0xFF).toByte()
            pkt[2] = (sec and 0xFF).toByte()
            System.arraycopy(data, off, pkt, 3, len)

            val newBlock = ((sec + 1) * chunkSize) / flashBlock
            val waitBlockAck = newBlock > block && sec < totalSections - 1
            if (waitBlockAck) block = newBlock

            val progress = (sec + 1).toFloat() / totalSections
            enqueueWrite(
                DizoUuids.SERVICE_TALKGO_DATA,
                DizoUuids.CHAR_TALKGO_DATA_WRITE,
                pkt,
                onStarted = {
                    _dialUploadProgress.value = progress
                    _dialUploadStatus.value = "Uploading ${(progress * 100).toInt()}%"
                },
                streamEndCheck = if (waitBlockAck) {
                    { p -> p.size >= 3 && (p[0].toInt() and 0xFF) == 0x26 && (p[1].toInt() and 0xFF) == 0x03 }
                } else null
            )
        }

        enqueueWrite(
            DizoUuids.SERVICE_TALKGO_REALTIME,
            DizoUuids.CHAR_TALKGO_CMD_WRITE,
            byteArrayOf(0x26, 0x03, 0x00),
            onStarted = {
                _dialUploadProgress.value = 1f
                _dialUploadStatus.value = "Finalizing on watch..."
            },
            streamEndCheck = { p -> p.size >= 3 && (p[0].toInt() and 0xFF) == 0x26 && (p[1].toInt() and 0xFF) == 0x03 && (p[2].toInt() and 0xFF) != 0x04 }
        )
    }

    /**
     * Forward a phone notification to the watch via chunked UTF-16BE 0xC5 packets.
     * appType: 3=SMS, 4=Generic, 6=Twitter, 7=WhatsApp, 9=Messenger, 13=Instagram, 19=Email, 24=Telegram.
     */
    fun sendWatchNotification(text: String, appType: Int = 4) {
        val gatt = bluetoothGatt ?: return
        if (gatt.getService(UUID.fromString(DizoUuids.SERVICE_TALKGO_REALTIME)) == null) return
        if (text.isBlank()) return

        val payload = text.take(127).toByteArray(Charsets.UTF_16BE)
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < payload.size) {
            val end = (offset + 16).coerceAtMost(payload.size)
            chunks.add(payload.copyOfRange(offset, end))
            offset = end
        }
        if (chunks.isEmpty()) chunks.add(ByteArray(0))

        // Chunk 0: C5 00 <type> <totalBytes> + chunk0
        val firstPacket = byteArrayOf(0xC5.toByte(), 0x00, appType.toByte(), payload.size.toByte()) + chunks[0]
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, firstPacket) { pkt ->
            pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == 0xC5 && (pkt[1].toInt() and 0xFF) == 0x00
        }

        for (idx in 1 until chunks.size) {
            val p = byteArrayOf(0xC5.toByte(), idx.toByte()) + chunks[idx]
            enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, p) { pkt ->
                pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == 0xC5 && (pkt[1].toInt() and 0xFF) == idx
            }
        }

        // End marker: C5 FD
        enqueueWrite(DizoUuids.SERVICE_TALKGO_REALTIME, DizoUuids.CHAR_TALKGO_CMD_WRITE, byteArrayOf(0xC5.toByte(), 0xFD.toByte())) { pkt ->
            pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == 0xC5 && (pkt[1].toInt() and 0xFF) == 0xFD
        }
    }

    private fun triggerFindPhoneAlert() {
        diagnostic("FIND PHONE triggered by watch (D1 0A)")
        mainHandler.post {
            try {
                stopFindPhoneAlert()
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                activeRingtone = RingtoneManager.getRingtone(context, uri)?.also { it.play() }

                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createOneShot(1500, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(1500)
                }
                mainHandler.postDelayed({ stopFindPhoneAlert() }, 8000L)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to play Find Phone alert", e)
            }
        }
    }

    private fun stopFindPhoneAlert() {
        try {
            activeRingtone?.stop()
            activeRingtone = null
        } catch (_: Exception) {
        }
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
        diagnostic("WEATHER PUSH (0xCA): cur=${weather.temperatureCelsius}C low=${weather.tempMinToday}C high=${weather.tempMaxToday}C code=$condToday")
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
            Log.d(TAG, "Talk Go requesting steps (B2 FA), sleep (31 01), 24h HR (F7 FA), 24h SpO2 (34 FA)")
            enqueueWrite(
                DizoUuids.SERVICE_TALKGO_REALTIME,
                DizoUuids.CHAR_TALKGO_CMD_WRITE,
                byteArrayOf(0xB2.toByte(), 0xFA.toByte())
            ) { pkt -> pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == 0xB2 && (pkt[1].toInt() and 0xFF) == 0xFD }

            enqueueWrite(
                DizoUuids.SERVICE_TALKGO_REALTIME,
                DizoUuids.CHAR_TALKGO_CMD_WRITE,
                byteArrayOf(0x31, 0x01)
            ) { pkt -> pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == 0x31 && (pkt[1].toInt() and 0xFF) == 0x02 }

            enqueueWrite(
                DizoUuids.SERVICE_TALKGO_REALTIME,
                DizoUuids.CHAR_TALKGO_CMD_WRITE,
                byteArrayOf(0xF7.toByte(), 0xFA.toByte(), 0, 0, 0, 0, 0, 0)
            ) { pkt -> pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == 0xF7 && (pkt[1].toInt() and 0xFF) == 0xFD }

            enqueueWrite(
                DizoUuids.SERVICE_TALKGO_REALTIME,
                DizoUuids.CHAR_TALKGO_CMD_WRITE,
                byteArrayOf(0x34, 0xFA.toByte())
            ) { pkt -> pkt.size >= 2 && (pkt[0].toInt() and 0xFF) == 0x34 && (pkt[1].toInt() and 0xFF) == 0xFD }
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
