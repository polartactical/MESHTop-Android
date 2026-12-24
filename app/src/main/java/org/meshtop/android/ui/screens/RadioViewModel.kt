package org.meshtop.android.ui.screens

import android.app.Application
import android.content.Context
import java.security.SecureRandom
import android.bluetooth.BluetoothManager
import android.os.SystemClock
import android.util.Log
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.util.UUID
import org.meshtop.android.ble.BleScanner
import org.meshtop.android.ble.BleDiagnostics
import org.meshtop.android.ble.MeshCoreBleClient
import org.meshtop.android.ble.companionHandshakeStalled
import org.meshtop.android.ble.protocolPumpDelayMs
import org.meshtop.android.meshcore.NativeMeshCore

data class RadioContact(
    val key: String, val name: String, val type: Int, val favorite: Boolean,
    val pathLen: Int = -1, val lastAdvert: Long = 0, val hasLocation: Boolean = false,
    val latitude: Double = 0.0, val longitude: Double = 0.0
)
data class RadioMessage(
    val who: String, val text: String, val timestamp: Long, val mine: Boolean,
    val status: Int, val hops: Int, val heardByCount: Int = 0,
    val attemptId: Long = 0, val attemptLink: Long = 0,
    val sentTimestamp: Long = 0, val nativeSequence: Long = 0,
    val senderIdentity: String = "", val archiveId: String = "", val unread: Boolean = false
)
data class RadioConversation(
    val id: String, val title: String, val isChannel: Boolean, val unread: Int,
    val messageCount: Int, val messages: List<RadioMessage> = emptyList(),
    val peerKey: String = "", val historyId: String = "", val draft: String = "",
    val clearedIds: List<String> = emptyList(), val sendAvailable: Boolean = false
)
 data class RadioChannel(val index: Int, val name: String, val kind: Int, val historyToken: String = "")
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
    val historyRadioKey: String = "",
    val historyRadioName: String = "",
    val historyReady: Boolean = false,
    val historyCanClear: Boolean = false,
    val radioConfig: RadioConfigSnapshot = RadioConfigSnapshot()
)

private sealed interface HistoryCommand {
    data object LoadLast : HistoryCommand
    data class Load(val key: String) : HistoryCommand
    data class Select(val key: String) : HistoryCommand
    data class Save(val archive: RadioChatArchive, val previous: RadioChatArchive?, val revision: Long) : HistoryCommand
}

private class HistorySlot(var archive: RadioChatArchive) {
    var loaded = false
    var loadQueued = false
    var loadError: String? = null
    var writeError: String? = null
    var saveQueued = false
    var revision = 0L
    var savedRevision = -1L
    var lastSaved: RadioChatArchive? = null
    var nextSaveAt = 0L

    fun update(next: RadioChatArchive) {
        if (archive != next) {
            archive = next
            revision++
        }
    }
}

private data class ArchiveInput(
    val connected: Boolean,
    val contacts: List<RadioContact>,
    val packets: List<HeardPacket>,
    val removals: List<NodeRemoval>
)

/** Only the Android-private salt is persisted; raw channel credentials stay native. */
private fun chatHistorySalt(app: Application): String {
    val prefs = app.getSharedPreferences("meshtop_history_identity", Context.MODE_PRIVATE)
    val saved = runCatching { prefs.getString("channel_salt", null) }.getOrNull()
    if (saved != null && watchKey(saved) == saved) return saved
    val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
    // If persistence is unavailable use a run-local salt. Old channel history
    // will remain read-only rather than being associated with a wrong key.
    runCatching { prefs.edit().putString("channel_salt", salt).commit() }
    return salt
}

class RadioViewModel(app: Application) : AndroidViewModel(app) {
    private val historyStore = PersistentChatStore(app.applicationContext)
    private val scanner = BleScanner()
    val devices = scanner.devices.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val scanning = scanner.scanning.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val scanError = scanner.error

