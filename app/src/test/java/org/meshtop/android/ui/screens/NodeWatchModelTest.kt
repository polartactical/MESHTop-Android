package org.meshtop.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class NodeWatchModelTest {
    private val first = "a".repeat(64)
    private val second = "b".repeat(64)

    private fun advert(key: String = first, received: Long = 1000, id: Long = 1,
                       session: Long = 1, type: Int = 4) = HeardPacket(
        receivedAt = received, type = type, flood = false, hops = emptyList(),
        snr = 11.5, rssi = -61, id = id, key = key, name = "Test node",
        role = 1, hasLocation = false, latitude = 0.0, longitude = 0.0,
        channel = "", sender = "", sourceHash = -1, radioSession = session
    )

    private fun radio(vararg packets: HeardPacket, session: Long = 1) = RadioSnapshot(
        stateName = "Connected", heardPackets = packets.toList(), radioSession = session,
        selfKey = "c".repeat(64)
    )

    @Test fun exactAdvertAndContactTimestampStaySeparate() {
        val snap = radio(advert(), advert(second.take(12), received = 2000),
            advert(second, received = 2000, type = 2)).copy(
            contacts = listOf(RadioContact(first, "Contact", 2, true, lastAdvert = 9000),
                RadioContact(second, "Unlocated contact", 3, false))
        )
        val result = watchObservation(snap, NodeArchiveState())
        assertEquals(2, result.candidates.size)
        val a = result.candidates.first { it.key == first }
        assertEquals(1000L, a.lastHeardAt)
        assertEquals(9000L, a.lastContactAdvertAt)
        assertEquals(-61, a.latestSignal!!.rssi)
        assertTrue(a.currentContact)
        assertFalse(a.hasLocation)
        val b = result.candidates.first { it.key == second }
        assertEquals(0L, b.lastHeardAt)
        assertNull(b.latestSignal)
    }

    @Test fun noHistoricalReceptionAfterForget() {
        val snap = radio(advert(received = 500), advert(second, received = 1000)).copy(
            contacts = listOf(RadioContact(first, "Stale", 1, false, lastAdvert = 400))
        )
        val result = watchObservation(snap, NodeArchiveState(forgottenAt = mapOf(first to 600L)))
        assertEquals(listOf(second), result.candidates.map { it.key })
    }

    @Test fun samePacketDoesNotRefreshQuietWindow() {
        val monitor = WatchMonitor()
        val old = advert()
        val keys = setOf(first)
        val baseline = monitor.update(true, radio(old), keys, emptyMap(), 1000)
        assertEquals(WatchActivity.LISTENING, baseline.activity(first, 1000, 1))
        val repeat = monitor.update(true, radio(old), keys, emptyMap(), 61_000)
        assertEquals(WatchActivity.QUIET, repeat.activity(first, 61_000, 1))
        val fresh = advert(received = 2000, id = 2)
        val live = monitor.update(true, radio(old, fresh), keys, emptyMap(), 62_000)
        assertEquals(WatchActivity.RECENT, live.activity(first, 62_000, 1))
        assertEquals(WatchActivity.QUIET, live.activity(first, 122_000, 1))
    }

    @Test fun disconnectAndForegroundGapsPauseMonitoring() {
        val monitor = WatchMonitor()
        val keys = setOf(first)
        val snap = radio(advert())
        monitor.update(true, snap, keys, emptyMap(), 0)
        val paused = monitor.update(false, snap, keys, emptyMap(), 70_000)
        assertEquals(WatchActivity.PAUSED, paused.activity(first, 70_000, 1))
        val newWindow = monitor.update(true, snap, keys, emptyMap(), 200_000)
        assertEquals(WatchActivity.LISTENING, newWindow.activity(first, 200_000, 1))
        val disconnected = monitor.update(true, snap.copy(stateName = "Off"), keys, emptyMap(), 270_000)
        assertEquals(WatchActivity.PAUSED, disconnected.activity(first, 270_000, 1))
    }

    @Test fun newSessionRejectsOldSessionTrafficAndNewWatchStartsNow() {
        val monitor = WatchMonitor()
        val keys = setOf(first)
        monitor.update(true, radio(), keys, emptyMap(), 0)
        val reconnect = monitor.update(true, radio(advert(session = 1), session = 2),
            keys, emptyMap(), 120_000)
        assertEquals(WatchActivity.LISTENING, reconnect.activity(first, 120_000, 1))
        val more = monitor.update(true, radio(advert(session = 1, id = 5), session = 2),
            setOf(first, second), emptyMap(), 180_000)
        assertEquals(WatchActivity.QUIET, more.activity(first, 180_000, 1))
        assertEquals(WatchActivity.LISTENING, more.activity(second, 180_000, 1))
    }

    @Test fun watchedHistoryNeverRegressesToOlderContactData() {
        val watch = WatchedNode(first, "Saved", 2, 1000L, lastHeardAt = 5000L)
        val merged = mergeWatch(watch, WatchCandidate(first, "", 0,
            lastHeardAt = 1000L, lastContactAdvertAt = 2000L))
        assertEquals(5000L, merged.lastHeardAt)
        assertEquals(2000L, merged.lastContactAdvertAt)
        assertEquals("Saved", merged.name)
        assertEquals(2, merged.role)
    }
}
