package org.meshtop.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread

const val MESHCORE_NUS_SERVICE = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
const val MESHCORE_NUS_RX = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
const val MESHCORE_NUS_TX = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

/** Bounded, main-thread-owned discovery; each scan has its own callback and token. */
class BleScanner {
    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val fence = BleSessionFence()
    private var activeScanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null
    private var timeout: Runnable? = null
    private val found = linkedMapOf<String, NearbyRadio>()
    private val _devices = MutableStateFlow<List<NearbyRadio>>(emptyList())
    val devices: StateFlow<List<NearbyRadio>> = _devices
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    @SuppressLint("MissingPermission")
    private fun publish(token: Long, result: ScanResult) {
        if (!fence.accepts(token)) return
        val device = result.device
        val address = runCatching { device.address }.getOrNull()
            ?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) } ?: return
        val name = runCatching { device.name }.getOrNull() ?: result.scanRecord?.deviceName ?: "Unnamed BLE device"
        val serviceUuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid.toString() }
        val advertisesNus = serviceUuids.any { it.equals(MESHCORE_NUS_SERVICE, true) }
        val nameLooksLikeMeshCore = name.startsWith("meshcore", ignoreCase = true)
        if (!advertisesNus && !nameLooksLikeMeshCore) return
        // Retain existing candidates for the picker, but bound memory on busy networks.
        if (address !in found && found.size >= 256) return
        found[address] = NearbyRadio(name, address, result.rssi, advertisesNus)
        _devices.value = found.values.sortedWith(compareByDescending<NearbyRadio> { it.advertisesNus }.thenByDescending { it.rssi })
    }

    @MainThread
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (fence.active != null) return true
        _error.value = null
        val token = fence.begin()
        return try {
            val scanner = adapter?.bluetoothLeScanner ?: run {
                finish("Bluetooth is unavailable or turned off.")
                return false
            }
            found.clear()
            _devices.value = emptyList()
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    handler.post { publish(token, result) }
                }
                override fun onBatchScanResults(results: MutableList<ScanResult>) {
                    val batch = results.toList()
                    handler.post { batch.forEach { publish(token, it) } }
                }
                override fun onScanFailed(errorCode: Int) {
                    handler.post {
                        if (fence.accepts(token)) finish("Bluetooth scan failed (error $errorCode). Retry scanning.")
                    }
                }
            }
            activeScanner = scanner
            activeCallback = callback
            _scanning.value = true
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(null, settings, callback)
            val task = Runnable { if (fence.accepts(token)) finish() }
            timeout = task
            // Low-latency scanning is temporary; candidates remain selectable.
            handler.postDelayed(task, 30_000L)
            true
        } catch (_: SecurityException) {
            finish()
            permissionDenied()
            false
        } catch (error: Exception) {
            finish("Could not start Bluetooth scan (${error.javaClass.simpleName}).")
            false
        }
    }

    @MainThread
    fun permissionDenied() {
        _error.value = "Bluetooth scanning permission is required. Grant the requested permission and retry."
    }

    @SuppressLint("MissingPermission")
    private fun finish(error: String? = null) {
        fence.end()
        timeout?.let(handler::removeCallbacks)
        timeout = null
        val scanner = activeScanner
        val callback = activeCallback
        activeScanner = null
        activeCallback = null
        _scanning.value = false
        if (error != null) _error.value = error
        if (scanner != null && callback != null) runCatching { scanner.stopScan(callback) }
    }

    @MainThread
    fun stop() { finish() }
}

data class NearbyRadio(val name: String, val address: String, val rssi: Int, val advertisesNus: Boolean)
