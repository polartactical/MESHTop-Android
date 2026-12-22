package org.meshtop.android.ui.screens

import kotlin.math.roundToInt

/** Values mirror the native command outcomes. ACCEPTED is an OK response, not a read-back. */
enum class RadioConfigState {
    IDLE, PENDING, ACCEPTED, VERIFIED, REJECTED, TIMEOUT, DISCONNECTED, UNEXPECTED, MISMATCH,
    CLOCK_CURRENT, CLOCK_AHEAD, CLOCK_DIFFERENT
}

enum class RadioConfigOperation(val wireCode: Int, val label: String) {
    NAME(1, "Advertised name"), POSITION(2, "Stored radio position"),
    LOCATION_POLICY(3, "Advert location sharing"), CLOCK(4, "Radio clock"),
    AUTO_ADD(5, "Automatic contact adding"), PATH_HASH(6, "Path hash size"),
    JOIN_PUBLIC(7, "Join Public"), JOIN_HASHTAG(8, "Join hashtag"),
    REMOVE_CHANNEL(9, "Remove channel"), RENAME_CHANNEL(10, "Rename private channel")
}

data class RadioConfigSnapshot(
    val valid: Boolean = false,
    val available: Boolean = false,
    val locked: Boolean = false,
    val state: RadioConfigState = RadioConfigState.IDLE,
    val operation: RadioConfigOperation? = null,
    val errorCode: Int = -1,
    val model: String = "",
    val firmwareCode: Int = 0,
    val frequencyMHz: Double = 0.0,
    val bandwidthKHz: Double = 0.0,
    val spreadingFactor: Int = 0,
    val codingRate: Int = 0,
    val txPower: Int = 0,
    val maxTxPower: Int = 0,
    val locationPolicy: Int = -1,
    val manualAdd: Int = -1,
    val pathHashMode: Int = -1,
    val maxChannels: Int = 0,
    val channelsReady: Boolean = false,
    val clockSampleValid: Boolean = false,
    val clockRadioSeconds: Long = 0,
    val clockPhoneSeconds: Long = 0
) {
    // This is the sampled difference, not a continuously measured clock.
    val clockOffsetSeconds: Long? get() = if (clockSampleValid) clockRadioSeconds - clockPhoneSeconds else null
}

internal fun validRadioConfigName(value: String): Boolean {
    if (value.isBlank() || value.toByteArray(Charsets.UTF_8).size > 31) return false
    var index = 0
    while (index < value.length) {
        val char = value[index]
        if (char.isISOControl()) return false
        if (char.isHighSurrogate()) {
            if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) return false
            index += 2
        } else {
            if (char.isLowSurrogate()) return false
            index++
        }
    }
    return true
}

internal fun normalizedHashtag(input: String): String? {
    val value = "#" + input.trim().removePrefix("#").lowercase(java.util.Locale.ROOT)
    return value.takeIf { it.matches(Regex("#[a-z0-9_-]{1,30}")) }
}

internal fun radioCoordinate(value: String, limit: Int): Int? {
    val number = value.trim().toDoubleOrNull() ?: return null
    if (!number.isFinite() || number < -limit.toDouble() || number > limit.toDouble()) return null
    return (number * 1_000_000).roundToInt()
}

/** A confirmation is scoped to current values as well as the full verified radio identity.
 * Busy/polling status may change while the editor is open. Neither cached data nor a
 * different slot configuration may authorize a write.
 */
internal fun sameRadioConfigTarget(expected: RadioSnapshot, live: RadioSnapshot): Boolean =
    expected.radioSession > 0 && expected.radioSession == live.radioSession &&
        expected.selfKey.length == 64 && expected.selfKey == live.selfKey &&
        expected.selfName == live.selfName &&
        expected.hasSelfLocation == live.hasSelfLocation &&
        expected.selfLatitude == live.selfLatitude && expected.selfLongitude == live.selfLongitude &&
        expected.channels == live.channels &&
        expected.radioConfig.copy(available = false) == live.radioConfig.copy(available = false)

internal data class RadioConfigRequest(
    val operation: RadioConfigOperation, val text: String = "", val first: Int = 0, val second: Int = 0
) {
    fun validFor(snapshot: RadioSnapshot): Boolean {
        val cfg = snapshot.radioConfig
        if (snapshot.stateName != "Connected" || snapshot.selfKey.length != 64 ||
            !cfg.valid || !cfg.available || cfg.locked || cfg.state == RadioConfigState.PENDING) return false
        val channelsReady = cfg.channelsReady && cfg.maxChannels in 1..40
        val freeSlot = snapshot.channels.size < cfg.maxChannels
        val channel = snapshot.channels.singleOrNull { it.index == first }
        return when (operation) {
            RadioConfigOperation.NAME -> validRadioConfigName(text)
            RadioConfigOperation.POSITION -> cfg.locationPolicy == 0 &&
                first in -90_000_000..90_000_000 && second in -180_000_000..180_000_000
            RadioConfigOperation.LOCATION_POLICY -> cfg.locationPolicy in 0..1 && first in 0..1 &&
                (first == 0 || (snapshot.hasSelfLocation &&
                    snapshot.selfLatitude.isFinite() && snapshot.selfLongitude.isFinite() &&
                    snapshot.selfLatitude in -90.0..90.0 && snapshot.selfLongitude in -180.0..180.0))
            RadioConfigOperation.CLOCK -> true
            RadioConfigOperation.AUTO_ADD -> cfg.manualAdd in 0..1 && first in 0..1
            RadioConfigOperation.PATH_HASH -> cfg.pathHashMode in 0..2 && first in 1..3
            RadioConfigOperation.JOIN_PUBLIC -> channelsReady && freeSlot &&
                snapshot.channels.none { it.kind == 0 || it.name.equals("Public", ignoreCase = true) }
            RadioConfigOperation.JOIN_HASHTAG -> channelsReady && freeSlot && normalizedHashtag(text) == text &&
                snapshot.channels.none { it.name.equals(text, ignoreCase = true) }
            RadioConfigOperation.REMOVE_CHANNEL -> channelsReady && channel != null && channel.historyToken.isNotBlank()
            RadioConfigOperation.RENAME_CHANNEL -> channelsReady && channel != null && channel.kind == 2 &&
                channel.historyToken.isNotBlank() && validRadioConfigName(text) && !text.startsWith("#") &&
                snapshot.channels.none { it.index != first && it.name.equals(text, ignoreCase = true) }
        }
    }
}
