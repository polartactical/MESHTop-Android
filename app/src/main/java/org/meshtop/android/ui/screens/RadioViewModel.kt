package org.meshtop.android.ui.screens

import android.app.Application
import android.bluetooth.BluetoothManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.meshtop.android.ble.BleScanner
import org.meshtop.android.ble.BleDiagnostics
import org.meshtop.android.ble.MeshCoreBleClient
import org.meshtop.android.meshcore.NativeMeshCore

data class RadioContact(
    val key: String, val name: String, val type: Int, val favorite: Boolean,
    val pathLen: Int = -1, val lastAdvert: Long = 0, val hasLocation: Boolean = false,
    val latitude: Double = 0.0, val longitude: Double = 0.0
)
data class RadioMessage(
    val who: String, val text: String, val timestamp: Long, val mine: Boolean,
    val status: Int, val hops: Int, val heardByCount: Int = 0
)
data class RadioConversation(
    val id: String, val title: String, val isChannel: Boolean, val unread: Int,
    val messageCount: Int, val messages: List<RadioMessage> = emptyList()
)
 data class RadioChannel(val index: Int, val name: String, val kind: Int)
 data class HeardPacket(
    val receivedAt: Long, val type: Int, val flood: Boolean, val hops: List<String>, val snr: Double, val rssi: Int,
    val id: Long, val key: String, val name: String, val role: Int,
    val hasLocation: Boolean, val latitude: Double, val longitude: Double,
    val channel: String, val sender: String, val sourceHash: Int,
    val radioSession: Long = 0L
)
data class RadioSnapshot(
    val stateName: String = "Off",
    val status: String = "Radio off",
    val deviceName: String = "",
    val selfName: String = "",
    val firmware: String = "",
    val batteryMv: Int = -1,
    val contacts: List<RadioContact> = emptyList(),
    val channels: List<RadioChannel> = emptyList(),
    val conversations: List<RadioConversation> = emptyList(),
    val heardPackets: List<HeardPacket> = emptyList(),
    val contactRemovals: List<NodeRemoval> = emptyList(),
    val selfKey: String = "",
    val hasSelfLocation: Boolean = false,
    val selfLatitude: Double = 0.0,
    val selfLongitude: Double = 0.0,
    val radioSession: Long = 0L,
)

private data class ArchiveInput(
    val connected: Boolean,
    val contacts: List<RadioContact>,
    val packets: List<HeardPacket>,
    val removals: List<NodeRemoval>
)

class RadioViewModel(app: Application) : AndroidViewModel(app) {
    private val historyStore = ChatHistoryStore(app.applicationContext)
    private val scanner = BleScanner()
    val devices = scanner.devices.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val scanning = scanner.scanning.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val nativeLock = Any()
    private val nativeHandle = NativeMeshCore.nativeCreate()
    private val _transportState = MutableStateFlow("Radio disconnected")
    val transportState: StateFlow<String> = _transportState.asStateFlow()
    private val _snapshot = MutableStateFlow(RadioSnapshot(conversations = historyStore.loadLast()))
    private val _snapshotParseError = MutableStateFlow("None")
    val snapshotParseError: StateFlow<String> = _snapshotParseError.asStateFlow()
    private val _snapshotRaw = MutableStateFlow("")
    val snapshotRaw: StateFlow<String> = _snapshotRaw.asStateFlow()
    private val _protocolEvents = MutableStateFlow<List<String>>(emptyList())
    val protocolEvents: StateFlow<List<String>> = _protocolEvents.asStateFlow()
    private val _bleDiagnostics = MutableStateFlow(BleDiagnostics())
    val bleDiagnostics: StateFlow<BleDiagnostics> = _bleDiagnostics.asStateFlow()
    val snapshot: StateFlow<RadioSnapshot> = _snapshot.asStateFlow()
    private val nodeStore = NodeArchiveStore(app.applicationContext)
    private val nodeStoreMutex = Mutex()
    private val _nodeArchive = MutableStateFlow(NodeArchiveState())
    val nodeArchive: StateFlow<NodeArchiveState> = _nodeArchive.asStateFlow()
    // Only re-save an observation when its actual data changes, not on each 40 ms pump.
    private var lastNodeObservations = emptyMap<String, LocatedNodeRecord>()
    private var lastSignalObservations = emptySet<NodeSignalSample>()
    private var pumpStarted = false
    private var lastHistorySignature = ""
    private var historyLoadedForRadio = ""
    @Volatile private var nativeClosed = false

