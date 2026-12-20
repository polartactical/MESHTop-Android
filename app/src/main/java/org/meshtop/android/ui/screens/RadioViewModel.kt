package org.meshtop.android.ui.screens

import android.app.Application
import android.bluetooth.BluetoothManager
import android.os.SystemClock
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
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
    val status: Int, val hops: Int, val heardByCount: Int = 0,
    val attemptId: Long = 0, val attemptLink: Long = 0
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
    val radioSession: Long = 0L,
    val receptionSequence: Long = 0L
)
/** Radio command result only. It is not an over-the-air delivery receipt. */
enum class AdvertSendState {
    IDLE, PENDING, ACCEPTED, REJECTED, TIMEOUT, DISCONNECTED, UNEXPECTED
}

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
    val advertState: AdvertSendState = AdvertSendState.IDLE,
    val advertFlood: Boolean = false,
    val advertErrorCode: Int = -1,
)

private sealed interface HistoryCommand {
    data class Load(val key: String, val generation: Long) : HistoryCommand
    data class Save(val key: String, val conversations: List<RadioConversation>) : HistoryCommand
}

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
    private val initialHistory = runCatching { historyStore.loadLast() }.getOrDefault(emptyList())
    private val _snapshot = MutableStateFlow(RadioSnapshot(conversations = initialHistory))
    private val _snapshotParseError = MutableStateFlow("None")
    val snapshotParseError: StateFlow<String> = _snapshotParseError.asStateFlow()
    private val _snapshotRaw = MutableStateFlow("")
    val snapshotRaw: StateFlow<String> = _snapshotRaw.asStateFlow()
    private val _protocolEvents = MutableStateFlow<List<String>>(emptyList())
    val protocolEvents: StateFlow<List<String>> = _protocolEvents.asStateFlow()
    private val _bleDiagnostics = MutableStateFlow(BleDiagnostics())
    val bleDiagnostics: StateFlow<BleDiagnostics> = _bleDiagnostics.asStateFlow()
    val snapshot: StateFlow<RadioSnapshot> = _snapshot.asStateFlow()
    // Composer-only state, accessed from the UI thread. Drafts never enter the native or SQLite history.
    private val drafts = ConversationDraftBook()
    internal fun readDraft(key: DraftKey): String = drafts.read(key)
    internal fun writeDraft(key: DraftKey, text: String) = drafts.write(key, text)
    private val _retriedAttempts = MutableStateFlow<Set<Long>>(emptySet())
    internal val retriedAttempts = _retriedAttempts.asStateFlow()
    private var retryLink = 0L
    // This in-memory accumulator runs on the serialized snapshot path, even off the FEED tab.
    private val trafficArchive = TrafficArchive(app.applicationContext, viewModelScope)
    internal val savedTraffic = trafficArchive.state
    private val trafficRecorder = TrafficRecorder(onReceptions = trafficArchive::record)
    private val _trafficHistory = MutableStateFlow(TrafficHistory())
    val trafficHistory: StateFlow<TrafficHistory> = _trafficHistory.asStateFlow()
    private val _trafficExportStatus = MutableStateFlow("")
    val trafficExportStatus: StateFlow<String> = _trafficExportStatus.asStateFlow()
    private var pendingTrafficCsv: String? = null
    private var pendingSavedTraffic: SavedTrafficWindow? = null
    private val nodeStore = NodeArchiveStore(app.applicationContext)
    private val nodeStoreMutex = Mutex()
    private val _nodeArchive = MutableStateFlow(NodeArchiveState())
    val nodeArchive: StateFlow<NodeArchiveState> = _nodeArchive.asStateFlow()
    // Only re-save an observation when its actual data changes, not on each 40 ms pump.
    private var lastNodeObservations = emptyMap<String, LocatedNodeRecord>()
    private var lastSignalObservations = emptySet<NodeSignalSample>()
    // All native session/publication state is serialized by nativeLock.
    private var pumpJob: Job? = null
    private var linkReady = false
    private var lastNativeRxElapsed = 0L
    private var lastAddress: String? = null
    private var lastName = ""
    private val _pumpStatus = MutableStateFlow("Waiting for radio")
    val pumpStatus: StateFlow<String> = _pumpStatus.asStateFlow()
    private val _historyStatus = MutableStateFlow("Local history ready")
    val historyStatus: StateFlow<String> = _historyStatus.asStateFlow()

    // Keep cached transcripts separate from UI snapshots. SQLite work never
    // runs under nativeLock or on the 40 ms polling loop.
    private val historyCommands = Channel<HistoryCommand>(32)
    private var historyKey = ""
    private var historyGeneration = 0L
    private var historyLoaded = false
    private var historyLoadRequested = false
    private var historyCache = initialHistory
    private var lastQueuedHistory: List<RadioConversation>? = null
    private var lastSnapshotJson: String? = null
    private var lastParsedLive: RadioSnapshot? = null
    private var lastMergedLive: RadioSnapshot? = null
    private var lastMergedHistory: List<RadioConversation>? = null
    @Volatile private var nativeClosed = false

    private val ble = MeshCoreBleClient(
        context = app.applicationContext,
        onState = { _transportState.value = it },
        onReady = { name ->
            synchronized(nativeLock) {
                if (!nativeClosed) {
                    linkReady = true
                    lastNativeRxElapsed = SystemClock.elapsedRealtime()
                    NativeMeshCore.nativeConnected(nativeHandle, name)
                    publishSnapshotLocked(readLiveSnapshotLocked())
                }
            }
            // Launch on the ViewModel's dispatcher; restart if a previous pump ended.
            viewModelScope.launch { if (!nativeClosed) startProtocolPump() }
        },
        onFrame = { bytes ->
            synchronized(nativeLock) {
                if (!nativeClosed && linkReady) {
                    NativeMeshCore.nativeOnFrame(nativeHandle, bytes)
                    lastNativeRxElapsed = SystemClock.elapsedRealtime()
                }
            }
        },
        onDiagnostics = { diagnostics -> _bleDiagnostics.value = diagnostics },
        onDisconnected = { reason ->
            synchronized(nativeLock) {
                if (!nativeClosed) {
                    linkReady = false
                    NativeMeshCore.nativeDisconnected(nativeHandle)
                    publishSnapshotLocked(readLiveSnapshotLocked())
                }
            }
            _transportState.value = reason
        },
    )

    init {
        // Serialized, bounded history work. Failures cannot stop radio processing.
        viewModelScope.launch(Dispatchers.IO) {
            for (command in historyCommands) {
                when (command) {
                    is HistoryCommand.Load -> {
                        val loaded = runCatching { synchronized(historyStore) { historyStore.load(command.key) } }
                        synchronized(nativeLock) {
                            if (!nativeClosed && command.generation == historyGeneration && command.key == historyKey) {
                                loaded.onSuccess { saved ->
                                    historyCache = mergeConversationHistory(saved, historyCache)
                                    _historyStatus.value = "Local history loaded"
                                }.onFailure {
                                    _historyStatus.value = "History load failed: ${it.javaClass.simpleName}"
                                }
                                // Live updates still work even when reading disk failed.
                                historyLoaded = true
                                lastQueuedHistory = null
                            }
                        }
                    }
                    is HistoryCommand.Save -> {
                        try {
                            synchronized(historyStore) { historyStore.save(command.key, command.conversations) }
                            _historyStatus.value = "Local history saved"
                        } catch (error: Exception) {
                            _historyStatus.value = "History save failed: ${error.javaClass.simpleName}"
                            delay(2_000)
                            synchronized(nativeLock) {
                                if (command.key == historyKey) lastQueuedHistory = null
                            }
                        }
                    }
                }
            }
        }
        startProtocolPump()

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

    /** Capture the selected window before opening Android's save-file picker.
     * Keeping the CSV in the ViewModel survives a configuration change without a large saved-state Bundle. */
    fun stageTrafficExport(csv: String) {
        pendingTrafficCsv = csv
        pendingSavedTraffic = null
        _trafficExportStatus.value = ""
    }

    internal fun stageSavedTrafficExport(window: SavedTrafficWindow) {
        pendingSavedTraffic = window
        pendingTrafficCsv = null
        _trafficExportStatus.value = ""
    }

    internal fun querySavedTraffic(period: SavedTrafficPeriod) = trafficArchive.query(period)
    internal fun setTrafficRetention(days: Int) = trafficArchive.setRetention(days)
    internal fun clearSavedTraffic() = trafficArchive.clear()

    fun finishTrafficExport(uri: Uri?) {
        val csv = pendingTrafficCsv
        val saved = pendingSavedTraffic
        pendingTrafficCsv = null
        pendingSavedTraffic = null
        if (uri == null) {
            _trafficExportStatus.value = "Export canceled"
            return
        }
        if (csv == null && saved == null) {
            _trafficExportStatus.value = "Export expired. Select Export CSV again."
            return
        }
        _trafficExportStatus.value = "Saving CSV…"
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                        ?: error("Could not open document")
                    output.bufferedWriter(Charsets.UTF_8).use { writer ->
                        if (saved != null) writeSavedTrafficCsv(writer, saved)
                        else writer.write(requireNotNull(csv))
                    }
                }
                _trafficExportStatus.value = "CSV saved"
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                _trafficExportStatus.value = "Could not save CSV: ${ex.javaClass.simpleName}"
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
        lastAddress = address
        lastName = name
        synchronized(nativeLock) {
            if (nativeClosed) return
            // Stop the old protocol session BEFORE opening a replacement GATT.
            linkReady = false
            NativeMeshCore.nativeDisconnected(nativeHandle)
            publishSnapshotLocked(readLiveSnapshotLocked())
        }
        ble.connect(device, name)
        startProtocolPump()
    }

    fun reconnect() {
        val address = lastAddress ?: return
        connect(address, lastName)
    }

    fun disconnect() {
        synchronized(nativeLock) {
            if (nativeClosed) return
            linkReady = false
            NativeMeshCore.nativeDisconnected(nativeHandle)
            publishSnapshotLocked(readLiveSnapshotLocked())
        }
        ble.disconnect()
        _transportState.value = "Radio disconnected"
    }

    // A saved direct conversation may not yet exist in a fresh native session.
    // Only reopen it against a unique full contact key reported by this radio.
    private fun ensureDirectConversationLocked(conversationId: String): Boolean {
        if (!conversationId.startsWith("d:")) return true
        val prefix = conversationId.removePrefix("d:")
        if (prefix.length != 12) return false
        val matches = _snapshot.value.contacts.filter { it.key.startsWith(prefix, ignoreCase = true) }
        val contact = matches.singleOrNull() ?: return false
        return NativeMeshCore.nativeOpenDm(nativeHandle, contact.key) == conversationId
    }

    /** Queues a single manual self advert using the radio's current settings. */
    fun sendAdvert(flood: Boolean, expectedLink: Long, expectedSelfKey: String): Boolean = synchronized(nativeLock) {
        if (nativeClosed || !linkReady) return@synchronized false
        val live = readLiveSnapshotLocked()
        if (live.stateName != "Connected" || live.radioSession != expectedLink ||
            live.selfKey != expectedSelfKey || live.advertState == AdvertSendState.PENDING) return@synchronized false
        val queued = NativeMeshCore.nativeSendAdvert(nativeHandle, flood)
        publishSnapshotLocked(readLiveSnapshotLocked())
        queued
    }

    fun sendText(conversationId: String, text: String): Boolean = synchronized(nativeLock) {
        sendTextLocked(conversationId, text)
    }

    internal fun sendDraft(key: DraftKey, text: String): Boolean = synchronized(nativeLock) {
        if (nativeClosed || !linkReady) return@synchronized false
        val live = readLiveSnapshotLocked()
        if (live.stateName != "Connected" || live.radioSession != key.link ||
            live.selfKey.ifBlank { live.deviceName } != key.radioIdentity) return@synchronized false
        val destination = live.conversations.firstOrNull { it.id == key.conversationId }
        if (destination != null) {
            if (destination.title != key.title) return@synchronized false
        } else {
            // A cached DM may not yet exist in the new native transcript. Keep the
            // existing reopen behavior only when a unique current contact matches.
            val prefix = key.conversationId.takeIf { it.startsWith("d:") }?.removePrefix("d:")
                ?: return@synchronized false
            if (prefix.length != 12) return@synchronized false
            val contact = live.contacts.singleOrNull { it.key.startsWith(prefix, ignoreCase = true) }
                ?: return@synchronized false
            if (contact.type != 1 || contact.name != key.title) return@synchronized false
        }
        sendTextLocked(key.conversationId, text)
    }

    // Called only under nativeLock. Validate the exact trimmed payload before JNI.
    private fun sendTextLocked(conversationId: String, text: String): Boolean {
        val payload = text.trim()
        if (nativeClosed || !linkReady || _snapshot.value.stateName != "Connected" ||
            !validateComposer(payload).canSend) return false
        if (conversationId.startsWith("c:")) {
            val slot = conversationId.removePrefix("c:").toIntOrNull() ?: return false
            if (_snapshot.value.channels.none { it.index == slot }) return false
        } else if (!conversationId.startsWith("d:") || !ensureDirectConversationLocked(conversationId)) return false
        val accepted = NativeMeshCore.nativeSendText(nativeHandle, conversationId, payload)
        publishSnapshotLocked(readLiveSnapshotLocked())
        return accepted
    }

    /** A deliberate new transmission, never an automatic retry or mutation of the original row. */
    internal fun retryMessage(conversationId: String, attemptId: Long, expectedLink: Long): Boolean = synchronized(nativeLock) {
        if (nativeClosed || !linkReady || _snapshot.value.stateName != "Connected") return@synchronized false
        // Do not trust cached/merged history or a stale dialog: recheck an exact native attempt.
        val live = readLiveSnapshotLocked()
        if (live.stateName != "Connected" || live.radioSession != expectedLink) return@synchronized false
        val message = live.conversations.firstOrNull { it.id == conversationId }
            ?.messages?.singleOrNull { it.attemptId == attemptId } ?: return@synchronized false
        if (!canRetryMessage(message, live.radioSession, true, _retriedAttempts.value)) return@synchronized false
        val accepted = sendTextLocked(conversationId, message.text)
        if (accepted) _retriedAttempts.value = _retriedAttempts.value + attemptId
        accepted
    }

    fun openDirectMessage(contactKey: String): String = synchronized(nativeLock) {
        if (nativeClosed || !linkReady || _snapshot.value.stateName != "Connected") return@synchronized ""
        NativeMeshCore.nativeOpenDm(nativeHandle, contactKey).also { id ->
            if (id.isNotBlank()) {
                NativeMeshCore.nativeMarkRead(nativeHandle, id)
                historyCache = historyCache.map { if (it.id == id) it.copy(unread = 0) else it }
                publishSnapshotLocked(readLiveSnapshotLocked())
            }
        }
    }

    fun markRead(conversationId: String) = synchronized(nativeLock) {
        if (!nativeClosed) {
            if (linkReady && _snapshot.value.stateName == "Connected") {
                ensureDirectConversationLocked(conversationId)
                NativeMeshCore.nativeMarkRead(nativeHandle, conversationId)
            }
            historyCache = historyCache.map { if (it.id == conversationId) it.copy(unread = 0) else it }
            publishSnapshotLocked(readLiveSnapshotLocked())
        }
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
        if (pumpJob?.isActive == true || nativeClosed) return
        pumpJob = viewModelScope.launch {
            var lastTick = 0L
            var lastHealth = 0L
            var failures = 0
            while (isActive) {
                try {
                    val elapsed = SystemClock.elapsedRealtime()
                    synchronized(nativeLock) {
                        if (nativeClosed) return@launch
                        if (linkReady) {
                            if (elapsed - lastTick >= 500) {
                                NativeMeshCore.nativeTick(nativeHandle)
                                lastTick = elapsed
                            }
                            for (i in 0 until 16) {
                                val frame = NativeMeshCore.nativePollOutgoing(nativeHandle) ?: break
                                ble.sendFrame(frame)
                            }
                        }
                        // Always publish, even if the identity is empty, a parse
                        // fails, or local chat history is unavailable.
                        publishSnapshotLocked(readLiveSnapshotLocked())
                        val drainedEvents = NativeMeshCore.nativeDrainEvents(nativeHandle)
                            .lineSequence().filter { it.isNotBlank() }.toList()
                        if (drainedEvents.isNotEmpty()) {
                            _protocolEvents.value = (_protocolEvents.value + drainedEvents).takeLast(120)
                        }
                        if (elapsed - lastHealth >= 1000 || failures > 0) {
                            val quietSeconds = (elapsed - lastNativeRxElapsed).coerceAtLeast(0L) / 1000
                            _pumpStatus.value = when {
                                !linkReady -> "Running — waiting for BLE notification subscription"
                                quietSeconds >= 90 -> "Running — no radio response for ${quietSeconds}s; reconnect recommended"
                                else -> "Running — last native RX ${quietSeconds}s ago"
                            }
                            lastHealth = elapsed
                        }
                        failures = 0
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failures++
                    _pumpStatus.value = "Protocol pump recovering (${error.javaClass.simpleName}; failure $failures)"
                }
                val connected = synchronized(nativeLock) { linkReady }
                delay(if (failures > 0 || !connected) 250 else 40)
            }
        }
    }

    // Called while nativeLock is held. This is in-memory-only: disk requests
    // are queued, then live radio state is published independently of them.
    private fun publishSnapshotLocked(live: RadioSnapshot) {
        if (live.stateName == "Parse error") {
            _snapshot.value = _snapshot.value.copy(stateName = live.stateName, status = live.status)
            lastMergedLive = null
            return
        }
        if (live.radioSession != retryLink) {
            retryLink = live.radioSession
            _retriedAttempts.value = emptySet()
        }
        trafficRecorder.observe(live.radioSession, linkReady, System.currentTimeMillis(), live.heardPackets)
            ?.let { _trafficHistory.value = it }
        val key = listOf(live.selfName, live.deviceName)
            .filter { it.isNotBlank() }.joinToString("|")
        if (live.stateName == "Connected" && key.isNotBlank()) {
            if (historyKey != key) {
                historyKey = key
                historyGeneration++
                historyLoaded = false
                historyLoadRequested = false
                historyCache = emptyList()
                lastQueuedHistory = null
            }
            if (!historyLoaded && !historyLoadRequested) {
                historyLoadRequested = historyCommands.trySend(HistoryCommand.Load(key, historyGeneration)).isSuccess
                if (historyLoadRequested) _historyStatus.value = "Loading local history"
            }
        }
        // Avoid re-merging an ever-growing transcript twenty-five times a
        // second when neither the raw snapshot nor loaded history changed.
        val merged = if (live === lastMergedLive && historyCache === lastMergedHistory) {
            historyCache
        } else {
            mergeConversationHistory(historyCache, live.conversations).also {
                historyCache = it
                lastMergedLive = live
                lastMergedHistory = it
                _snapshot.value = live.copy(conversations = it)
            }
        }
        if (live.stateName != "Syncing" && historyLoaded && key == historyKey && merged != lastQueuedHistory) {
            if (historyCommands.trySend(HistoryCommand.Save(key, merged)).isSuccess) {
                lastQueuedHistory = merged
            }
        }
    }

    private fun readLiveSnapshotLocked(): RadioSnapshot {
        val raw = NativeMeshCore.nativeSnapshot(nativeHandle)
        if (raw == lastSnapshotJson) lastParsedLive?.let { return it }
        return parseSnapshot(raw).also {
            lastSnapshotJson = raw
            lastParsedLive = it
        }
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
                            message.optInt("status"), message.optInt("hops", -1), message.optInt("heardByCount"),
                            message.optLong("attemptId"), message.optLong("attemptLink")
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
                    radioSession = item.optLong("radioSession"),
                    receptionSequence = item.optLong("receptionSequence")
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
            radioSession = root.optLong("radioSession"),
            advertState = AdvertSendState.entries.getOrNull(root.optInt("advertState")) ?: AdvertSendState.IDLE,
            advertFlood = root.optBoolean("advertFlood"),
            advertErrorCode = root.optInt("advertErrorCode", -1)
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
        historyCommands.close()
        trafficArchive.close()
        synchronized(historyStore) { historyStore.closeStore() }
        super.onCleared()
    }
}
