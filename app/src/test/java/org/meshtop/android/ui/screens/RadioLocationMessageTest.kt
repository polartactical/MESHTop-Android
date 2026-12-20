package org.meshtop.android.ui.screens

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioLocationMessageTest {
    private val direct = RadioConversation("d:0123456789ab", "Peer", false, 0, 0)
    private val live = RadioSnapshot(
        stateName = "Connected", selfKey = "0123456789abcdef", radioSession = 2L,
        hasSelfLocation = true, selfLatitude = 12.345678, selfLongitude = -45.678912
    )

    @Test fun formatsReportedCoordinatesAsPlainTextIndependentOfDeviceLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            assertEquals("Radio location: 12.3457, -45.6789", radioLocationMessage(live, direct))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun requiresLiveIdentifiedRadioWithValidLocationAndDirectDestination() {
        assertNull(radioLocationMessage(live.copy(stateName = "Off"), direct))
        assertNull(radioLocationMessage(live.copy(radioSession = 0L), direct))
        assertNull(radioLocationMessage(live.copy(selfKey = ""), direct))
        assertNull(radioLocationMessage(live.copy(hasSelfLocation = false), direct))
        assertNull(radioLocationMessage(live.copy(selfLatitude = Double.NaN), direct))
        assertNull(radioLocationMessage(live.copy(selfLongitude = Double.POSITIVE_INFINITY), direct))
        assertNull(radioLocationMessage(live.copy(selfLatitude = 91.0), direct))
        assertNull(radioLocationMessage(live.copy(selfLongitude = -181.0), direct))
        assertNull(radioLocationMessage(live.copy(selfLatitude = 0.0, selfLongitude = 0.0), direct))
        assertNull(radioLocationMessage(live, direct.copy(id = "c:0", isChannel = true)))
        assertNull(radioLocationMessage(live, direct.copy(id = "c:0")))
        assertNull(radioLocationMessage(live, direct.copy(isChannel = true)))
        assertTrue(radioLocationMessage(live.copy(selfLatitude = 0.0), direct) != null)
    }

    @Test fun appendsLocationWithoutReplacingDraftAndChecksUtf8Limit() {
        val location = radioLocationMessage(live, direct)!!
        assertEquals(DraftEdit(location, location.length), appendLocationToDraft("", location))
        val joined = "Hello 👋\n$location"
        assertEquals(DraftEdit(joined, joined.length), appendLocationToDraft("Hello 👋", location))
        val exact = "a".repeat(MESSAGE_UTF8_LIMIT - location.length - 1)
        val edit = appendLocationToDraft(exact, location)!!
        assertEquals(MESSAGE_UTF8_LIMIT, validateComposer(edit.text).bytes)
        assertNull(appendLocationToDraft(exact + "a", location))
        assertNull(appendLocationToDraft("é".repeat(75), location))
    }
}
