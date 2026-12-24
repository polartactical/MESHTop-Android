package org.meshtop.android.ui.screens

import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class ArchiveIoQueueTest {
    private class ManualExecutor : Executor {
        private val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.addLast(command) }
        fun drain() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    @Test fun fullProducerStillDrainsAndClosesBeforeReopenedArchiveLoads() {
        val worker = ManualExecutor()
        val events = mutableListOf<String>()
        val old = ArchiveIoQueue(worker, 1) { throw AssertionError(it) }
        assertTrue(old.offer { events += "save" })
        assertFalse(old.offer { events += "overflow" })
        old.close { events += "final flush" }
        old.close { events += "duplicate close" }
        assertFalse(old.offer { events += "late write" })
        val reopened = ArchiveIoQueue(worker, 1) { throw AssertionError(it) }
        assertTrue(reopened.offer { events += "load" })
        assertTrue(events.isEmpty())
        worker.drain()
        assertEquals(listOf("save", "final flush", "load"), events)
    }

    @Test fun exceptionReleasesCapacityAndDoesNotPreventLaterWrites() {
        val worker = ManualExecutor()
        val failures = mutableListOf<String>()
        val events = mutableListOf<String>()
        val queue = ArchiveIoQueue(worker, 1) { failures += it.javaClass.simpleName }
        assertTrue(queue.offer { throw IllegalStateException("test") })
        assertFalse(queue.offer { events += "overflow" })
        worker.drain()
        assertEquals(listOf("IllegalStateException"), failures)
        assertTrue(queue.offer { events += "save" })
        queue.close { events += "close" }
        worker.drain()
        assertEquals(listOf("save", "close"), events)
    }
}
