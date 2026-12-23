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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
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

/**
 * Nordic UART transport. All session state, platform calls and callbacks are
 * confined to the main looper (including the ViewModel protocol pump).
 * Binder callbacks only capture their arguments and post to this looper.
 */
class MeshCoreBleClient(
    private val context: Context,
    private val onState: (String) -> Unit,
    private val onReady: (String) -> Unit,
    private val onFrame: (ByteArray) -> Unit,
    private val onDisconnected: (String) -> Unit,
    private val onDiagnostics: (BleDiagnostics) -> Unit,
) {
    private enum class Stage { PAIRING, CONNECTING, MTU, DISCOVERY, SUBSCRIBING, READY }

    private val handler = Handler(Looper.getMainLooper())
    private val fence = BleSessionFence()
    private var stage: Stage? = null
    private var gatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var selectedWriteType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    private val pendingWrites = ArrayDeque<ByteArray>()
    private var writing = false
    private var connectedName = "MeshCore radio"
    private var negotiatedMtu = 23
    private var bondReceiver: BroadcastReceiver? = null
    private var phaseTimeout: Runnable? = null
    private var phaseDeadlineElapsed = 0L
    private var phaseTimeoutReason = ""
    private var writeTimeout: Runnable? = null
    private var writeDeadlineElapsed = 0L
    private var diagnostics = BleDiagnostics()

    private val serviceUuid = UUID.fromString(MESHCORE_NUS_SERVICE)
    private val txUuid = UUID.fromString(MESHCORE_NUS_TX)
    private val rxUuid = UUID.fromString(MESHCORE_NUS_RX)
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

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

    private fun cancelPhaseTimeout() {
        phaseTimeout?.let(handler::removeCallbacks)
        phaseTimeout = null
        phaseDeadlineElapsed = 0L
        phaseTimeoutReason = ""
    }

    private fun cancelWriteTimeout() {
        writeTimeout?.let(handler::removeCallbacks)
        writeTimeout = null
        writeDeadlineElapsed = 0L
    }

    private fun enter(token: Long, next: Stage, timeoutMs: Long, reason: String) {
        cancelPhaseTimeout()
        stage = next
        val task = Runnable { if (fence.accepts(token) && stage == next) fail(token, reason) }
        phaseTimeout = task
        phaseDeadlineElapsed = SystemClock.elapsedRealtime() + timeoutMs
        phaseTimeoutReason = reason
        handler.postDelayed(task, timeoutMs)
    }

    /** Platform errors terminate only the attempt that made the operation. */
    private inline fun guarded(token: Long, operation: String, block: () -> Unit) {
        if (!fence.accepts(token)) return
        try {
            block()
        } catch (_: SecurityException) {
            fail(token, "Bluetooth permission unavailable during $operation. Grant permission and reconnect.")
        } catch (error: Exception) {
            fail(token, "$operation failed (${error.javaClass.simpleName}). Reconnect to retry.")
        }
    }

    private fun postGatt(token: Long, g: BluetoothGatt, expected: Stage? = null, operation: String, block: () -> Unit) {
        handler.post {
            if (fence.accepts(token) && gatt === g && (expected == null || stage == expected)) {
                guarded(token, operation, block)
            }
        }
    }

    @MainThread
    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice, name: String, requestedAddress: String) {
        disconnect()
        val token = fence.begin()
        connectedName = name
        enter(token, Stage.PAIRING, 120_000L, "Bluetooth pairing timed out. Reconnect to retry.")
        updateDiagnostics { copy(deviceName = name, deviceAddress = requestedAddress, bondState = "Unknown", connectionState = "Pairing / connecting", lastGattStatus = "—", mtu = 23, serviceDiscovery = "Not started", serviceFound = false, txProperties = "—", rxProperties = "—", writeMode = "—", localNotifications = "Not enabled", cccdStatus = "Not written", writeQueueDepth = 0, lastRxAt = "Never", lastRxHex = "—", lastTxAt = "Never", lastTxHex = "—", lastEvent = "Connect requested for $name") }
        guarded(token, "Bluetooth connection") {
            val address = device.address
            val bond = device.bondState
            updateDiagnostics { copy(deviceAddress = address, bondState = bondLabel(bond)) }
            if (bond == BluetoothDevice.BOND_BONDED) {
                openGatt(token, device)
            } else {
                onState("Pairing with $name — complete the Android Bluetooth pairing prompt")
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED ||
                            !fence.accepts(token) || stage != Stage.PAIRING || bondReceiver !== this) return
                        guarded(token, "Bluetooth pairing") {
                            val changed = if (Build.VERSION.SDK_INT >= 33) {
                                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                            } else {
                                @Suppress("DEPRECATION")
                                intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                            }
                            if (changed?.address != address) return@guarded
                            when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)) {
                                BluetoothDevice.BOND_BONDED -> if (device.bondState == BluetoothDevice.BOND_BONDED) openGatt(token, device)
                                BluetoothDevice.BOND_NONE -> {
                                    val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1)
                                    if (previous == BluetoothDevice.BOND_BONDING && device.bondState == BluetoothDevice.BOND_NONE) {
                                        updateDiagnostics { copy(bondState = "Not bonded") }
                                        fail(token, "Bluetooth pairing failed or was cancelled. Reconnect to retry.")
                                    }
                                }
                            }
                            Unit
                        }
                    }
                }
                bondReceiver = receiver
                val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                // Bluetooth broadcasts may originate from a privileged process;
                // accept only the current device and verify the actual bond state.
                if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                else context.registerReceiver(receiver, filter)
                when (device.bondState) {
                    BluetoothDevice.BOND_BONDED -> openGatt(token, device)
                    BluetoothDevice.BOND_BONDING -> Unit
                    else -> if (!device.createBond()) fail(token, "Android could not start Bluetooth pairing. Reconnect to retry.")
                }
                Unit
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openGatt(token: Long, device: BluetoothDevice) {
        if (!fence.accepts(token) || stage != Stage.PAIRING) return
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            fail(token, "Bluetooth bond is no longer available. Reconnect to retry.")
            return
        }
        unregisterBondReceiver()
        enter(token, Stage.CONNECTING, 30_000L, "Bluetooth connection timed out. Reconnect to retry.")
        onState("Connecting to $connectedName")
        updateDiagnostics { copy(connectionState = "Connecting", bondState = bondLabel(device.bondState), lastEvent = "Opening BLE GATT connection") }
        // Each attempt owns its callback. A very early callback is posted and
        // cannot run until connectGatt returns and gatt has been assigned.
        val opened = device.connectGatt(context, false, createCallback(token), BluetoothDevice.TRANSPORT_LE)
        if (opened == null) fail(token, "Android could not open the Bluetooth connection. Reconnect to retry.")
        else gatt = opened
    }

    private fun bondLabel(state: Int): String = when (state) {
        BluetoothDevice.BOND_BONDED -> "Bonded"
        BluetoothDevice.BOND_BONDING -> "Bonding"
        else -> "Not bonded"
    }

    private fun unregisterBondReceiver() {
        val receiver = bondReceiver ?: return
        bondReceiver = null
        runCatching { context.unregisterReceiver(receiver) }
    }

    @SuppressLint("MissingPermission")
    private fun closeSession(reason: String) {
        // Invalidate before releasing resources, including timeouts and queued
        // callbacks. A stale callback must never mutate a replacement link.
        fence.end()
        stage = null
        cancelPhaseTimeout()
        cancelWriteTimeout()
        unregisterBondReceiver()
        val previous = gatt
        gatt = null
        negotiatedMtu = 23
        pendingWrites.clear()
        writing = false
        writeCharacteristic = null
        updateDiagnostics { copy(connectionState = "Disconnected", localNotifications = "Disabled", cccdStatus = "Not written", writeQueueDepth = 0, lastEvent = reason) }
        runCatching { previous?.disconnect() }
        runCatching { previous?.close() }
    }

    @MainThread
    fun disconnect() { closeSession("Disconnect requested") }

    private fun fail(token: Long, reason: String) {
        if (!fence.accepts(token)) return
        closeSession(reason)
        onDisconnected(reason)
    }

    /** Ends a stalled protocol handshake without retrying or replaying commands. */
    @MainThread
    fun abort(reason: String) { fence.active?.let { fail(it, reason) } }

    /** Handler delays use uptime; recheck elapsed time before the native tick
     * after a device suspension, so it cannot advance a stalled write. */
    @MainThread
    fun checkDeadlines(elapsed: Long) {
        val token = fence.active ?: return
        if (phaseDeadlineElapsed > 0L && elapsed >= phaseDeadlineElapsed) {
            fail(token, phaseTimeoutReason)
            return
        }
        if (writing && writeDeadlineElapsed > 0L && elapsed >= writeDeadlineElapsed) {
            failWrite(token, "BLE write confirmation timed out.")
        }
    }

    /** Backpressure: do not dequeue a native frame when the transport queue is full. */
    @MainThread
    fun canQueueFrame(): Boolean = stage == Stage.READY && fence.active != null && pendingWrites.size < 64

    @MainThread
    fun sendFrame(frame: ByteArray): Boolean {
        val token = fence.active ?: return false
        if (stage != Stage.READY || frame.isEmpty()) return false
        if (frame.size > negotiatedMtu - 3 || pendingWrites.size >= 64) {
            failWrite(token, "BLE frame too large or queue full; reconnect required.")
            return false
        }
        pendingWrites.addLast(frame.copyOf())
        updateDiagnostics { copy(transmittedFramesQueued = transmittedFramesQueued + 1, transmittedBytes = transmittedBytes + frame.size, writeQueueDepth = pendingWrites.size, lastTxAt = nowLabel(), lastTxHex = hex(frame), lastEvent = "Protocol frame queued for BLE write") }
        writeNext(token)
        return fence.accepts(token)
    }

    private fun failWrite(token: Long, reason: String) {
        if (!fence.accepts(token)) return
        updateDiagnostics { copy(writeErrors = writeErrors + 1, lastEvent = reason) }
        // The radio may already have received a failed/timed-out write. Never
        // replay it or send subsequent commands on this uncertain link.
        fail(token, "$reason Transmission status may be unknown; reconnect to retry manually.")
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun writeNext(token: Long) {
        if (!fence.accepts(token) || stage != Stage.READY || writing || pendingWrites.isEmpty()) return
        val activeGatt = gatt ?: return failWrite(token, "BLE connection missing.")
        val characteristic = writeCharacteristic ?: return failWrite(token, "BLE write characteristic missing.")
        val frame = pendingWrites.first()
        writing = true
        try {
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                activeGatt.writeCharacteristic(characteristic, frame, selectedWriteType) == BluetoothGatt.GATT_SUCCESS
            } else {
                characteristic.writeType = selectedWriteType
                characteristic.value = frame
                activeGatt.writeCharacteristic(characteristic)
            }
            if (!accepted) {
                failWrite(token, "BLE write could not be queued.")
                return
            }
            val task = Runnable {
                if (fence.accepts(token) && writing) failWrite(token, "BLE write confirmation timed out.")
            }
            writeTimeout = task
            writeDeadlineElapsed = SystemClock.elapsedRealtime() + 6_000L
            // The native companion command timeout is eight seconds. End a
            // stalled transport write before following commands can be sent.
            handler.postDelayed(task, 6_000L)
        } catch (_: SecurityException) {
            failWrite(token, "Bluetooth permission unavailable during write.")
        } catch (error: Exception) {
            failWrite(token, "BLE write failed (${error.javaClass.simpleName}).")
        }
    }

    private fun recordRx(bytes: ByteArray) {
        updateDiagnostics { copy(receivedFrames = receivedFrames + 1, receivedBytes = receivedBytes + bytes.size, lastRxAt = nowLabel(), lastRxHex = hex(bytes), lastEvent = "Received ${bytes.size}-byte NUS notification") }
        onFrame(bytes)
    }

    @SuppressLint("MissingPermission")
    private fun discover(token: Long, g: BluetoothGatt) {
        enter(token, Stage.DISCOVERY, 15_000L, "MeshCore service discovery timed out. Reconnect to retry.")
        onState("BLE MTU $negotiatedMtu; discovering MeshCore services")
        if (!g.discoverServices()) fail(token, "Could not start MeshCore service discovery. Reconnect to retry.")
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun createCallback(token: Long) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            postGatt(token, g, operation = "GATT connection") {
                updateDiagnostics { copy(lastGattStatus = "connection callback status=$status", lastEvent = "GATT connection callback: status=$status, state=$newState") }
                if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    fail(token, if (status == BluetoothGatt.GATT_SUCCESS) "Radio disconnected; reconnect when ready." else "GATT connection error ($status); reconnect to retry.")
                } else if (newState == BluetoothProfile.STATE_CONNECTED && stage == Stage.CONNECTING) {
                    updateDiagnostics { copy(connectionState = "Connected", lastEvent = "GATT connected; requesting MTU 512") }
                    onState("Connected; negotiating BLE MTU")
                    enter(token, Stage.MTU, 12_000L, "BLE MTU negotiation timed out. Reconnect to retry.")
                    if (!g.requestMtu(512)) {
                        updateDiagnostics { copy(mtu = negotiatedMtu, lastEvent = "MTU request not accepted; using default MTU $negotiatedMtu") }
                        discover(token, g)
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            postGatt(token, g, Stage.MTU, "MTU negotiation") {
                if (status == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = mtu
                updateDiagnostics { copy(mtu = negotiatedMtu, lastGattStatus = "MTU callback status=$status", lastEvent = "MTU negotiated: $negotiatedMtu (status=$status)") }
                discover(token, g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            postGatt(token, g, Stage.DISCOVERY, "MeshCore service discovery") {
                updateDiagnostics { copy(lastGattStatus = "service discovery status=$status", serviceDiscovery = if (status == BluetoothGatt.GATT_SUCCESS) "Completed" else "Failed ($status)", lastEvent = "GATT service discovery completed: status=$status") }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail(token, "Could not discover radio services ($status). Reconnect to retry.")
                    return@postGatt
                }
                val service = g.getService(serviceUuid)
                val tx = service?.getCharacteristic(txUuid)
                val rx = service?.getCharacteristic(rxUuid)
                if (service == null || tx == null || rx == null) {
                    fail(token, "Device does not expose the MeshCore Nordic UART service.")
                    return@postGatt
                }
                val canNotify = (tx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                val canWrite = (rx.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0
                if (!canNotify || !canWrite) {
                    updateDiagnostics { copy(txProperties = propertyNames(tx.properties), rxProperties = propertyNames(rx.properties)) }
                    fail(token, "MeshCore UART characteristics have unexpected properties.")
                    return@postGatt
                }
                writeCharacteristic = rx
                selectedWriteType = if ((rx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                val writeModeName = if (selectedWriteType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) "WRITE (with response)" else "WRITE_NO_RESPONSE"
                updateDiagnostics { copy(serviceFound = true, txProperties = propertyNames(tx.properties), rxProperties = propertyNames(rx.properties), writeMode = writeModeName, lastEvent = "MeshCore NUS service and TX/RX characteristics found; using $writeModeName") }
                val localNotifyEnabled = g.setCharacteristicNotification(tx, true)
                updateDiagnostics { copy(localNotifications = if (localNotifyEnabled) "Enabled locally" else "Failed locally") }
                if (!localNotifyEnabled) {
                    fail(token, "Could not enable MeshCore notifications. Reconnect to retry.")
                    return@postGatt
                }
                val cccd = tx.getDescriptor(cccdUuid)
                if (cccd == null) {
                    fail(token, "MeshCore notification descriptor is missing.")
                    return@postGatt
                }
                enter(token, Stage.SUBSCRIBING, 12_000L, "MeshCore notification subscription timed out. Reconnect to retry.")
                onState("Subscribing to MeshCore notifications")
                val queued = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
                } else {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    g.writeDescriptor(cccd)
                }
                updateDiagnostics { copy(cccdStatus = if (queued) "Write queued" else "Queue failed", lastEvent = "CCCD descriptor write queued=$queued") }
                if (!queued) fail(token, "Could not subscribe to MeshCore notifications. Reconnect to retry.")
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid != cccdUuid) return
            postGatt(token, g, Stage.SUBSCRIBING, "MeshCore notification subscription") {
                updateDiagnostics { copy(cccdStatus = if (status == BluetoothGatt.GATT_SUCCESS) "Enabled (write confirmed)" else "Failed ($status)", lastGattStatus = "CCCD write status=$status", lastEvent = "CCCD notification subscription status=$status") }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail(token, "MeshCore notification subscription failed ($status). Reconnect to retry.")
                    return@postGatt
                }
                cancelPhaseTimeout()
                stage = Stage.READY
                onState("MeshCore companion link ready")
                onReady(connectedName)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid != txUuid) return
            // The older callback uses a mutable characteristic; copy before posting.
            val payload = characteristic.value?.copyOf() ?: return
            postGatt(token, g, Stage.READY, "MeshCore notification") { recordRx(payload) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid != txUuid) return
            val payload = value.copyOf()
            postGatt(token, g, Stage.READY, "MeshCore notification") { recordRx(payload) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (characteristic.uuid != rxUuid) return
            postGatt(token, g, Stage.READY, "MeshCore write callback") {
                if (!writing || pendingWrites.isEmpty()) return@postGatt
                cancelWriteTimeout()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    updateDiagnostics { copy(lastGattStatus = "characteristic write status=$status") }
                    failWrite(token, "MeshCore frame write failed ($status).")
                    return@postGatt
                }
                pendingWrites.removeFirst()
                writing = false
                updateDiagnostics { copy(transmittedFramesCompleted = transmittedFramesCompleted + 1, writeQueueDepth = pendingWrites.size, lastGattStatus = "characteristic write status=$status", lastEvent = "BLE characteristic write callback: status=$status") }
                writeNext(token)
            }
        }
    }
}
