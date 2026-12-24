package org.meshtop.android.ui.screens

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Each database has a process FIFO executor. A ViewModel owns a bounded
 * producer, not the worker's lifetime. Closing seals the producer and queues
 * one finalizer behind accepted tasks (even if the ordinary queue is full).
 * A later ViewModel using the same executor loads after the earlier finalizer.
 */
internal object ArchiveExecutors {
    val history: Executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "meshtop-chat-io").apply { isDaemon = true }
    }
    val traffic: Executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "meshtop-traffic-io").apply { isDaemon = true }
    }
}

internal class ArchiveIoQueue(
    private val executor: Executor,
    private val capacity: Int,
    private val onFailure: (Exception) -> Unit
) {
    private val lock = Any()
    private var pending = 0
    private var closed = false

    init { require(capacity > 0) }

    fun offer(task: () -> Unit): Boolean = synchronized(lock) {
        if (closed || pending >= capacity) return@synchronized false
        pending++
        try {
            executor.execute {
                try {
                    task()
                } catch (error: Exception) {
                    onFailure(error)
                } finally {
                    synchronized(lock) { pending-- }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            pending--
            false
        }
    }

    /** Finalizers must not be limited by ordinary task capacity. */
    fun close(finalizer: () -> Unit) = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        executor.execute {
            try { finalizer() } catch (error: Exception) { onFailure(error) }
        }
    }
}