    private val ble = MeshCoreBleClient(
        context = app.applicationContext,
        onState = { _transportState.value = it },
        onReady = { name ->
            if (!nativeClosed) {
                synchronized(nativeLock) { if (!nativeClosed) NativeMeshCore.nativeConnected(nativeHandle, name) }
                startProtocolPump()
            }
        },
        onFrame = { bytes -> synchronized(nativeLock) { if (!nativeClosed) NativeMeshCore.nativeOnFrame(nativeHandle, bytes) } },
        onDiagnostics = { diagnostics -> _bleDiagnostics.value = diagnostics },
        onDisconnected = { reason ->
            synchronized(nativeLock) {
                if (!nativeClosed) {
                    NativeMeshCore.nativeDisconnected(nativeHandle)
                    _snapshot.value = parseSnapshot(NativeMeshCore.nativeSnapshot(nativeHandle))
                }
            }
            _transportState.value = reason
        },
    )

    init {
        viewModelScope.launch {
            nodeStoreMutex.withLock {
                try {
                    val saved = withContext(Dispatchers.IO) { nodeStore.load() }
                    _nodeArchive.value = saved
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _nodeArchive.value = NodeArchiveState(loading = false,
                        error = "Could not load saved nodes: ${error.javaClass.simpleName}")
                }
            }

            // Capture activity on all tabs, not just while the map is open.
            // A confirmed removal is processed even if the radio just disconnected.
            snapshot.map {
                ArchiveInput(it.stateName == "Connected", it.contacts, it.heardPackets, it.contactRemovals)
            }.distinctUntilChanged().collect {
                nodeStoreMutex.withLock {
                    val latest = snapshot.value
                    val state = _nodeArchive.value
                    val removals = latest.contactRemovals.filter { removal ->
                        removal.at > (state.forgottenAt[removal.key] ?: 0L)
                    }
                    val cutoffs = mergeRemovalCutoffs(state.forgottenAt, removals)
                    val removedKeys = removals.map { it.key }.toSet()
                    val observations = locatedNodesFromSnapshot(latest, cutoffs).associateBy { it.key }
                    val changed = observations.values.filter {
                        lastNodeObservations[it.key] != it || it.key in removedKeys
                    }
                    val signals = advertSignalSamples(latest.heardPackets)
                    val newSamples = if (latest.stateName == "Connected") {
                        signals.filter {
                            (it !in lastSignalObservations || it.key in removedKeys) &&
                                afterForget(it.key, it.receivedAt, cutoffs)
                        }
                    } else emptyList()
                    if (changed.isNotEmpty() || newSamples.isNotEmpty() || removals.isNotEmpty()) {
                        try {
                            val saved = withContext(Dispatchers.IO) {
                                nodeStore.record(changed, newSamples, removals)
                            }
                            _nodeArchive.value = saved
                            lastNodeObservations = observations
                            // The native feed survives reconnects. Do not recount the same
                            // receptions on reconnect or after a bulk clear.
                            if (latest.stateName == "Connected") lastSignalObservations = signals
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            _nodeArchive.value = _nodeArchive.value.copy(
                                error = "Could not update node archive: ${error.javaClass.simpleName}"
                            )
                        }
                    } else {
                        lastNodeObservations = observations
                        if (latest.stateName == "Connected") lastSignalObservations = signals
                    }
                }
            }
        }
    }