    private val nativeLock = Any()
    private val nativeHandle = NativeMeshCore.nativeCreate(chatHistorySalt(app))
    private val _transportState = MutableStateFlow("Radio disconnected")
    val transportState: StateFlow<String> = _transportState.asStateFlow()
    private val _snapshot = MutableStateFlow(RadioSnapshot())
    private val _snapshotParseError = MutableStateFlow("None")
    val snapshotParseError: StateFlow<String> = _snapshotParseError.asStateFlow()
    private val _snapshotRaw = MutableStateFlow("")
    val snapshotRaw: StateFlow<String> = _snapshotRaw.asStateFlow()
    private val _protocolEvents = MutableStateFlow<List<String>>(emptyList())
    val protocolEvents: StateFlow<List<String>> = _protocolEvents.asStateFlow()
    private val _bleDiagnostics = MutableStateFlow(BleDiagnostics())
    val bleDiagnostics: StateFlow<BleDiagnostics> = _bleDiagnostics.asStateFlow()
    val snapshot: StateFlow<RadioSnapshot> = _snapshot.asStateFlow()
    // Draft edits share the same verified-radio archive and serialized IO path.
    internal fun writeDraft(key: DraftKey, text: String): Boolean = synchronized(nativeLock) {
        val slot = historySlots[key.radioIdentity] ?: return@synchronized false
        if (nativeClosed || visibleHistoryKey != key.radioIdentity || !slot.loaded ||
            text.length > MAX_DRAFT_CHARS) return@synchronized false
        val conversation = slot.archive.conversations.firstOrNull { it.historyId == key.historyId }
            ?: return@synchronized false
        if (conversation.draft.isEmpty() && text.isNotEmpty() &&
            slot.archive.conversations.count { it.draft.isNotEmpty() } >= MAX_CONVERSATION_DRAFTS) return@synchronized false
        updateArchiveConversation(slot, key.historyId) { it.copy(draft = text) }
        publishSnapshotLocked(readLiveSnapshotLocked())
        true
    }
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
    private val _historyStatus = MutableStateFlow("Loading last local radio history")
    val historyStatus: StateFlow<String> = _historyStatus.asStateFlow()
    internal val legacyHistoryAvailable = app.getDatabasePath("meshtop_chat_history.db").exists()
    private val _legacyHistory = MutableStateFlow(LegacyChatState())
    internal val legacyHistory = _legacyHistory.asStateFlow()
    private var legacyHistoryJob: Job? = null

