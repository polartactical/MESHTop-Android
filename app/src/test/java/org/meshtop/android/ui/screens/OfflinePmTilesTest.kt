package org.meshtop.android.ui.screens

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class OfflinePmTilesTest {
    private fun validHeader(): ByteArray {
        val bytes = ByteArray(PMTILES_HEADER_BYTES)
        "PMTiles".toByteArray(Charsets.US_ASCII).copyInto(bytes)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put(7, 3.toByte())
        b.putLong(8, 127); b.putLong(16, 20)
        b.putLong(24, 147); b.putLong(32, 20)
        b.putLong(40, 167); b.putLong(48, 0)
        b.putLong(56, 167); b.putLong(64, 300)
        b.putLong(72, 25)
        b.put(97, 2.toByte()); b.put(98, 1.toByte()); b.put(99, 2.toByte())
        b.put(100, 6.toByte()); b.put(101, 14.toByte())
        b.putInt(102, -105_000_000); b.putInt(106, 400_000_000)
        b.putInt(110, -104_000_000); b.putInt(114, 401_000_000)
        return bytes
    }

    @Test fun readsRasterV3Header() {
        val h = inspectRasterPmTiles(validHeader(), 467)
        assertEquals(6, h.minZoom)
        assertEquals(14, h.maxZoom)
        assertEquals(-10.5, h.west, 0.000001)
        assertEquals(40.1, h.north, 0.000001)
        assertEquals(25L, h.addressedTiles)
    }

    @Test fun rejectsVectorPacks() {
        val bytes = validHeader().apply { this[99] = 1 }
        assertThrows(IllegalArgumentException::class.java) { inspectRasterPmTiles(bytes, 467) }
    }

    @Test fun rejectsTruncatedFile() {
        assertThrows(IllegalArgumentException::class.java) { inspectRasterPmTiles(validHeader(), 200) }
    }

    @Test fun rejectsCorruptSectionWithoutOverflow() {
        val bytes = validHeader()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putLong(56, Long.MAX_VALUE - 3)
        assertThrows(IllegalArgumentException::class.java) { inspectRasterPmTiles(bytes, 467) }
    }

    @Test fun rejectsInvalidZoomAndBounds() {
        val bytes = validHeader().apply { this[100] = 15 }
        assertThrows(IllegalArgumentException::class.java) { inspectRasterPmTiles(bytes, 467) }
        val badBounds = validHeader()
        ByteBuffer.wrap(badBounds).order(ByteOrder.LITTLE_ENDIAN).putInt(110, -120_000_000)
        assertThrows(IllegalArgumentException::class.java) { inspectRasterPmTiles(badBounds, 467) }
    }

    @Test fun smallViewportCommandContainsBoundsAndZoom() {
        val command = visibleRegionPackCommand(-105.2, 40.0, -105.0, 40.2)
        assertNotNull(command)
        assertTrue(command!!.contains("--bbox=-105.200000,40.000000,-105.000000,40.200000"))
        assertTrue(command.contains("--zoom 6-14"))
    }

    @Test fun rejectsWorldOrWrappedViewport() {
        assertNull(visibleRegionPackCommand(-180.0, -80.0, 180.0, 80.0))
        assertNull(visibleRegionPackCommand(170.0, 30.0, -170.0, 35.0))
    }
}