    fun clearStoredNodes() {
        viewModelScope.launch {
            nodeStoreMutex.withLock {
                _nodeArchive.value = _nodeArchive.value.copy(clearing = true, error = null)
                try {
                    val latest = snapshot.value
                    val currentObservations = locatedNodesFromSnapshot(latest, _nodeArchive.value.forgottenAt)
                        .associateBy { it.key }
                    val currentSignals = advertSignalSamples(latest.heardPackets)
                    val cleared = withContext(Dispatchers.IO) { nodeStore.clear() }
                    lastNodeObservations = currentObservations
                    lastSignalObservations = currentSignals
                    _nodeArchive.value = cleared
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _nodeArchive.value = _nodeArchive.value.copy(clearing = false,
                        error = "Could not clear stored nodes: ${error.javaClass.simpleName}")
                }
            }
        }
    }

    /** Forget a cached map node without issuing a radio contact command. */
    fun forgetStoredNode(publicKey: String) {
        val key = publicKey.trim().lowercase()
        if (key.isBlank()) return
        viewModelScope.launch {
            nodeStoreMutex.withLock {
                try {
                    val at = System.currentTimeMillis()
                    val saved = withContext(Dispatchers.IO) { nodeStore.forget(NodeRemoval(key, at)) }
                    _nodeArchive.value = saved
                    lastNodeObservations = lastNodeObservations - key
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _nodeArchive.value = _nodeArchive.value.copy(
                        error = "Could not forget node: ${error.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    fun startScan() { scanner.start() }
    fun stopScan() { scanner.stop() }

    fun connect(address: String, name: String) {
        scanner.stop()
        val manager = getApplication<Application>().getSystemService(BluetoothManager::class.java)
        val device = runCatching { manager?.adapter?.getRemoteDevice(address) }.getOrNull()
        if (device == null) {
            _transportState.value = "Could not resolve selected Bluetooth device"
            return
        }
        ble.connect(device, name)
    }

    fun disconnect() {
        ble.disconnect()
        synchronized(nativeLock) { NativeMeshCore.nativeDisconnected(nativeHandle) }
        _transportState.value = "Radio disconnected"
        synchronized(nativeLock) { _snapshot.value = parseSnapshot(NativeMeshCore.nativeSnapshot(nativeHandle)) }
    }

    fun sendText(conversationId: String, text: String): Boolean = synchronized(nativeLock) {
        if (nativeClosed || _snapshot.value.stateName != "Connected") return@synchronized false
        NativeMeshCore.nativeSendText(nativeHandle, conversationId, text)
    }

    fun openDirectMessage(contactKey: String): String = synchronized(nativeLock) {
        if (nativeClosed) return@synchronized ""
        NativeMeshCore.nativeOpenDm(nativeHandle, contactKey).also {
            if (it.isNotBlank()) _snapshot.value = parseSnapshot(NativeMeshCore.nativeSnapshot(nativeHandle))
        }
    }

    fun markRead(conversationId: String) = synchronized(nativeLock) {
        if (!nativeClosed) NativeMeshCore.nativeMarkRead(nativeHandle, conversationId)
    }

    fun setFavorite(contactKey: String, favorite: Boolean) = synchronized(nativeLock) {
        if (!nativeClosed && _snapshot.value.stateName == "Connected") NativeMeshCore.nativeSetFavorite(nativeHandle, contactKey, favorite)
    }

    fun removeContact(contactKey: String) = synchronized(nativeLock) {
        if (!nativeClosed && _snapshot.value.stateName == "Connected") NativeMeshCore.nativeRemoveContact(nativeHandle, contactKey)
    }

    fun resetPath(contactKey: String) = synchronized(nativeLock) {
        if (!nativeClosed && _snapshot.value.stateName == "Connected") NativeMeshCore.nativeResetPath(nativeHandle, contactKey)
    }

    fun shareContact(contactKey: String) = synchronized(nativeLock) {
        if (!nativeClosed && _snapshot.value.stateName == "Connected") NativeMeshCore.nativeShareContact(nativeHandle, contactKey)
    }

    fun traceRoute(contactKey: String): Boolean = synchronized(nativeLock) {
        !nativeClosed && _snapshot.value.stateName == "Connected" && NativeMeshCore.nativeTraceRoute(nativeHandle, contactKey)
    }

    private fun startProtocolPump() {
        if (pumpStarted) return
        pumpStarted = true
        viewModelScope.launch {
            var lastTick = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                synchronized(nativeLock) {
                    if (nativeClosed) return@launch
                    if (now - lastTick >= 500) {
                        NativeMeshCore.nativeTick(nativeHandle)
                        lastTick = now
                    }
                    for (i in 0 until 16) {
                        val frame = NativeMeshCore.nativePollOutgoing(nativeHandle) ?: break
                        ble.sendFrame(frame)
                    }
                    val liveSnapshot = parseSnapshot(NativeMeshCore.nativeSnapshot(nativeHandle))
                    val radioKey = listOf(liveSnapshot.selfName, liveSnapshot.deviceName)
                        .filter { it.isNotBlank() }.joinToString("|")
                    if (radioKey.isNotBlank()) {
                        if (historyLoadedForRadio != radioKey) {
                            val saved = historyStore.load(radioKey)
                            _snapshot.value = mergeHistory(liveSnapshot, saved)
                            historyLoadedForRadio = radioKey
                        } else {
                            _snapshot.value = mergeHistory(liveSnapshot, _snapshot.value.conversations)
                        }
                        val current = _snapshot.value
                        val signature = buildString {
                            append(radioKey)
                            current.conversations.forEach { conversation ->
                                append('|').append(conversation.id).append(':').append(conversation.messages.size)
                                conversation.messages.forEach { message ->
                                    append(';').append(message.timestamp).append('/').append(message.who)
                                        .append('/').append(message.text).append('/').append(message.status)
                                }
                            }
                        }
                        if (signature != lastHistorySignature) {
                            historyStore.save(radioKey, current.conversations)
                            lastHistorySignature = signature
                        }
                    } else if (liveSnapshot.conversations.isNotEmpty()) {
                        _snapshot.value = liveSnapshot
                    }
                    val drainedEvents = NativeMeshCore.nativeDrainEvents(nativeHandle)
                        .lineSequence().filter { it.isNotBlank() }.toList()
                    if (drainedEvents.isNotEmpty()) {
                        _protocolEvents.value = (_protocolEvents.value + drainedEvents).takeLast(120)
                    }
                }
                delay(40)
            }
        }
    }

    private fun mergeHistory(live: RadioSnapshot, saved: List<RadioConversation>): RadioSnapshot {
        if (saved.isEmpty()) return live
        val savedById = saved.associateBy { it.id }
        val liveById = live.conversations.associateBy { it.id }
        val ids = (savedById.keys + liveById.keys).toList()
        val merged = ids.map { id ->
            val current = liveById[id]
            val previous = savedById[id]
            if (current == null) {
                previous!!
            } else if (previous == null) {
                current
            } else {
                val messages = (previous.messages + current.messages)
                    .distinctBy { listOf(it.timestamp.toString(), it.who, it.text) }
                    .sortedBy { it.timestamp }
                current.copy(
                    unread = current.unread,
                    messageCount = maxOf(current.messageCount, messages.size),
                    messages = messages
                )
            }
        }.sortedWith(compareByDescending<RadioConversation> { it.isChannel }.thenBy { it.id })
        return live.copy(conversations = merged)
    }

    private fun parseSnapshot(raw: String): RadioSnapshot = runCatching {
        val root = JSONObject(raw)
        val contactsJson = root.optJSONArray("contacts")
        val contacts = buildList {
            if (contactsJson != null) for (i in 0 until contactsJson.length()) {
                val item = contactsJson.getJSONObject(i)
                add(RadioContact(
                    item.optString("key"), item.optString("name"), item.optInt("type"), item.optBoolean("favorite"),
                    item.optInt("pathLen", -1), item.optLong("lastAdvert"), item.optBoolean("hasLocation"),
                    item.optDouble("lat"), item.optDouble("lon")
                ))
            }
        }
        val channelsJson = root.optJSONArray("channels")
        val channels = buildList {
            if (channelsJson != null) for (i in 0 until channelsJson.length()) {
                val item = channelsJson.getJSONObject(i)
                add(RadioChannel(item.optInt("index"), item.optString("name"), item.optInt("kind")))
            }
        }
        val convsJson = root.optJSONArray("conversations")
        val convs = buildList {
            if (convsJson != null) for (i in 0 until convsJson.length()) {
                val item = convsJson.getJSONObject(i)
                val messagesJson = item.optJSONArray("messages")
                val messages = buildList {
                    if (messagesJson != null) for (j in 0 until messagesJson.length()) {
                        val message = messagesJson.getJSONObject(j)
                        add(RadioMessage(
                            message.optString("who"), message.optString("text"),
                            message.optLong("timestamp"), message.optBoolean("mine"),
                            message.optInt("status"), message.optInt("hops", -1), message.optInt("heardByCount")
                        ))
                    }
                }
                add(RadioConversation(
                    item.optString("id"), item.optString("title"), item.optBoolean("channel"),
                    item.optInt("unread"), item.optInt("messageCount"), messages
                ))
            }
        }
        val heardJson = root.optJSONArray("heardPackets")
        val heardPackets = buildList {
            if (heardJson != null) for (i in 0 until heardJson.length()) {
                val item = heardJson.getJSONObject(i)
                val hopJson = item.optJSONArray("hops")
                val hops = buildList {
                    if (hopJson != null) for (j in 0 until hopJson.length()) add(hopJson.optString(j))
                }
                add(HeardPacket(
                    receivedAt = item.optLong("receivedAt"), type = item.optInt("type"), flood = item.optBoolean("flood"), hops = hops,
                    snr = item.optDouble("snr"), rssi = item.optInt("rssi"), id = item.optLong("id"),
                    key = item.optString("key"), name = item.optString("name"), role = item.optInt("role"),
                    hasLocation = item.optBoolean("hasLocation"), latitude = item.optDouble("lat"),
                    longitude = item.optDouble("lon"), channel = item.optString("channel"),
                    sender = item.optString("sender"), sourceHash = item.optInt("srcHash", -1),
                    radioSession = item.optLong("radioSession")
                ))
            }
        }
        val removedJson = root.optJSONArray("contactRemovals")
        val contactRemovals = buildList {
            if (removedJson != null) for (i in 0 until removedJson.length()) {
                val item = removedJson.getJSONObject(i)
                val key = item.optString("key").trim().lowercase()
                val at = item.optLong("at")
                if (key.isNotBlank() && at > 0L) add(NodeRemoval(key, at))
            }
        }
        RadioSnapshot(
            stateName = root.optString("stateName", "Off"),
            status = root.optString("status", "Radio off"),
            deviceName = root.optString("deviceName"),
            selfName = root.optString("selfName"),
            firmware = root.optString("firmware"),
            batteryMv = root.optInt("batteryMv", -1),
            contacts = contacts,
            channels = channels,
            conversations = convs,
            heardPackets = heardPackets,
            contactRemovals = contactRemovals,
            selfKey = root.optString("selfKey"),
            hasSelfLocation = root.optBoolean("hasSelfLocation"),
            selfLatitude = root.optDouble("selfLatitude", 0.0),
            selfLongitude = root.optDouble("selfLongitude", 0.0),
            radioSession = root.optLong("radioSession")
        )
    }.onSuccess {
        _snapshotParseError.value = "None"
        _snapshotRaw.value = raw.take(1200)
    }.onFailure { error ->
        _snapshotParseError.value = "${error.javaClass.simpleName}: ${error.message ?: "No detail"}"
        _snapshotRaw.value = raw.take(1200)
    }.getOrElse {
        RadioSnapshot(stateName = "Parse error", status = "Snapshot JSON parsing failed")
    }

    override fun onCleared() {
        scanner.stop()
        ble.disconnect()
        synchronized(nativeLock) {
            if (!nativeClosed) {
                nativeClosed = true
                NativeMeshCore.nativeDisconnected(nativeHandle)
                NativeMeshCore.nativeDestroy(nativeHandle)
            }
        }
        historyStore.closeStore()
        super.onCleared()
    }
}
