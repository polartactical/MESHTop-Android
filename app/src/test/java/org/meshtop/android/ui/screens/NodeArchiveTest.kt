package org.meshtop.android.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeArchiveTest {
    private fun contact(key: String = "AABB", time: Long = 1000L, favorite: Boolean = true,
                        located: Boolean = true) = RadioContact(
        key = key, name = "Test contact", type = 2, favorite = favorite,
        lastAdvert = time, hasLocation = located, latitude = 10.0, longitude = 20.0
    )

    private fun advert(key: String = "aabb", time: Long = 2000L,
                       latitude: Double = 11.0, longitude: Double = 21.0,
                       located: Boolean = true) = HeardPacket(
        receivedAt = time, type = 4, flood = false, hops = emptyList(),
        snr = 8.0, rssi = -70, id = time, key = key, name = "Test advert", role = 2,
        hasLocation = located, latitude = latitude, longitude = longitude,
        channel = "", sender = "", sourceHash = -1
    )

    private fun snapshot(contacts: List<RadioContact> = emptyList(),
                         packets: List<HeardPacket> = emptyList()) =
        RadioSnapshot(stateName = "Connected", contacts = contacts, heardPackets = packets)

    @Test fun duplicateKeysUseNewestLocationAndContactFavorite() {
        val record = locatedNodesFromSnapshot(snapshot(
            listOf(contact()), listOf(advert(), advert(time = 1500L, latitude = 12.0))
        )).single()
        assertEquals("aabb", record.key)
        assertEquals(11.0, record.latitude, 0.0)
        assertEquals(2000L, record.locationAt)
        assertEquals("Advert", record.source)
        assertEquals(2, record.role)
        assertEquals(true, record.radioFavorite)
    }

    @Test fun olderSnapshotCannotReplaceNewerCachedCoordinates() {
        val newer = locatedNodesFromSnapshot(snapshot(packets = listOf(advert()))).single()
        val older = locatedNodesFromSnapshot(snapshot(contacts = listOf(contact(favorite = false)))).single()
        val merged = mergeLocatedNode(newer, older)
        assertEquals(11.0, merged.latitude, 0.0)
        assertEquals(21.0, merged.longitude, 0.0)
        assertEquals(2000L, merged.locationAt)
        assertEquals("Advert", merged.source)
        assertEquals(false, merged.radioFavorite)
        assertFalse(prefersIncomingLocation(newer, older))
    }

    @Test fun olderAdvertDoesNotReplaceNewerContact() {
        val record = locatedNodesFromSnapshot(snapshot(
            listOf(contact(time = 3000L)), listOf(advert())
        )).single()
        assertEquals("Contact", record.source)
        assertEquals(10.0, record.latitude, 0.0)
        assertEquals(3000L, record.locationAt)
    }

    @Test fun invalidOrMissingCoordinatesAreNotStored() {
        val records = locatedNodesFromSnapshot(snapshot(
            contacts = listOf(contact(located = false)),
            packets = listOf(
                advert(key = "bad", latitude = Double.NaN),
                advert(key = "zero", latitude = 0.0, longitude = 0.0),
                advert(key = "out", latitude = 91.0),
                advert(key = " ", latitude = 11.0)
            )
        ))
        assertTrue(records.isEmpty())
    }

    @Test fun advertWithNoLocationCannotEraseAValidRecord() {
        val record = locatedNodesFromSnapshot(snapshot(
            listOf(contact()), listOf(advert(located = false))
        )).single()
        assertEquals("Contact", record.source)
        assertEquals(10.0, record.latitude, 0.0)
    }

    @Test fun disconnectedSnapshotDoesNotBecomeCurrentObservations() {
        assertTrue(locatedNodesFromSnapshot(
            snapshot(listOf(contact()), listOf(advert())).copy(stateName = "Off")
        ).isEmpty())
    }

    @Test fun advertUsesFavoriteFromContactWithoutCoordinates() {
        val record = locatedNodesFromSnapshot(snapshot(
            listOf(contact(located = false)), listOf(advert())
        )).single()
        assertEquals(true, record.radioFavorite)
        assertEquals("Advert", record.source)
    }
}
