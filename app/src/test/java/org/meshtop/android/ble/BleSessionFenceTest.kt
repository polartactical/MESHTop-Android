package org.meshtop.android.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleSessionFenceTest {
    @Test fun replacementRejectsEarlierCallbacksAndTimeouts() {
        val fence = BleSessionFence()
        val original = fence.begin()
        val replacement = fence.begin()
        assertNotEquals(original, replacement)
        assertFalse(fence.accepts(original))
        assertTrue(fence.accepts(replacement))
    }

    @Test fun closedAttemptCannotPublishEvenAfterNewAttemptStarts() {
        val fence = BleSessionFence()
        val first = fence.begin()
        fence.end()
        assertNull(fence.active)
        assertFalse(fence.accepts(first))
        val next = fence.begin()
        assertFalse(fence.accepts(first))
        assertTrue(fence.accepts(next))
        fence.end()
        assertFalse(fence.accepts(next))
    }

    @Test fun inactivityOnlyExpiresUnverifiedOrSyncingLinks() {
        assertFalse(companionHandshakeStalled(false, true, false, 60_000L))
        assertFalse(companionHandshakeStalled(true, true, false, 29_999L))
        assertTrue(companionHandshakeStalled(true, true, true, 30_000L))
        assertTrue(companionHandshakeStalled(true, false, false, 30_000L))
        assertFalse(companionHandshakeStalled(true, false, true, 120_000L))
    }

    @Test fun pumpKeepsActiveSyncFastAndSlowsOnlyWhenIdleOrRecovering() {
        assertEquals(40L, protocolPumpDelayMs(true, false, false))
        assertEquals(40L, protocolPumpDelayMs(true, true, false))
        assertEquals(250L, protocolPumpDelayMs(false, true, false))
        assertEquals(250L, protocolPumpDelayMs(true, false, true))
        assertEquals(1_000L, protocolPumpDelayMs(false, false, false))
    }
}