    internal fun browseLegacyHistory(label: String? = null) {
        if (!legacyHistoryAvailable) return
        legacyHistoryJob?.cancel()
        _legacyHistory.value = LegacyChatState(selected = label, loading = true)
        legacyHistoryJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val store = ChatHistoryStore(getApplication<Application>())
                    try {
                        val labels = store.legacyRadioKeys()
                        LegacyChatState(labels, label, if (label != null && label in labels) store.load(label) else emptyList())
                    } finally { store.closeStore() }
                }
                _legacyHistory.value = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _legacyHistory.value = LegacyChatState(selected = label, error = "Legacy history unavailable: ${error.javaClass.simpleName}")
            }
        }
    }

    internal fun closeLegacyHistory() {
        legacyHistoryJob?.cancel()
        _legacyHistory.value = LegacyChatState()
    }


    // Keep cached transcripts separate from UI snapshots. SQLite work never
    // runs under nativeLock or on the 40 ms polling loop.
    private val historyQueue = ArchiveIoQueue(ArchiveExecutors.history, 32) { error ->
        Log.w("MESHTopHistory", "History worker failed: ${error.javaClass.simpleName}")
        _historyStatus.value = "History worker failed: ${error.javaClass.simpleName}"
    }
    private var historyFlushRequested = false
    private val historySlots = linkedMapOf<String, HistorySlot>()
    private val historyRunId = UUID.randomUUID().toString()
    private var visibleHistoryKey: String? = null
    private var previousHistoryKey: String? = null
    private var verifiedHistoryKey: String? = null
    private var verifiedHistoryLink = 0L
    private var historyTransition = false
    private var loadingLastHistory = true
    private var lastHistoryError: String? = null
    private var pendingRecentKey: String? = null
    private val historySequenceOwners = mutableMapOf<Long, String>()
    private var lastHistoryLive: List<RadioConversation>? = null
    private var lastHistoryContacts: List<RadioContact>? = null
    private var lastHistoryChannels: List<RadioChannel>? = null
    private var lastSnapshotJson: String? = null
    private var lastParsedLive: RadioSnapshot? = null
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
                    // Capture received messages before the native 100-message
                    // incoming buffer can evict them during a long queue sync.
                    if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xff) in setOf(7, 8, 16, 17)) {
                        publishSnapshotLocked(readLiveSnapshotLocked())
                    }
                }
            }
        },
        onDiagnostics = { diagnostics -> _bleDiagnostics.value = diagnostics },
        onDisconnected = { reason ->
            _transportState.value = reason
            synchronized(nativeLock) {
                if (!nativeClosed) finishDisconnectedLocked()
            }
        },
    )

    init {
        // The serial IO queue owns accepted saves even if viewModelScope is cancelled.
        enqueueHistory(HistoryCommand.LoadLast)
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

    private fun enqueueHistory(command: HistoryCommand): Boolean =
        historyQueue.offer { processHistoryCommand(command) }

    private fun processHistoryCommand(command: HistoryCommand) {
        when (command) {
            HistoryCommand.LoadLast -> {
                val result = runCatching { historyStore.loadLast() }
                synchronized(nativeLock) {
                    if (!nativeClosed) {
                        loadingLastHistory = false
                        result.onSuccess { saved ->
                            if (saved != null && !historyTransition && visibleHistoryKey == null &&
                                verifiedHistoryKey == null && !linkReady) {
                                val slot = HistorySlot(saved).apply {
                                    loaded = true
                                    lastSaved = persistentArchive(saved)
                                    savedRevision = revision
                                }
                                historySlots[saved.radioKey] = slot
                                visibleHistoryKey = saved.radioKey
                                previousHistoryKey = saved.radioKey
                            }
                        }.onFailure { lastHistoryError = "History load failed: ${it.javaClass.simpleName}" }
                        publishSnapshotLocked(readLiveSnapshotLocked())
                    }
                }
            }
            is HistoryCommand.Load -> {
                val result = runCatching { historyStore.load(command.key) }
                synchronized(nativeLock) {
                    val slot = historySlots[command.key]
                    if (!nativeClosed && slot != null) {
                        slot.loaded = true
                        slot.loadQueued = false
                        result.onSuccess { saved ->
                            val pending = slot.archive
                            slot.lastSaved = persistentArchive(saved)
                            slot.update(saved.copy(radioName = pending.radioName.ifBlank { saved.radioName },
                                conversations = mergeConversationHistory(saved.conversations, pending.conversations)))
                            if (persistentArchive(slot.archive) == slot.lastSaved) slot.savedRevision = slot.revision
                        }.onFailure {
                            // Do not overwrite a database we could not read.
                            slot.loadError = "History load failed: ${it.javaClass.simpleName}; session only"
                        }
                        publishSnapshotLocked(readLiveSnapshotLocked())
                    }
                }
            }
            is HistoryCommand.Select -> {
                val result = runCatching { historyStore.selectRadio(command.key) }
                synchronized(nativeLock) {
                    if (!nativeClosed && result.isFailure)
                        lastHistoryError = "Could not save last radio selection"
                }
            }
            is HistoryCommand.Save -> {
                val result = runCatching { historyStore.save(command.archive, command.previous) }
                synchronized(nativeLock) {
                    val slot = historySlots[command.archive.radioKey]
                    if (!nativeClosed && slot != null) {
                        slot.saveQueued = false
                        result.onSuccess {
                            slot.lastSaved = command.archive
                            slot.savedRevision = command.revision
                            slot.writeError = null
                        }.onFailure {
                            slot.writeError = "History save failed: ${it.javaClass.simpleName}"
                            slot.nextSaveAt = SystemClock.elapsedRealtime() + 2_000
                        }
                        publishSnapshotLocked(readLiveSnapshotLocked())
                    }
                }
            }
        }
    }

    /** Best-effort priority flush before Android backgrounds the activity.
     * The next in-flight revision completion also requests the latest dirty state. */
    fun flushLocalData() = synchronized(nativeLock) {
        if (!nativeClosed) {
            historyFlushRequested = true
            scheduleHistoryLocked()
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
    fun scanPermissionDenied() { scanner.permissionDenied() }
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
            // Do not show the previous radio's transcript while the replacement
            // is still negotiating identity.
            historyTransition = true
            visibleHistoryKey = null
            verifiedHistoryKey = null
            verifiedHistoryLink = 0L
            lastHistoryLive = null
            lastHistoryContacts = null
            lastHistoryChannels = null
            historySequenceOwners.clear()
            publishSnapshotLocked(readLiveSnapshotLocked())
        }
        ble.connect(device, name, address)
        startProtocolPump()
    }

    fun reconnect() {
        val address = lastAddress ?: return
        connect(address, lastName)
    }

    fun disconnect() {
        // Fence platform callbacks before changing the native session.
        ble.disconnect()
        _transportState.value = "Radio disconnected"
        synchronized(nativeLock) {
            if (nativeClosed) return
            finishDisconnectedLocked()
        }
    }

    /** A failed switch/handshake may restore previous history only as read-only.
     * Never restore a verified send target or replay a queued command. */
    private fun finishDisconnectedLocked() {
        linkReady = false
        NativeMeshCore.nativeDisconnected(nativeHandle)
        historyTransition = false
        if (visibleHistoryKey == null) visibleHistoryKey = previousHistoryKey
        publishSnapshotLocked(readLiveSnapshotLocked())
    }

    // A saved direct conversation may not yet exist in a fresh native session.
    // Only reopen it against a unique full contact key reported by this radio.
    private fun ensureDirectConversationLocked(conversationId: String, live: RadioSnapshot): Boolean {
        if (!conversationId.startsWith("d:")) return true
        val prefix = conversationId.removePrefix("d:")
        if (prefix.length != 12) return false
        val contact = live.contacts.singleOrNull { it.key.startsWith(prefix, ignoreCase = true) } ?: return false
        if (contact.type != 1 || watchKey(contact.key) == null) return false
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

    /** Recheck identity, current values and channel configuration before a manual write. */
    internal fun configureRadio(request: RadioConfigRequest, expected: RadioSnapshot): Boolean = synchronized(nativeLock) {
        if (nativeClosed || !linkReady) return@synchronized false
        val live = readLiveSnapshotLocked()
        if (!request.validFor(live) || !sameRadioConfigTarget(expected, live)) return@synchronized false
        val queued = NativeMeshCore.nativeConfigure(nativeHandle, request.operation.wireCode, request.text,
            request.first, request.second, request.third, request.fourth)
        publishSnapshotLocked(readLiveSnapshotLocked())
        queued
    }

    fun sendText(conversationId: String, text: String): Boolean = synchronized(nativeLock) {
        val conversation = _snapshot.value.conversations.singleOrNull { it.id == conversationId && it.sendAvailable }
            ?: return@synchronized false
        sendDraft(DraftKey(_snapshot.value.radioSession, _snapshot.value.historyRadioKey,
            conversation.id, conversation.title, conversation.historyId), text)
    }

    private fun currentDraftDestination(key: DraftKey, live: RadioSnapshot): RadioConversation? {
        if (nativeClosed || !linkReady || live.stateName != "Connected" ||
            live.radioSession != key.link || chatRadioKey(live) != key.radioIdentity ||
            visibleHistoryKey != key.radioIdentity) return null
        val slot = historySlots[key.radioIdentity]?.takeIf { it.loaded } ?: return null
        val conversation = slot.archive.conversations.firstOrNull { it.historyId == key.historyId && it.id == key.conversationId }
            ?: return null
        if (currentChatTitle(conversation, live) != key.title) return null
        return conversation
    }

    internal fun sendDraft(key: DraftKey, text: String): Boolean = synchronized(nativeLock) {
        if (nativeClosed || !linkReady) return@synchronized false
        val live = readLiveSnapshotLocked()
        val destination = currentDraftDestination(key, live) ?: return@synchronized false
        val accepted = sendTextLocked(destination.id, text, live)
        if (accepted) {
            // Clearing the persisted draft is part of the same logical state change
            // as capturing the new outgoing attempt; never auto-send a loaded draft.
            historySlots[key.radioIdentity]?.let { slot ->
                updateArchiveConversation(slot, key.historyId) { it.copy(draft = "") }
            }
        }
        publishSnapshotLocked(readLiveSnapshotLocked())
        accepted
    }

    private fun sendTextLocked(conversationId: String, text: String, live: RadioSnapshot): Boolean {
        val payload = text.trim()
        if (nativeClosed || !linkReady || live.stateName != "Connected" ||
            !validateComposer(payload).canSend) return false
        if (conversationId.startsWith("c:")) {
            val slot = conversationId.removePrefix("c:").toIntOrNull() ?: return false
            if (live.channels.none { it.index == slot }) return false
        } else if (!conversationId.startsWith("d:") || !ensureDirectConversationLocked(conversationId, live)) return false
        return NativeMeshCore.nativeSendText(nativeHandle, conversationId, payload)
    }

    /** A deliberate new transmission, never a retry of a cached or cleared row. */
    internal fun retryMessage(key: DraftKey, attemptId: Long, expectedLink: Long): Boolean = synchronized(nativeLock) {
        if (nativeClosed || !linkReady) return@synchronized false
        val live = readLiveSnapshotLocked()
        val destination = currentDraftDestination(key, live) ?: return@synchronized false
        if (live.radioSession != expectedLink || destination.messages.none {
                it.attemptId == attemptId && it.attemptLink == expectedLink
            }) return@synchronized false
        val message = live.conversations.firstOrNull { it.id == destination.id }
            ?.messages?.singleOrNull { it.attemptId == attemptId } ?: return@synchronized false
        if (!canRetryMessage(message, live.radioSession, true, _retriedAttempts.value)) return@synchronized false
        val accepted = sendTextLocked(destination.id, message.text, live)
        if (accepted) _retriedAttempts.value = _retriedAttempts.value + attemptId
        publishSnapshotLocked(readLiveSnapshotLocked())
        accepted
    }

    fun openDirectMessage(contactKey: String): String = synchronized(nativeLock) {
        if (nativeClosed || !linkReady) return@synchronized ""
        val live = readLiveSnapshotLocked()
        val key = chatRadioKey(live) ?: return@synchronized ""
        val peer = watchKey(contactKey) ?: return@synchronized ""
        if (live.stateName != "Connected" || visibleHistoryKey != key || historySlots[key]?.loaded != true)
            return@synchronized ""
        val contact = live.contacts.singleOrNull { it.key.startsWith(peer.take(12), ignoreCase = true) }
            ?: return@synchronized ""
        if (watchKey(contact.key) != peer || contact.type != 1) return@synchronized ""
        val id = NativeMeshCore.nativeOpenDm(nativeHandle, contact.key)
        if (id.isBlank()) return@synchronized ""
        publishSnapshotLocked(readLiveSnapshotLocked())
        val historyId = "d:$peer"
        markRead(key, historyId)
        conversationSelectionKey(key, historyId)
    }

    fun markRead(radioKey: String, historyId: String) = synchronized(nativeLock) {
        val slot = historySlots[radioKey] ?: return@synchronized
        if (nativeClosed || visibleHistoryKey != radioKey || !slot.loaded) return@synchronized
        val conversation = slot.archive.conversations.firstOrNull { it.historyId == historyId }
            ?: return@synchronized
        if (conversation.unread == 0) return@synchronized
        updateArchiveConversation(slot, historyId, ::markLocalConversationRead)
        val live = readLiveSnapshotLocked()
        if (linkReady && chatRadioKey(live) == radioKey && live.conversations.any {
                liveHistoryConversation(it, live.contacts, live.channels)?.historyId == historyId
            }) NativeMeshCore.nativeMarkRead(nativeHandle, conversation.id)
        publishSnapshotLocked(readLiveSnapshotLocked())
    }

    internal fun clearConversation(radioKey: String, historyId: String): Boolean = synchronized(nativeLock) {
        val slot = historySlots[radioKey] ?: return@synchronized false
        if (nativeClosed || visibleHistoryKey != radioKey || !slot.loaded || slot.loadError != null ||
            slot.archive.conversations.none { it.historyId == historyId }) return@synchronized false
        updateArchiveConversation(slot, historyId, ::clearLocalConversation)
        slot.nextSaveAt = 0L
        historyFlushRequested = true
        publishSnapshotLocked(readLiveSnapshotLocked())
        true
    }

    private fun updateArchiveConversation(slot: HistorySlot, historyId: String,
        change: (RadioConversation) -> RadioConversation) {
        slot.update(slot.archive.copy(conversations = slot.archive.conversations.map {
            if (it.historyId == historyId) change(it) else it
        }))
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
                        ble.checkDeadlines(elapsed)
                        // Check before ticking to avoid issuing another command
                        // on an unresponsive handshake after device suspension.
                        if (linkReady && elapsed - lastNativeRxElapsed >= 30_000L) {
                            val beforeTick = readLiveSnapshotLocked()
                            if (companionHandshakeStalled(true, beforeTick.stateName == "Syncing",
                                    chatRadioKey(beforeTick) != null, elapsed - lastNativeRxElapsed)) {
                                ble.abort("Companion handshake stopped responding; reconnect to retry.")
                            }
                        }
                        if (linkReady) {
                            if (elapsed - lastTick >= 500) {
                                NativeMeshCore.nativeTick(nativeHandle)
                                lastTick = elapsed
                            }
                            for (i in 0 until 16) {
                                // Check capacity before removing the native frame.
                                if (!linkReady || !ble.canQueueFrame()) break
                                val frame = NativeMeshCore.nativePollOutgoing(nativeHandle) ?: break
                                if (!ble.sendFrame(frame)) break
                            }
                        }
                        // Always publish, even if identity is empty, parsing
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
                                !linkReady && historyTransition -> "Running — waiting for BLE notification subscription"
                                !linkReady -> "Idle — no active companion link"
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
                val nextDelay = synchronized(nativeLock) {
                    protocolPumpDelayMs(linkReady, historyTransition, failures > 0)
                }
                delay(nextDelay)
            }
        }
    }

    // Called under nativeLock. Disk requests are merely queued; radio polling
    // never waits on SQLite. Save one immutable revision at a time per radio.
    private fun scheduleHistoryLocked() {
        pendingRecentKey?.let { key ->
            if (enqueueHistory(HistoryCommand.Select(key))) pendingRecentKey = null
        }
        val now = SystemClock.elapsedRealtime()
        for ((key, slot) in historySlots) {
            if (!slot.loaded && !slot.loadQueued) {
                slot.loadQueued = enqueueHistory(HistoryCommand.Load(key))
            } else if (slot.loaded && slot.loadError == null && !slot.saveQueued &&
                slot.revision != slot.savedRevision &&
                (now >= slot.nextSaveAt || (historyFlushRequested && slot.writeError == null))) {
                val data = persistentArchive(slot.archive)
                if (data == slot.lastSaved) slot.savedRevision = slot.revision
                else if (enqueueHistory(HistoryCommand.Save(data, slot.lastSaved, slot.revision))) {
                    slot.saveQueued = true
                    slot.nextSaveAt = now + 500L
                }
            }
        }
        if (pendingRecentKey == null && historySlots.values.none {
                !it.loaded || (it.loadError == null && (it.saveQueued || it.revision != it.savedRevision))
            }) historyFlushRequested = false
        // Evict inactive, fully committed in-memory profiles only. Disk history
        // remains available when their public key is next verified.
        while (historySlots.size > 4) {
            val old = historySlots.entries.firstOrNull {
                it.key != visibleHistoryKey && it.key != verifiedHistoryKey && it.key != previousHistoryKey &&
                    it.value.loaded && !it.value.saveQueued && it.value.savedRevision == it.value.revision
            } ?: break
            historySlots.remove(old.key)
        }
    }

    private fun publishSnapshotLocked(live: RadioSnapshot) {
        if (live.stateName == "Parse error") {
            val previous = _snapshot.value
            _snapshot.value = previous.copy(stateName = live.stateName, status = live.status,
                historyRadioKey = if (historyTransition) "" else previous.historyRadioKey,
                historyReady = !historyTransition && previous.historyReady,
                historyCanClear = !historyTransition && previous.historyCanClear,
                conversations = if (historyTransition) emptyList() else previous.conversations.map { it.copy(sendAvailable = false) })
            scheduleHistoryLocked()
            return
        }
        if (live.radioSession != retryLink) {
            retryLink = live.radioSession
            _retriedAttempts.value = emptySet()
        }
        trafficRecorder.observe(live.radioSession, linkReady, System.currentTimeMillis(), live.heardPackets)
            ?.let { _trafficHistory.value = it }

        val key = chatRadioKey(live)
        val identified = linkReady && key != null && live.radioSession > 0 &&
            (live.stateName == "Connected" || live.stateName == "Syncing")
        if (identified && key != null) {
            if (verifiedHistoryLink != live.radioSession || verifiedHistoryKey != key) {
                verifiedHistoryLink = live.radioSession
                verifiedHistoryKey = key
                visibleHistoryKey = key
                previousHistoryKey = key
                historyTransition = false
                pendingRecentKey = key
                lastHistoryLive = null
                lastHistoryContacts = null
                lastHistoryChannels = null
                historySequenceOwners.clear()
            }
            val slot = historySlots.getOrPut(key) { HistorySlot(RadioChatArchive(key)) }
            val name = live.selfName.ifBlank { slot.archive.radioName.ifBlank { live.deviceName } }
            if (name != slot.archive.radioName) slot.update(slot.archive.copy(radioName = name))
        } else if (linkReady) {
            // During handshake there is no proof that this is the previous radio.
            historyTransition = true
            visibleHistoryKey = null
            verifiedHistoryKey = null
            verifiedHistoryLink = 0L
            lastHistoryLive = null
            lastHistoryContacts = null
            lastHistoryChannels = null
            historySequenceOwners.clear()
        }
        val mayMerge = key != null && key == verifiedHistoryKey && live.radioSession == verifiedHistoryLink &&
            !historyTransition && (identified || !linkReady)
        if (mayMerge && key != null) {
            val slot = historySlots[key]
            if (slot != null && (lastHistoryLive != live.conversations || lastHistoryContacts != live.contacts || lastHistoryChannels != live.channels)) {
                val incoming = archiveLiveConversations(historyRunId, live, historySequenceOwners)
                slot.update(slot.archive.copy(conversations = mergeConversationHistory(slot.archive.conversations, incoming)))
                lastHistoryLive = live.conversations
                lastHistoryContacts = live.contacts
                lastHistoryChannels = live.channels
            }
        }

        scheduleHistoryLocked()
        val slot = visibleHistoryKey?.let { historySlots[it] }
        val ready = slot?.loaded == true
        val canSend = ready && identified && live.stateName == "Connected" && key == visibleHistoryKey &&
            live.radioConfig.state != RadioConfigState.PENDING
        val conversations = if (ready && slot != null) slot.archive.conversations.map { conversation ->
            val title = if (canSend) currentChatTitle(conversation, live) else null
            conversation.copy(title = title ?: conversation.title, sendAvailable = title != null)
        } else emptyList()
        _snapshot.value = live.copy(
            conversations = conversations,
            historyRadioKey = slot?.archive?.radioKey.orEmpty(),
            historyRadioName = slot?.archive?.radioName.orEmpty(),
            historyReady = ready,
            historyCanClear = ready && slot?.loadError == null
        )
        _historyStatus.value = when {
            historyTransition -> "Waiting for verified radio identity"
            slot == null && loadingLastHistory -> "Loading last local radio history"
            slot == null -> lastHistoryError ?: "No saved radio history"
            !ready -> "Loading radio history"
            slot.loadError != null -> slot.loadError!!
            slot.writeError != null -> slot.writeError!!
            slot.saveQueued || slot.savedRevision != slot.revision -> "Saving local history"
            else -> "Local history saved"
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
                add(RadioChannel(item.optInt("index"), item.optString("name"), item.optInt("kind"), item.optString("historyToken")))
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
                            message.optLong("attemptId"), message.optLong("attemptLink"),
                            message.optLong("sentTimestamp"), message.optLong("nativeSequence"),
                            message.optString("senderIdentity")
                        ))
                    }
                }
                add(RadioConversation(
                    item.optString("id"), item.optString("title"), item.optBoolean("channel"),
                    item.optInt("unread"), item.optInt("messageCount"), messages,
                    peerKey = item.optString("peerKey")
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
            advertErrorCode = root.optInt("advertErrorCode", -1),
            radioConfig = root.optJSONObject("radioConfig")?.let { cfg ->
                RadioConfigSnapshot(
                    valid = cfg.optBoolean("valid"),
                    available = cfg.optBoolean("available"),
                    locked = cfg.optBoolean("locked"),
                    state = RadioConfigState.entries.getOrNull(cfg.optInt("state")) ?: RadioConfigState.IDLE,
                    operation = RadioConfigOperation.entries.firstOrNull { it.wireCode == cfg.optInt("operation") },
                    errorCode = cfg.optInt("errorCode", -1),
                    model = cfg.optString("model"),
                    firmwareCode = cfg.optInt("firmwareCode"),
                    frequencyMHz = cfg.optDouble("frequencyMHz", 0.0),
                    bandwidthKHz = cfg.optDouble("bandwidthKHz", 0.0),
                    spreadingFactor = cfg.optInt("spreadingFactor"),
                    codingRate = cfg.optInt("codingRate"),
                    txPower = cfg.optInt("txPower"),
                    maxTxPower = cfg.optInt("maxTxPower"),
                    clientRepeatMode = cfg.optInt("clientRepeatMode", -1),
                    multiAcks = cfg.optInt("multiAcks", -1),
                    locationPolicy = cfg.optInt("locationPolicy", -1),
                    manualAdd = cfg.optInt("manualAdd", -1),
                    pathHashMode = cfg.optInt("pathHashMode", -1),
                    maxChannels = cfg.optInt("maxChannels"),
                    channelsReady = cfg.optBoolean("channelsReady"),
                    clockSampleValid = cfg.optBoolean("clockSampleValid"),
                    clockRadioSeconds = cfg.optLong("clockRadioSeconds"),
                    clockPhoneSeconds = cfg.optLong("clockPhoneSeconds")
                )
            } ?: RadioConfigSnapshot()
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
        pumpJob?.cancel()
        val shutdown = synchronized(nativeLock) {
            if (nativeClosed) null else {
                // Capture last received frames and pending message status before
                // the native companion clears its buffers during disconnect.
                runCatching { publishSnapshotLocked(readLiveSnapshotLocked()) }
                    .onFailure { Log.w("MESHTopHistory", "Final live snapshot unavailable: ${it.javaClass.simpleName}") }
                runCatching { finishDisconnectedLocked() }
                    .onFailure { Log.w("MESHTopHistory", "Final disconnect snapshot unavailable: ${it.javaClass.simpleName}") }
                nativeClosed = true
                val entries = historySlots.values.mapNotNull { slot ->
                    if (slot.loadError != null ||
                        (slot.loaded && !slot.saveQueued && slot.revision == slot.savedRevision)) null
                    else HistoryShutdownEntry(persistentArchive(slot.archive), slot.loaded)
                }
                runCatching { NativeMeshCore.nativeDestroy(nativeHandle) }
                    .onFailure { Log.w("MESHTopHistory", "Native cleanup failed: ${it.javaClass.simpleName}") }
                HistoryShutdown(entries, previousHistoryKey)
            }
        }
        ble.disconnect()
        // Accepted saves drain first. The finalizer is not part of viewModelScope
        // and cannot access JNI. It writes the latest immutable dirty revisions,
        // then closes the helper on the same process FIFO worker.
        historyQueue.close {
            try {
                shutdown?.entries?.forEach { entry ->
                    runCatching {
                        val archive = if (entry.loaded) entry.archive else
                            mergeShutdownArchive(historyStore.load(entry.archive.radioKey), entry.archive)
                        // A queued older revision may have committed without a
                        // callback after onCleared. Reconcile the whole snapshot.
                        historyStore.save(archive, previous = null)
                    }.onFailure { Log.w("MESHTopHistory", "Final history flush failed: ${it.javaClass.simpleName}") }
                }
                shutdown?.recentKey?.let { key ->
                    runCatching { historyStore.selectRadio(key) }
                        .onFailure { Log.w("MESHTopHistory", "Final radio selection save failed: ${it.javaClass.simpleName}") }
                }
            } finally {
                historyStore.closeStore()
            }
        }
        trafficArchive.close()
        super.onCleared()
    }
}
