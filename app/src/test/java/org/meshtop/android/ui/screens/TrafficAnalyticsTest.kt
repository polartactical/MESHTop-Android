package org.meshtop.android.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficAnalyticsTest {
    private fun packet(
        seq: Long, at: Long, session: Long = 1L, type: Int = 4,
        flood: Boolean = false, hops: List<String> = emptyList(),
        rssi: Int = -80, snr: Double = 10.0
    ) = HeardPacket(
        receivedAt = at, type = type, flood = flood, hops = hops, snr = snr, rssi = rssi,
        id = 1234, key = "secretKey", name = "Node name", role = 1, hasLocation = true,
        latitude = 64.1, longitude = -21.8, channel = "privateChannel", sender = "privateSender",
        sourceHash = 2, radioSession = session, receptionSequence = seq
    )

    @Test fun snapshotsAreNotRecountedButIdenticalPacketIdsAreSeparateReceptions() {
        val recorder = TrafficRecorder()
        recorder.observe(1, true, 1000, emptyList())
        val a = packet(1, 1100)
        val b = packet(2, 1100) // same hash, same timestamp, different native reception
        val first = recorder.observe(1, true, 1200, listOf(a, b))!!
        assertEquals(2, first.observations.size)
        assertNull(recorder.observe(1, true, 1300, listOf(a, b)))
        val c = packet(3, 1300)
        val next = recorder.observe(1, true, 1400, listOf(b, c))!!
        assertEquals(listOf(1L, 2L, 3L), next.observations.map { it.sequence })
        assertEquals(0L, next.sequenceGaps)
    }

    @Test fun boundedHistoryReportsGapsAndEvictionsWithoutRecounting() {
        val recorder = TrafficRecorder(limit = 2)
        recorder.observe(1, true, 1000, emptyList())
        val samples = listOf(packet(2, 1200), packet(3, 1300), packet(5, 1500))
        val result = recorder.observe(1, true, 1600, samples)!!
        assertEquals(2L, result.sequenceGaps) // missing sequences 1 and 4
        assertEquals(1L, result.evicted)
        assertEquals(listOf(3L, 5L), result.observations.map { it.sequence })
        assertNull(recorder.observe(1, true, 1700, samples))
        val window = summarizeTraffic(result, TrafficPeriod.SESSION, 1800)
        assertEquals(1300L, window.start)
        assertEquals(2, window.buckets.sum())
    }

    @Test fun disconnectFreezesWindowAndNewLinkIgnoresRetainedOldPackets() {
        val recorder = TrafficRecorder()
        recorder.observe(1, true, 1000, emptyList())
        val old = packet(1, 1100)
        recorder.observe(1, true, 1100, listOf(old))
        val stopped = recorder.observe(1, false, 1500, listOf(old))!!
        assertEquals(1500L, stopped.endedAt!!)
        assertEquals(1500L, summarizeTraffic(stopped, TrafficPeriod.SESSION, 2000).end)
        val fresh = recorder.observe(2, true, 3000, listOf(old))!!
        assertTrue(fresh.observations.isEmpty())
        assertNull(fresh.endedAt)
        val newest = recorder.observe(2, true, 3100, listOf(old, packet(1, 3100, session = 2)))!!
        assertEquals(1, newest.observations.size)
        assertEquals(0L, newest.sequenceGaps)
    }

    @Test fun windowBoundariesRoutingAndSignalStatisticsAgreeWithExport() {
        val recorder = TrafficRecorder()
        recorder.observe(1, true, 1000, emptyList())
        val readings = listOf(
            packet(1, 1999), // just outside five minute window
            packet(2, 2000, type = 2, rssi = -100, snr = -2.0),
            packet(3, 40_000, type = 4, flood = true, rssi = -80, snr = 4.0),
            packet(4, 302_000, type = 5, flood = true, hops = listOf("ab"), rssi = -60, snr = 10.0)
        )
        val history = recorder.observe(1, true, 302_000, readings)!!
        val window = summarizeTraffic(history, TrafficPeriod.FIVE_MINUTES, 302_000)
        assertEquals(2000L, window.start)
        assertEquals(3, window.total)
        assertEquals(3, window.buckets.sum())
        assertEquals(1, window.buckets.first())
        assertEquals(1, window.buckets.last())
        assertEquals(mapOf(2 to 1, 4 to 1, 5 to 1), window.types)
        assertEquals(1, window.direct)
        assertEquals(1, window.floodNoHops)
        assertEquals(1, window.floodWithHops)
        val rssi = window.rssi!!
        assertEquals(-100.0, rssi.min, 0.0)
        assertEquals(-80.0, rssi.mean, 0.0)
        assertEquals(-60.0, rssi.max, 0.0)
        assertEquals(4.0, window.snr!!.mean, 0.0)
        val csv = trafficCsv(1, window)
        assertEquals(4, csv.trimEnd().lines().size)
        assertTrue(csv.contains("1,2,2000,2,direct,,-100,-2.0"))
        assertTrue(csv.contains("1,4,302000,5,flood,1,-60,10.0"))
        assertFalse(csv.contains("secretKey"))
        assertFalse(csv.contains("Node name"))
        assertFalse(csv.contains("privateChannel"))
        assertFalse(csv.contains("privateSender"))
    }

    @Test fun emptyWindowHasNoSignalStatistics() {
        val recorder = TrafficRecorder()
        val history = recorder.observe(1, true, 1000, emptyList())
        assertNotNull(history)
        val window = summarizeTraffic(history!!, TrafficPeriod.SESSION, 1000)
        assertEquals(0, window.total)
        assertEquals(0, window.buckets.sum())
        assertNull(window.snr)
        assertNull(window.rssi)
    }

    @Test fun archiveCallbackReceivesOnlyFreshReceptionsIncludingAfterClear() {
        val written = mutableListOf<Pair<Long, Long>>()
        val recorder = TrafficRecorder(limit = 2, onReceptions = { session, observations ->
            observations.forEach { written.add(session to it.sequence) }
        })
        recorder.observe(1, true, 1000, emptyList())
        val p1 = packet(1, 1100)
        val p2 = packet(2, 1200)
        val p3 = packet(3, 1300)
        recorder.observe(1, true, 1300, listOf(p1, p2, p3))
        assertEquals(listOf(1L to 1L, 1L to 2L, 1L to 3L), written)
        written.clear() // simulates deleting the persistent archive
        recorder.observe(1, true, 1400, listOf(p2, p3))
        assertTrue(written.isEmpty())
        recorder.observe(1, false, 1500, listOf(p2, p3))
        assertTrue(written.isEmpty())
        recorder.observe(2, true, 1600, listOf(p2, p3, packet(1, 1600, session = 2)))
        assertEquals(listOf(2L to 1L), written)
    }

    @Test fun savedTrafficWindowsKeepSeparateLinksAndUseInclusiveBoundaries() {
        val now = 10 * 86_400_000L
        val dayStart = now - 86_400_000L
        val weekStart = now - 7 * 86_400_000L
        fun row(run: String, sequence: Long, timestamp: Long, flood: Boolean = false) =
            SavedReception(archiveLinkId(run, 1), TrafficObservation(
                sequence, timestamp, 4, flood, if (flood) 2 else 0, -80, 9.5))
        val records = listOf(
            row("old-run", 1, weekStart - 1),
            row("old-run", 2, weekStart),
            row("old-run", 3, dayStart - 1),
            row("old-run", 4, dayStart),
            row("new-run", 1, now, true),
            row("new-run", 2, now + 1)
        )
        val day = savedTrafficWindow(records, SavedTrafficPeriod.ONE_DAY, now)
        val week = savedTrafficWindow(records, SavedTrafficPeriod.SEVEN_DAYS, now)
        assertEquals(2, day.summary.total)
        assertEquals(2, day.links)
        assertEquals(4, week.summary.total)
        assertEquals(4, week.summary.buckets.sum())
        assertEquals(1, day.summary.floodWithHops)
        assertEquals(1, day.summary.direct)
        assertFalse(archiveLinkId("old-run", 1) == archiveLinkId("new-run", 1))
        assertFalse(archiveLinkId("new-run", 1) == archiveLinkId("new-run", 2))
        val out = java.io.StringWriter()
        writeSavedTrafficCsv(out, day)
        val csv = out.toString()
        assertEquals(3, csv.trimEnd().lines().size)
        assertTrue(csv.contains("old-run:1,4,$dayStart,4,direct,,-80,9.5"))
        assertTrue(csv.contains("new-run:1,1,$now,4,flood,2,-80,9.5"))
    }
}
