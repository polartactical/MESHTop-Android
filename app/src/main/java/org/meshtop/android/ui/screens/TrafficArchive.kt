package org.meshtop.android.ui.screens

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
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
 * All SQLite work is serialized on an IO coroutine, never on the native lock.
 * Reception batches use a bounded, non-blocking queue. If storage fails or
 * falls behind, report the lost archive records rather than stalling BLE.
 */
internal class TrafficArchive(context: Context, scope: CoroutineScope) {
    private val runId = UUID.randomUUID().toString()
    private val commands = Channel<TrafficArchiveCommand>(128)
    private val store = TrafficArchiveStore(context.applicationContext)
    private val queryLock = Any()
    private var requestedPeriod: SavedTrafficPeriod? = null
    private var queryQueued = false
    private val _state = MutableStateFlow(TrafficArchiveState())
    val state = _state.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            var selectedPeriod: SavedTrafficPeriod? = null
            try {
                try {
                    store.maintain(System.currentTimeMillis())
                    val info = store.info()
                    _state.update { it.copy(info = info, loading = false) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _state.update { it.copy(loading = false, error = "Archive open failed: ${error.javaClass.simpleName}") }
                }
                for (command in commands) {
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
                                // Mutation succeeded; replace the previously displayed result
                                // before clearing busy, so deleted rows cannot be exported.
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
                    } catch (error: CancellationException) {
                        throw error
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
            } finally {
                store.close()
            }
        }
        // Enforce retention while this ViewModel is alive even without RX
        // traffic or an open analytics screen. Startup also prunes old data.
        scope.launch {
            while (isActive) {
                delay(60_000L)
                commands.trySend(TrafficArchiveCommand.Maintain)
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
        if (commands.trySend(TrafficArchiveCommand.Append(archiveLinkId(runId, session), samples)).isFailure) {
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
                if (commands.trySend(TrafficArchiveCommand.Query).isFailure) {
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
        if (commands.trySend(command).isFailure) {
            _state.update { it.copy(busy = false, error = "Archive busy; please retry") }
        }
    }

    fun close() { commands.close() }
}
