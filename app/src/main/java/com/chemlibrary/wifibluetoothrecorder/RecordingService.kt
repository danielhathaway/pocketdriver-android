package com.example.wifibluetoothrecorder

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult as BleScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.ScanResult as WifiScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.wifibluetoothrecorder.RecordingSession.Phase
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class RecordingService : Service() {

    companion object {
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1001
        private const val INTERVAL_SECONDS = 5L
        private const val ACTION_STOP_RECORDING = "com.example.wifibluetoothrecorder.STOP_RECORDING"
        @Volatile private var currentStatus = AtomicReference(RecordingSession.State())
        internal val state: RecordingSession.State get() = currentStatus.get()

        internal fun notificationsAvailable(context: Context): Boolean =
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                context.getSystemService(NotificationManager::class.java)
                    ?.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private val bleScan: BleScanLifecycle<BluetoothLeScanner> = BleScanLifecycle { scanner ->
        scanner.stopScan(bleScanCallback)
    }
    private val seenWifi = WifiObservationCache()
    private val mainHandler = android.os.Handler(Looper.getMainLooper())
    private val session = RecordingSession(
        clock = MeasurementClock(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis()),
        elapsedNanos = SystemClock::elapsedRealtimeNanos,
        openStore = { RecordingStore.get(applicationContext) },
        onReady = ::startCapture,
        onFailure = ::stopAfterFailure
    )

    private lateinit var wifiManager: WifiManager
    private var bluetoothAdapter: BluetoothAdapter? = null
    private val fusedLocation by lazy { LocationServices.getFusedLocationProviderClient(this) }

    private var scheduler: ScheduledExecutorService? = null

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) != BluetoothAdapter.STATE_ON) {
                    bleScan.adapterOff()
                }
                return
            }
            if (intent.action != BluetoothDevice.ACTION_FOUND) return
            val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            } ?: return

            recordBluetooth(device, intent)
        }
    }

    @SuppressLint("MissingPermission") // Checked at runtime; revocations are also caught below.
    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                try {
                    if (hasLocationPermission()) {
                        @Suppress("DEPRECATION")
                        val results = wifiManager.scanResults ?: emptyList()
                        recordWifiResults(results)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private val bleScanCallback: ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: BleScanResult) {
            val receivedElapsed = SystemClock.elapsedRealtimeNanos()
            val receivedTime = System.currentTimeMillis()
            recordBleAdvertisement(result, callbackType, "single", receivedElapsed, receivedTime)
        }

        override fun onBatchScanResults(results: MutableList<BleScanResult>) {
            val receivedElapsed = SystemClock.elapsedRealtimeNanos()
            val receivedTime = System.currentTimeMillis()
            results.forEachIndexed { index,result ->
                recordBleAdvertisement(result, null, "batch", receivedElapsed, receivedTime, index, results.size)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            // Retry on a later cycle if Android rejected the scan. Other recording continues.
            bleScan.scanFailed(errorCode == ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED)
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (session.state.phase != Phase.RECORDING) return
            val locations = result.locations.filter { it.hasAccuracy() }.map { location ->
                TimedLocation(location.elapsedRealtimeNanos, location.time, location.latitude,
                    location.longitude, location.accuracy.toDouble())
            }
            session.addLocations(locations)
        }
    }

    override fun onCreate() {
        super.onCreate()

        wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = btManager?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()

        createNotificationChannel()

        ContextCompat.registerReceiver(
            this,
            bluetoothReceiver,
            IntentFilter(BluetoothDevice.ACTION_FOUND).apply { addAction(BluetoothAdapter.ACTION_STATE_CHANGED) },
            ContextCompat.RECEIVER_EXPORTED
        )

        ContextCompat.registerReceiver(
            this,
            wifiReceiver,
            IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_RECORDING) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (currentStatus === session.status) return START_NOT_STICKY
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (!notificationsAvailable(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        currentStatus = session.status
        session.start()
        return START_NOT_STICKY
    }

    private fun startCapture() {
        mainHandler.post {
            if (session.state.phase == Phase.RECORDING) {
                startLocationUpdates()
                startPeriodicScans()
            }
        }
    }

    private fun stopAfterFailure() {
        mainHandler.post {
            if (currentStatus === session.status && session.state.phase == Phase.STOPPING) stopSelf()
        }
    }

    private fun startPeriodicScans() {
        if (scheduler != null) return

        scheduler = Executors.newSingleThreadScheduledExecutor().also { executor ->
            executor.scheduleWithFixedDelay(
                {
                    if (notificationsAvailable(this)) performScanCycle() else stopSelf()
                },
                0,
                INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun performScanCycle() {
        if (session.state.phase != Phase.RECORDING) return

        // Wi-Fi scans can be throttled by Android. The latest available results
        // are recorded every cycle, and a new scan is requested where possible.
        try {
            if (hasLocationPermission()) {
                @Suppress("DEPRECATION")
                wifiManager.startScan()
                @Suppress("DEPRECATION")
                val results = wifiManager.scanResults ?: emptyList()
                recordWifiResults(results)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Classic Bluetooth discovery is comparatively expensive and may be
        // throttled by the OS/device. We request it for each cycle when possible.
        try {
            val adapter = bluetoothAdapter
            if (adapter != null && hasBluetoothScanPermission() && adapter.isEnabled) {
                if (!adapter.isDiscovering) adapter.startDiscovery()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Keep one BLE scan active: repeated stop/start cycles trigger Android throttling.
        try {
            val adapter = bluetoothAdapter ?: return
            bleScan.startIfNeeded(findScanner = {
                if (session.state.phase == Phase.RECORDING && hasBluetoothScanPermission() && adapter.isEnabled) {
                    adapter.bluetoothLeScanner
                } else null
            }) { scanner, legacyFallback ->
                val settings = ScanSettings.Builder()
                    .setLegacy(legacyFallback || !adapter.isLeExtendedAdvertisingSupported).build()
                scanner.startScan(null, settings, bleScanCallback)
            }
        } catch (_: SecurityException) { }
    }

    private fun signal(type: String, transport: String = "", data: org.json.JSONObject,
        measuredNanos: Long?, source: String, receivedElapsed: Long = SystemClock.elapsedRealtimeNanos(),
        receivedTime: Long = System.currentTimeMillis()): PendingSignal = PendingSignal(
        type, transport, data.toString(), measuredNanos, receivedElapsed, receivedTime, source)

    @SuppressLint("MissingPermission")
    private fun recordWifiResults(results: List<WifiScanResult>) {
        // Android often broadcasts cached results as well as returning them during the polling cycle.
        // Persist a BSSID/timestamp pair only once per recording.
        val rows = synchronized(seenWifi) {
            results.filter { result ->
                seenWifi.accept(result.BSSID ?: "", result.timestamp)
            }.map { result ->
                @Suppress("DEPRECATION")
                signal("wifi", data=org.json.JSONObject().put("bssid", result.BSSID).put("ssid", result.SSID)
                    .put("scan_timestamp_us", result.timestamp)
                    .put("mode", "unknown").put("chan", RadioFields.frequencyToChannel(result.frequency))
                    .put("channel_width", result.channelWidth).put("signal", result.level).put("security", RadioFields.security(result.capabilities ?: "")),
                    measuredNanos=MeasurementClock.wifiNanos(result.timestamp), source="wifi_scan")
            }
        }
        session.addSignals(rows)
    }

    private fun recordBleAdvertisement(result: BleScanResult, callbackType: Int?, delivery: String,
        receivedElapsed: Long, receivedTime: Long, batchIndex: Int? = null, batchSize: Int? = null) {
        val data = BluetoothObservationEncoder.ble(result, callbackType, delivery, batchIndex, batchSize)
        session.addSignals(listOf(signal("bluetooth", "le", data, result.timestampNanos, "ble_scan", receivedElapsed, receivedTime)))
    }

    private fun recordBluetooth(device: BluetoothDevice, intent: Intent) {
        val receivedElapsed = SystemClock.elapsedRealtimeNanos()
        val receivedTime = System.currentTimeMillis()
        val data = BluetoothObservationEncoder.classic(device, intent)
        // ACTION_FOUND has no hardware measurement timestamp. The GPS-only policy still applies.
        session.addSignals(listOf(signal("bluetooth", "classic", data, null, "unavailable", receivedElapsed, receivedTime)))
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return

        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            1_000L
        ).setMinUpdateIntervalMillis(500L).build()

        try {
            fusedLocation.requestLocationUpdates(
                request,
                locationCallback,
                Looper.getMainLooper()
            )
        } catch (_: SecurityException) {
        }
    }

    private fun stopLocationUpdates() {
        fusedLocation.removeLocationUpdates(locationCallback)
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    private fun hasBluetoothScanPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.recording_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP_RECORDING),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.recording_notification_title))
            .setContentText(getString(R.string.recording_notification_body))
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_stop, getString(R.string.stop_recording), stopIntent)
            .build()
    }

    @SuppressLint("MissingPermission") // Radio shutdown is best-effort after permission revocation.
    override fun onDestroy() {
        session.stop()
        scheduler?.shutdownNow()
        scheduler = null

        try {
            bluetoothAdapter?.cancelDiscovery()
        } catch (_: Exception) {
        }

        try {
            bleScan.close()
        } catch (_: Exception) {
        }

        stopLocationUpdates()

        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(wifiReceiver)
        } catch (_: Exception) {
        }

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
