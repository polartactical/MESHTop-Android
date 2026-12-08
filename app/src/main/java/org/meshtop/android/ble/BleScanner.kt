package org.meshtop.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

const val MESHCORE_NUS_SERVICE = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
const val MESHCORE_NUS_RX = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
const val MESHCORE_NUS_TX = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

/** Finds advertised Nordic-UART MeshCore companions, plus devices named MeshCore for older advertisements. */
class BleScanner {
    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val scanner get() = adapter?.bluetoothLeScanner
    private val found = ConcurrentHashMap<String, NearbyRadio>()
    private val _devices = MutableStateFlow<List<NearbyRadio>>(emptyList())
    val devices: StateFlow<List<NearbyRadio>> = _devices
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = publish(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::publish)
        override fun onScanFailed(errorCode: Int) { _scanning.value = false }
    }

    @SuppressLint("MissingPermission")
    private fun publish(result: ScanResult) {
        val device = result.device
        val address = runCatching { device.address }.getOrDefault("unknown-${result.hashCode()}")
        val name = runCatching { device.name }.getOrNull() ?: result.scanRecord?.deviceName ?: "Unnamed BLE device"
        val serviceUuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid.toString() }
        val advertisesNus = serviceUuids.any { it.equals(MESHCORE_NUS_SERVICE, true) }
        val nameLooksLikeMeshCore = name.startsWith("meshcore", ignoreCase = true)
        if (!advertisesNus && !nameLooksLikeMeshCore) return
        found[address] = NearbyRadio(name, address, result.rssi, advertisesNus)
        _devices.value = found.values.sortedWith(compareByDescending<NearbyRadio> { it.advertisesNus }.thenByDescending { it.rssi })
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val bleScanner = scanner ?: return false
        return runCatching {
            found.clear()
            _devices.value = emptyList()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            bleScanner.startScan(null, settings, callback)
            _scanning.value = true
            true
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        runCatching { scanner?.stopScan(callback) }
        _scanning.value = false
    }
}

data class NearbyRadio(val name: String, val address: String, val rssi: Int, val advertisesNus: Boolean)
