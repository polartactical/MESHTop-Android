package org.meshtop.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class RadioConfigurationTest {
    private val key = "a".repeat(64)
    private fun connected() = RadioSnapshot(
        stateName = "Connected", selfKey = key, radioSession = 1,
        radioConfig = RadioConfigSnapshot(valid = true, available = true, locationPolicy = 0,
            manualAdd = 0, maxChannels = 2, channelsReady = true)
    )

    @Test fun nameAndCoordinateBoundaries() {
        assertTrue(validRadioConfigName("a".repeat(31)))
        assertFalse(validRadioConfigName("a".repeat(32)))
        assertFalse(validRadioConfigName("é".repeat(16)))
        assertFalse(validRadioConfigName("bad\nname"))
        assertFalse(validRadioConfigName("\uD800"))
        assertEquals(90_000_000, radioCoordinate("90", 90))
        assertNull(radioCoordinate("90.000001", 90))
        assertNull(radioCoordinate("NaN", 90))
        assertEquals(-21_835_800, radioCoordinate("-21.8358", 180))
        assertEquals("#test-1", normalizedHashtag(" #TEST-1 "))
        assertNull(normalizedHashtag("bad hashtag"))
    }

    @Test fun locationPolicyAndHashCapabilities() {
        val radio = connected()
        val position = RadioConfigRequest(RadioConfigOperation.POSITION, first = 1, second = 2)
        assertTrue(position.validFor(radio))
        assertFalse(position.validFor(radio.copy(radioConfig = radio.radioConfig.copy(locationPolicy = 1))))
        val share = RadioConfigRequest(RadioConfigOperation.LOCATION_POLICY, first = 1)
        assertFalse(share.validFor(radio))
        assertTrue(share.validFor(radio.copy(hasSelfLocation = true, selfLatitude = 1.0, selfLongitude = 2.0)))
        val hash = RadioConfigRequest(RadioConfigOperation.PATH_HASH, first = 2)
        assertFalse(hash.validFor(radio))
        assertTrue(hash.validFor(radio.copy(radioConfig = radio.radioConfig.copy(pathHashMode = 0))))
    }

    @Test fun confirmationIsScopedToLiveIdentityAndConfiguration() {
        val radio = connected()
        assertTrue(sameRadioConfigTarget(radio, radio.copy(radioConfig = radio.radioConfig.copy(available = false))))
        assertFalse(sameRadioConfigTarget(radio, radio.copy(radioSession = 2)))
        assertFalse(sameRadioConfigTarget(radio, radio.copy(selfKey = "b".repeat(64))))
        assertFalse(sameRadioConfigTarget(radio, radio.copy(selfName = "Changed")))
        assertFalse(sameRadioConfigTarget(radio, radio.copy(channels = listOf(RadioChannel(0, "Public", 0, "token")))))
        assertFalse(RadioConfigRequest(RadioConfigOperation.CLOCK).validFor(radio.copy(stateName = "Connecting")))
        assertFalse(RadioConfigRequest(RadioConfigOperation.CLOCK).validFor(radio.copy(radioConfig = radio.radioConfig.copy(locked = true))))
    }

    @Test fun channelCapacityAndIdentityGuards() {
        val radio = connected().copy(channels = listOf(RadioChannel(0, "Public", 0, "token")))
        assertFalse(RadioConfigRequest(RadioConfigOperation.JOIN_PUBLIC).validFor(radio))
        assertTrue(RadioConfigRequest(RadioConfigOperation.JOIN_HASHTAG, "#test").validFor(radio))
        val remove = RadioConfigRequest(RadioConfigOperation.REMOVE_CHANNEL, first = 0)
        assertTrue(remove.validFor(radio))
        assertFalse(remove.validFor(radio.copy(radioConfig = radio.radioConfig.copy(channelsReady = false))))
        assertFalse(RadioConfigRequest(RadioConfigOperation.RENAME_CHANNEL, "Renamed", 0).validFor(radio))
        val full = radio.copy(channels = radio.channels + RadioChannel(1, "Private", 2, "other"))
        assertFalse(RadioConfigRequest(RadioConfigOperation.JOIN_HASHTAG, "#test").validFor(full))
        assertTrue(RadioConfigRequest(RadioConfigOperation.RENAME_CHANNEL, "Renamed", 1).validFor(full))
    }
}
