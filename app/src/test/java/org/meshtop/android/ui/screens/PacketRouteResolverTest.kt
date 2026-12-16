package org.meshtop.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class PacketRouteResolverTest {
    private val nodes = RouteDemo.nodes
    private val receiver = RouteDemo.receiver
    private val now = RouteDemo.now
    private val keys = nodes.map { it.key }.toSet()
    private val advert = RouteDemo.packets.first()

    private fun resolve(vararg packets: HeardPacket, locations: List<LocatedNodeRecord> = nodes,
        identities: Set<String> = keys, rx: RoutePoint? = receiver, time: Long = now,
        cutoffs: Map<String, Long> = emptyMap()) =
        resolvePacketRoutes(packets.toList(), locations, identities, rx, time, cutoffs)

    @Test fun fullFloodPreservesHopOrderAndReceiver() {
        val route = resolve(advert).routes.single()
        assertTrue(route.complete)
        assertEquals(RouteKind.ADVERT, route.kind)
        assertEquals(listOf(nodes[0].key, nodes[1].key, nodes[2].key, receiver.key),
            route.segments.single().map { it.key })
    }

    @Test fun missingMiddleHopNeverBridgesGap() {
        val result = resolve(advert.copy(hops = listOf("b201", "ff", "c301")))
        val route = result.routes.single()
        assertFalse(route.complete)
        assertEquals(1, result.missingHops)
        assertEquals(listOf(listOf(nodes[0].key, nodes[1].key), listOf(nodes[2].key, receiver.key)),
            route.segments.map { segment -> segment.map { it.key } })
    }

    @Test fun ambiguousEvenIfOneCandidateIsUnlocated() {
        val result = resolve(advert.copy(hops = listOf("b2")), locations = nodes.filterNot {
            it.key.startsWith("b202")
        })
        assertEquals(1, result.ambiguousHops)
        assertEquals(1, result.unresolved)
        assertTrue(result.routes.isEmpty())
    }

    @Test fun missingReceiverRetainsOnlyKnownSenderAndHops() {
        val route = resolve(advert, rx = null).routes.single()
        assertFalse(route.complete)
        assertEquals(listOf(nodes[0].key, nodes[1].key, nodes[2].key), route.segments.single().map { it.key })
    }

    @Test fun directRoutedEmptyPathIsNotOneHopEvidence() {
        val result = resolve(advert.copy(flood = false, hops = emptyList()))
        assertEquals(1, result.unsupported)
        assertTrue(result.routes.isEmpty())
    }

    @Test fun zeroHopFloodWithKnownSenderAndReceiverIsComplete() {
        val route = resolve(advert.copy(hops = emptyList())).routes.single()
        assertTrue(route.complete)
        assertEquals(listOf(nodes[0].key, receiver.key), route.segments.single().map { it.key })
    }

    @Test fun unknownMessageSenderDoesNotBecomeInventedNode() {
        val route = resolve(advert.copy(type = 5, key = nodes[0].key, hops = listOf("b201"))).routes.single()
        assertFalse(route.complete)
        assertEquals(listOf(nodes[1].key, receiver.key), route.segments.single().map { it.key })
    }

    @Test fun duplicateSamplesRetainLatestAndExpire() {
        val latest = advert.copy(receivedAt = now)
        assertEquals(now, resolve(advert, latest).routes.single().receivedAt)
        val expired = resolve(latest, time = now + ROUTE_LIFETIME_MS)
        assertEquals(1, expired.expired)
        assertTrue(expired.routes.isEmpty())
    }

    @Test fun forgottenSenderIsNotRestoredByAnOldPacket() {
        val route = resolve(advert, cutoffs = mapOf(nodes[0].key to now)).routes.single()
        assertFalse(route.complete)
        assertEquals(nodes[1].key, route.segments.single().first().key)
    }

    @Test fun zeroCoordinatesAndOldConnectionCannotBeReceiverEvidence() {
        val snapshot = RadioSnapshot(stateName = "Connected", radioSession = 2,
            heardPackets = listOf(advert.copy(radioSession = 1), advert.copy(radioSession = 2)),
            selfKey = receiver.key, hasSelfLocation = true)
        assertEquals(1, currentSessionPackets(snapshot).size)
        assertNull(receiverFromSnapshot(snapshot))
        assertNull(receiverFromSnapshot(snapshot.copy(stateName = "Connecting",
            selfLatitude = receiver.latitude, selfLongitude = receiver.longitude)))
        assertEquals(receiver, receiverFromSnapshot(snapshot.copy(
            selfLatitude = receiver.latitude, selfLongitude = receiver.longitude)))
    }

    @Test fun demoHasCompletePartialAmbiguousAndUnsupportedExamples() {
        val result = resolvePacketRoutes(RouteDemo.packets, nodes, keys, receiver, now)
        assertEquals(2, result.routes.count { it.complete })
        assertEquals(4, result.routes.count { !it.complete })
        assertEquals(1, result.unresolved)
        assertEquals(1, result.unsupported)
        assertEquals(1, result.ambiguousHops)
        assertEquals(1, result.missingHops)
        assertEquals(RouteKind.values().toSet(), result.routes.map { it.kind }.toSet())
    }
}
