package org.meshtop.android.ui.screens

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

internal data class TrafficArchiveState(
    val info: TrafficArchiveInfo = TrafficArchiveInfo(),
    val window: SavedTrafficWindow? = null,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val lostThisRun: Long = 0,
    val error: String? = null
)

private sealed interface TrafficArchiveCommand {
    data class Append(val linkId: String, val samples: List<TrafficObservation>) : TrafficArchiveCommand
    data object Query : TrafficArchiveCommand
    data class SetRetention(val days: Int) : TrafficArchiveCommand
    data object Clear : TrafficArchiveCommand
    data object Maintain : TrafficArchiveCommand
}

/**
 * All SQLite work is serialized on a process IO executor, never on the native lock.
 * Reception batches use a bounded, non-blocking queue. If storage fails or
 * falls behind, report the lost archive records rather than stalling BLE.
 */
internal class TrafficArchive(context: Context, scope: CoroutineScope) {
    private val runId = UUID.randomUUID().toString()
    // Only the process traffic executor reads/writes this selection.
    private var selectedPeriod: SavedTrafficPeriod? = null
    private val store = TrafficArchiveStore(context.applicationContext)
    private val queryLock = Any()
    private var requestedPeriod: SavedTrafficPeriod? = null
    private var queryQueued = false
    private val _state = MutableStateFlow(TrafficArchiveState())
    val state = _state.asStateFlow()
    private val queue = ArchiveIoQueue(ArchiveExecutors.traffic, 128) { error ->
        Log.w("MESHTopTraffic", "Traffic worker failed: ${error.javaClass.simpleName}")
        _state.update { it.copy(loading = false, busy = false, error = "Archive worker failed: ${error.javaClass.simpleName}") }
    }

    init {
        queue.offer {
            try {
                store.maintain(System.currentTimeMillis())
                val info = store.info()
                _state.update { it.copy(info = info, loading = false) }
            } catch (error: Exception) {
                _state.update { it.copy(loading = false, error = "Archive open failed: ${error.javaClass.simpleName}") }
            }
        }
        // Enforce retention while this ViewModel is alive even without RX
        // traffic or an open analytics screen. Startup also prunes old data.
        scope.launch {
            while (isActive) {
                delay(60_000L)
                enqueue(TrafficArchiveCommand.Maintain)
            }
        }
    }

    private fun enqueue(command: TrafficArchiveCommand): Boolean = queue.offer {
        val now = System.currentTimeMillis()
        try {
            when (command) {
                is TrafficArchiveCommand.Append -> store.append(command.linkId, command.samples, now)
                TrafficArchiveCommand.Query -> {
                    val period = synchronized(queryLock) {
                        val next = requestedPeriod
                        requestedPeriod = null
                        queryQueued = false
                        next
                    }
                    if (period != null) {
                        selectedPeriod = period
                        store.maintain(now)
                        refresh(period, now)
                    }
                }
                is TrafficArchiveCommand.SetRetention -> {
                    store.setRetention(command.days, now)
                    refresh(selectedPeriod, now, finishControl = true)
                }
                TrafficArchiveCommand.Clear -> {
                    store.clear()
                    refresh(selectedPeriod, now, finishControl = true)
                }
                TrafficArchiveCommand.Maintain -> {
                    store.maintain(now)
                    val info = store.info()
                    _state.update { it.copy(info = info) }
                }
            }
        } catch (error: Exception) {
            val lost = if (command is TrafficArchiveCommand.Append) command.samples.size.toLong() else 0L
            val control = command is TrafficArchiveCommand.SetRetention || command == TrafficArchiveCommand.Clear
            val invalidate = control || command == TrafficArchiveCommand.Query
            _state.update { previous ->
                previous.copy(
                    loading = false,
                    busy = if (control) false else previous.busy,
                    window = if (invalidate) null else previous.window,
                    lostThisRun = previous.lostThisRun + lost,
                    error = "Archive operation failed: ${error.javaClass.simpleName}"
                )
            }
        }
    }

    private fun refresh(period: SavedTrafficPeriod?, now: Long, finishControl: Boolean = false) {
        val info = store.info()
        val window = period?.let { store.loadWindow(it, now) }
        _state.update { it.copy(info = info, window = window, loading = false,
            busy = if (finishControl) false else it.busy, error = null) }
    }

    fun record(session: Long, samples: List<TrafficObservation>) {
        if (samples.isEmpty()) return
        if (!enqueue(TrafficArchiveCommand.Append(archiveLinkId(runId, session), samples.toList()))) {
            _state.update { it.copy(lostThisRun = it.lostThisRun + samples.size,
                error = "Archive queue full or unavailable") }
        }
    }

    fun query(period: SavedTrafficPeriod) {
        // Repeated refresh taps and rapid period changes coalesce instead
        // of filling the reception queue with expensive duplicate reads.
        synchronized(queryLock) {
            requestedPeriod = period
            if (!queryQueued) {
                queryQueued = true
                if (!enqueue(TrafficArchiveCommand.Query)) {
                    queryQueued = false
                    _state.update { it.copy(error = "Archive busy; retrying on next refresh") }
                }
            }
        }
    }

    fun setRetention(days: Int) {
        if (days in TRAFFIC_RETENTION_CHOICES) control(TrafficArchiveCommand.SetRetention(days))
    }

    fun clear() = control(TrafficArchiveCommand.Clear)

    private fun control(command: TrafficArchiveCommand) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        if (!enqueue(command)) {
            _state.update { it.copy(busy = false, error = "Archive busy; please retry") }
        }
    }

    // The caller returns immediately; the FIFO worker drains accepted records and closes.
    fun close() { queue.close { store.close() } }
}
