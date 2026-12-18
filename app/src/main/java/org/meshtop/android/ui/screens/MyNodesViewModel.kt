package org.meshtop.android.ui.screens

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal val watchThresholdOptions = listOf(1, 5, 15, 30, 60, 360, 1440)
internal const val MAX_WATCHED_NODES = 200

internal data class MyNodesState(
    val watched: List<WatchedNode> = emptyList(),
    val candidates: List<WatchCandidate> = emptyList(),
    val thresholdMinutes: Int = 30,
    val monitor: WatchMonitorState = WatchMonitorState(),
    val connected: Boolean = false,
    val foreground: Boolean = false,
    val elapsed: Long = 0L,
    val error: String? = null
) {
    val quietCount: Int get() = watched.count {
        monitor.activity(it.key, elapsed, thresholdMinutes) == WatchActivity.QUIET
    }
}

/** Small, device-local, independently persisted watchlist; not part of radio state. */
internal class MyNodesViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("meshtop_node_watch", Context.MODE_PRIVATE)
    private val monitor = WatchMonitor()
    private val _state = MutableStateFlow(MyNodesState(elapsed = SystemClock.elapsedRealtime()))
    val state = _state.asStateFlow()
    private var snapshot = RadioSnapshot()
    private var archive = NodeArchiveState()
    private var lastObservation = WatchObservation(emptyList(), emptyMap())

    init {
        val loaded = runCatching { load() }
        _state.value = _state.value.copy(
            watched = loaded.getOrDefault(emptyList()),
            thresholdMinutes = runCatching { prefs.getInt("quiet_minutes", 30) }
                .getOrDefault(30).takeIf { it in watchThresholdOptions } ?: 30,
            error = if (loaded.isFailure) "Could not read saved watch list" else null
        )
        viewModelScope.launch {
            while (isActive) {
                delay(1_000)
                val current = _state.value
                if (current.foreground && current.connected && current.watched.isNotEmpty()) {
                    _state.value = current.copy(elapsed = SystemClock.elapsedRealtime())
                }
            }
        }
    }

    fun observe(radio: RadioSnapshot, saved: NodeArchiveState) {
        // The native pump may publish battery/message updates unrelated to node monitoring.
        val relevant = radio.stateName != snapshot.stateName ||
            radio.radioSession != snapshot.radioSession || radio.selfKey != snapshot.selfKey ||
            radio.contacts != snapshot.contacts || radio.heardPackets != snapshot.heardPackets ||
            radio.contactRemovals != snapshot.contactRemovals || saved != archive
        snapshot = radio
        archive = saved
        if (!relevant) return
        lastObservation = watchObservation(radio, saved)
        val known = lastObservation.candidates.associateBy { it.key }
        val old = _state.value.watched
        val updated = old.mapNotNull { node ->
            // Forget/removal confirmed after adding a watch should not resurrect a deleted node.
            if ((lastObservation.cutoffs[node.key] ?: 0L) >= node.addedAt) return@mapNotNull null
            known[node.key]?.let { mergeWatch(node, it) } ?: node
        }
        publish(updated, save = old != updated)
    }

    fun setForeground(foreground: Boolean) {
        if (_state.value.foreground == foreground) return
        _state.value = _state.value.copy(foreground = foreground)
        publish(_state.value.watched)
    }

    fun toggleWatch(key: String) {
        val current = _state.value
        val normalized = watchKey(key) ?: return
        if (current.watched.any { it.key == normalized }) {
            publish(current.watched.filterNot { it.key == normalized }, save = true)
            return
        }
        if (current.watched.size >= MAX_WATCHED_NODES) {
            _state.value = current.copy(error = "Watch list is limited to $MAX_WATCHED_NODES nodes")
            return
        }
        val candidate = lastObservation.candidates.firstOrNull { it.key == normalized } ?: return
        val now = System.currentTimeMillis()
        // If the phone clock moved backwards, a fresh watch still has to follow the deletion cutoff.
        val cutoff = lastObservation.cutoffs[normalized] ?: 0L
        val added = if (cutoff >= now) cutoff + 1 else now
        publish(current.watched + candidate.asWatch(added), save = true)
    }

    fun setThreshold(minutes: Int) {
        if (minutes !in watchThresholdOptions) return
        prefs.edit().putInt("quiet_minutes", minutes).apply()
        _state.value = _state.value.copy(thresholdMinutes = minutes)
    }

    private fun publish(watched: List<WatchedNode>, save: Boolean = false) {
        val old = _state.value
        val elapsed = SystemClock.elapsedRealtime()
        val computed = monitor.update(old.foreground, snapshot,
            watched.map { it.key }.filterNot { it == watchKey(snapshot.selfKey) }.toSet(),
            lastObservation.cutoffs, elapsed)
        var error = old.error
        if (save) {
            error = runCatching { persist(watched) }.exceptionOrNull()?.let { "Could not save watch list" }
        }
        _state.value = old.copy(watched = watched, candidates = lastObservation.candidates,
            monitor = computed, connected = snapshot.stateName == "Connected", elapsed = elapsed, error = error)
    }

    private fun persist(watched: List<WatchedNode>) {
        val array = JSONArray()
        watched.forEach { node ->
            val obj = JSONObject()
                .put("key", node.key).put("name", node.name).put("role", node.role)
                .put("added", node.addedAt).put("heard", node.lastHeardAt)
                .put("contactAdvert", node.lastContactAdvertAt)
            node.latestSignal?.let { signal ->
                obj.put("signal", JSONObject().put("at", signal.receivedAt)
                    .put("id", signal.packetId).put("rssi", signal.rssi)
                    .put("snr", signal.snr).put("flood", signal.flood))
            }
            array.put(obj)
        }
        prefs.edit().putString("nodes", array.toString()).apply()
    }

    private fun load(): List<WatchedNode> {
        val array = JSONArray(prefs.getString("nodes", "[]") ?: "[]")
        return buildList {
            for (i in 0 until minOf(array.length(), MAX_WATCHED_NODES)) {
                val item = array.optJSONObject(i) ?: continue
                val key = watchKey(item.optString("key")) ?: continue
                val added = item.optLong("added")
                if (added <= 0L || any { it.key == key }) continue
                val sample = item.optJSONObject("signal")?.let { s ->
                    val at = s.optLong("at")
                    val snr = s.optDouble("snr")
                    if (at > 0 && snr.isFinite()) NodeSignalSample(key, at, s.optLong("id"),
                        s.optInt("rssi"), snr, s.optBoolean("flood")) else null
                }
                add(WatchedNode(key, item.optString("name"), item.optInt("role"), added,
                    item.optLong("heard").coerceAtLeast(0L), item.optLong("contactAdvert").coerceAtLeast(0L), sample))
            }
        }
    }
}
