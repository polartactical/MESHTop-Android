package org.meshtop.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import java.util.ArrayDeque
import java.util.UUID
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Transport diagnostics exposed to the in-app troubleshooting screen. */
data class BleDiagnostics(
    val deviceName: String = "—",
    val deviceAddress: String = "—",
    val bondState: String = "Unknown",
    val connectionState: String = "Disconnected",
    val lastGattStatus: String = "—",
    val mtu: Int = 23,
    val serviceDiscovery: String = "Not started",
    val serviceFound: Boolean = false,
    val txProperties: String = "—",
    val rxProperties: String = "—",
    val writeMode: String = "—",
    val localNotifications: String = "Not enabled",
    val cccdStatus: String = "Not written",
    val receivedFrames: Long = 0,
    val receivedBytes: Long = 0,
    val transmittedFramesQueued: Long = 0,
    val transmittedFramesCompleted: Long = 0,
    val transmittedBytes: Long = 0,
    val writeQueueDepth: Int = 0,
    val writeErrors: Long = 0,
    val lastRxAt: String = "Never",
    val lastRxHex: String = "—",
    val lastTxAt: String = "Never",
    val lastTxHex: String = "—",
    val lastEvent: String = "Waiting for connection"
)

/** Android GATT transport for the Nordic UART service used by MeshCore Companion Radio firmware. */
class MeshCoreBleClient(
    private val context: Context,
    private val onState: (String) -> Unit,
    private val onReady: (String) -> Unit,
    private val onFrame: (ByteArray) -> Unit,
    private val onDisconnected: (String) -> Unit,
    private val onDiagnostics: (BleDiagnostics) -> Unit,
) {
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var writeCharacteristic: BluetoothGattCharacteristic? = null
    @Volatile private var selectedWriteType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    private val pendingWrites = ArrayDeque<ByteArray>()
    private var writing = false
    @Volatile private var ready = false
    private var connectedName = "MeshCore radio"
    @Volatile private var negotiatedMtu = 23
    @Volatile private var servicesRequested = false
    private var bondReceiver: BroadcastReceiver? = null
    private var diagnostics = BleDiagnostics()

    @Synchronized
    private fun updateDiagnostics(change: BleDiagnostics.() -> BleDiagnostics) {
        diagnostics = diagnostics.change()
        onDiagnostics(diagnostics)
    }

    private fun nowLabel(): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
    private fun hex(bytes: ByteArray): String = bytes.take(32).joinToString(" ") { "%02X".format(it) } + if (bytes.size > 32) " … (${bytes.size} bytes)" else ""
    private fun propertyNames(properties: Int): String = buildList {
        if (properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("READ")
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("WRITE")
        if (properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("WRITE_NO_RESPONSE")
        if (properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("NOTIFY")
        if (properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("INDICATE")
    }.ifEmpty { listOf("none") }.joinToString(", ")

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice, name: String) {
        disconnect()
        connectedName = name
        updateDiagnostics { copy(deviceName = name, deviceAddress = device.address, bondState = bondLabel(device.bondState), connectionState = "Pairing / connecting", mtu = 23, serviceDiscovery = "Not started", serviceFound = false, txProperties = "—", rxProperties = "—", writeMode = "—", localNotifications = "Not enabled", cccdStatus = "Not written", writeQueueDepth = 0, lastEvent = "Connect requested for $name") }
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            openGatt(device)
        } else {
            onState("Pairing with $name — complete the Android Bluetooth pairing prompt")
            updateDiagnostics { copy(bondState = bondLabel(device.bondState), lastEvent = "Android bonding requested") }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                    val changed = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    if (changed?.address != device.address) return
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)) {
                        BluetoothDevice.BOND_BONDED -> {
                            updateDiagnostics { copy(bondState = "Bonded", lastEvent = "Android bond completed") }
                            unregisterBondReceiver()
                            openGatt(device)
                        }
                        BluetoothDevice.BOND_NONE -> {
                            val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                            if (previous == BluetoothDevice.BOND_BONDING) {
                                unregisterBondReceiver()
                                onState("Bluetooth pairing failed or was cancelled")
                                updateDiagnostics { copy(bondState = "Not bonded", lastEvent = "Android bonding failed or was cancelled") }
                            }
                        }
                    }
                }
            }
            bondReceiver = receiver
            val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(receiver, filter)
            val bondingStarted = device.bondState == BluetoothDevice.BOND_BONDING || device.createBond()
            if (!bondingStarted) {
                unregisterBondReceiver()
                onState("Android could not start Bluetooth pairing")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openGatt(device: BluetoothDevice) {
        onState("Connecting to $connectedName")
        updateDiagnostics { copy(connectionState = "Connecting", bondState = bondLabel(device.bondState), lastEvent = "Opening BLE GATT connection") }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun bondLabel(state: Int): String = when (state) {
        BluetoothDevice.BOND_BONDED -> "Bonded"
        BluetoothDevice.BOND_BONDING -> "Bonding"
        else -> "Not bonded"
    }

    private fun unregisterBondReceiver() {
        val receiver = bondReceiver ?: return
        runCatching { context.unregisterReceiver(receiver) }
        bondReceiver = null
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        unregisterBondReceiver()
        ready = false
        servicesRequested = false
        updateDiagnostics { copy(connectionState = "Disconnected", localNotifications = "Disabled", cccdStatus = "Not written", writeQueueDepth = 0, lastEvent = "Disconnect requested") }
        negotiatedMtu = 23
        synchronized(pendingWrites) {
            pendingWrites.clear()
            writing = false
        }
        writeCharacteristic = null
        // Detach before closing so late callbacks from this GATT cannot
        // reset a newly connected session or publish stale notifications.
        val previous = gatt
        gatt = null
        // A revoked Bluetooth permission must not prevent local cleanup.
        // Attempt close even when the platform rejects disconnect.
        runCatching { previous?.disconnect() }
        runCatching { previous?.close() }
    }

    fun sendFrame(frame: ByteArray) {
        if (!ready || frame.isEmpty()) return
        if (frame.size > negotiatedMtu - 3) {
            updateDiagnostics { copy(writeErrors = writeErrors + 1, lastEvent = "Frame too large: ${frame.size} bytes; payload limit ${negotiatedMtu - 3}") }
            onState("MeshCore frame (${frame.size} bytes) exceeds negotiated BLE payload (${negotiatedMtu - 3} bytes)")
            return
        }
        synchronized(pendingWrites) {
            if (pendingWrites.size >= 64) {
                updateDiagnostics { copy(writeErrors = writeErrors + 1, lastEvent = "BLE transmit queue full; frame discarded") }
                onState("BLE transmit queue full; frame discarded")
                return
            }
            pendingWrites.addLast(frame)
            updateDiagnostics { copy(transmittedFramesQueued = transmittedFramesQueued + 1, transmittedBytes = transmittedBytes + frame.size, writeQueueDepth = pendingWrites.size, lastTxAt = nowLabel(), lastTxHex = hex(frame), lastEvent = "Protocol frame queued for BLE write") }
        }
        writeNext()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun writeNext() {
        val activeGatt = gatt ?: return
        val characteristic = writeCharacteristic ?: return
        val frame = synchronized(pendingWrites) {
            if (writing || pendingWrites.isEmpty()) return
            writing = true
            pendingWrites.first()
        }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            activeGatt.writeCharacteristic(characteristic, frame, selectedWriteType) == BluetoothGatt.GATT_SUCCESS
        } else {
            characteristic.writeType = selectedWriteType
            characteristic.value = frame
            activeGatt.writeCharacteristic(characteristic)
        }
        if (!accepted) {
            synchronized(pendingWrites) {
                if (pendingWrites.isNotEmpty()) pendingWrites.removeFirst()
                writing = false
            }
            updateDiagnostics { copy(writeErrors = writeErrors + 1, writeQueueDepth = pendingWrites.size, lastEvent = "BLE write could not be queued") }
            onState("BLE write could not be queued")
        }
    }

    private fun recordRx(bytes: ByteArray) {
        val payload = bytes.copyOf()
        updateDiagnostics { copy(receivedFrames = receivedFrames + 1, receivedBytes = receivedBytes + payload.size, lastRxAt = nowLabel(), lastRxHex = hex(payload), lastEvent = "Received ${payload.size}-byte NUS notification") }
        onFrame(payload)
    }

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (gatt !== g) { g.close(); return }
            updateDiagnostics { copy(lastGattStatus = "connection callback status=$status", connectionState = if (newState == BluetoothProfile.STATE_CONNECTED) "Connected" else if (newState == BluetoothProfile.STATE_DISCONNECTED) "Disconnected" else "State $newState", lastEvent = "GATT connection callback: status=$status, state=$newState") }
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                onState("Connected; negotiating BLE MTU")
                updateDiagnostics { copy(connectionState = "Connected", lastEvent = "GATT connected; requesting MTU 512") }
                if (!g.requestMtu(512)) {
                    servicesRequested = true
                    updateDiagnostics { copy(mtu = negotiatedMtu, lastEvent = "MTU request was not accepted; using default MTU $negotiatedMtu") }
                    g.discoverServices()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                ready = false
                writeCharacteristic = null
                synchronized(pendingWrites) {
                    pendingWrites.clear()
                    writing = false
                }
                updateDiagnostics { copy(connectionState = "Disconnected", localNotifications = "Disabled", cccdStatus = "Not written", writeQueueDepth = 0, lastEvent = "GATT disconnected; status=$status") }
                onDisconnected(if (status == BluetoothGatt.GATT_SUCCESS) "Radio disconnected" else "GATT connection error ($status)")
                g.close()
                if (gatt === g) gatt = null
            }
        }

        @Suppress("DEPRECATION")
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (gatt !== g || servicesRequested) return
            if (status == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = mtu
            updateDiagnostics { copy(mtu = negotiatedMtu, lastGattStatus = "MTU callback status=$status", lastEvent = "MTU negotiated: $negotiatedMtu (status=$status)") }
            servicesRequested = true
            onState("BLE MTU ${negotiatedMtu}; discovering MeshCore services")
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (gatt !== g) return
            updateDiagnostics { copy(lastGattStatus = "service discovery status=$status", serviceDiscovery = if (status == BluetoothGatt.GATT_SUCCESS) "Completed" else "Failed ($status)", lastEvent = "GATT service discovery completed: status=$status") }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                onState("Could not discover radio services ($status)")
                return
            }
            val service = g.getService(UUID.fromString(MESHCORE_NUS_SERVICE))
            val tx = service?.getCharacteristic(UUID.fromString(MESHCORE_NUS_TX))
            val rx = service?.getCharacteristic(UUID.fromString(MESHCORE_NUS_RX))
            if (service == null || tx == null || rx == null) {
                updateDiagnostics { copy(serviceFound = false, lastEvent = "MeshCore NUS service or TX/RX characteristic missing") }
                onState("Device does not expose the MeshCore Nordic UART service")
                g.disconnect()
                return
            }
            val canNotify = (tx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
            val canWrite = (rx.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0
            if (!canNotify || !canWrite) {
                updateDiagnostics { copy(txProperties = propertyNames(tx.properties), rxProperties = propertyNames(rx.properties), lastEvent = "Unexpected NUS characteristic properties") }
                onState("MeshCore UART characteristics have unexpected properties")
                g.disconnect()
                return
            }
            writeCharacteristic = rx
            selectedWriteType = if ((rx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            val writeModeName = if (selectedWriteType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) "WRITE (with response)" else "WRITE_NO_RESPONSE"
            updateDiagnostics { copy(serviceFound = true, txProperties = propertyNames(tx.properties), rxProperties = propertyNames(rx.properties), writeMode = writeModeName, lastEvent = "MeshCore NUS service and TX/RX characteristics found; using $writeModeName") }
            val localNotifyEnabled = g.setCharacteristicNotification(tx, true)
            updateDiagnostics { copy(localNotifications = if (localNotifyEnabled) "Enabled locally" else "Failed locally", lastEvent = "setCharacteristicNotification returned $localNotifyEnabled") }
            if (!localNotifyEnabled) {
                updateDiagnostics { copy(lastEvent = "setCharacteristicNotification failed") }
                onState("Could not enable MeshCore notifications")
                g.disconnect()
                return
            }
            val cccd = tx.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
            if (cccd == null) {
                updateDiagnostics { copy(cccdStatus = "Descriptor missing", lastEvent = "TX characteristic has no CCCD descriptor") }
                onState("MeshCore notification descriptor is missing")
                g.disconnect()
                return
            }
            val queued = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
            } else {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(cccd)
            }
            updateDiagnostics { copy(cccdStatus = if (queued) "Write queued" else "Queue failed", lastEvent = "CCCD descriptor write queued=$queued") }
            if (!queued) {
                onState("Could not subscribe to MeshCore notifications")
                g.disconnect()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== g) return
            if (descriptor.uuid == UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")) {
                updateDiagnostics { copy(cccdStatus = if (status == BluetoothGatt.GATT_SUCCESS) "Enabled (write confirmed)" else "Failed ($status)", lastGattStatus = "CCCD write status=$status", lastEvent = "CCCD notification subscription status=$status") }
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    ready = true
                    onState("MeshCore companion link ready")
                    onReady(connectedName)
                    writeNext()
                } else {
                    onState("MeshCore notification subscription failed ($status)")
                    g.disconnect()
                }
            }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (gatt !== g) return
            characteristic.value?.let { if (characteristic.uuid == UUID.fromString(MESHCORE_NUS_TX)) recordRx(it) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (gatt !== g) return
            if (characteristic.uuid == UUID.fromString(MESHCORE_NUS_TX)) recordRx(value)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (gatt !== g) return
            synchronized(pendingWrites) {
                if (pendingWrites.isNotEmpty()) pendingWrites.removeFirst()
                writing = false
                updateDiagnostics { copy(transmittedFramesCompleted = if (status == BluetoothGatt.GATT_SUCCESS) transmittedFramesCompleted + 1 else transmittedFramesCompleted, writeErrors = if (status == BluetoothGatt.GATT_SUCCESS) writeErrors else writeErrors + 1, writeQueueDepth = pendingWrites.size, lastGattStatus = "characteristic write status=$status", lastEvent = "BLE characteristic write callback: status=$status") }
            }
            if (status != BluetoothGatt.GATT_SUCCESS) onState("MeshCore frame write failed ($status)")
            writeNext()
        }
    }
}
