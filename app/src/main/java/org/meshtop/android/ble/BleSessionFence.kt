package org.meshtop.android.ble

/** Main-thread-owned generation fence for platform callbacks and timeout tasks. */
internal class BleSessionFence {
    private var sequence = 0L
    var active: Long? = null
        private set

    fun begin(): Long = (++sequence).also { active = it }

    fun accepts(token: Long): Boolean = active == token

    fun end() { active = null }
}

/** A responding radio may take longer than thirty seconds to finish a large sync. */
internal fun companionHandshakeStalled(
    linkReady: Boolean,
    syncing: Boolean,
    verifiedIdentity: Boolean,
    quietMs: Long
): Boolean = linkReady && (syncing || !verifiedIdentity) && quietMs >= 30_000L

/** Keep the live link responsive without waking four times a second when idle. */
internal fun protocolPumpDelayMs(linkReady: Boolean, transitioning: Boolean, recovering: Boolean): Long = when {
    recovering -> 250L
    linkReady -> 40L
    transitioning -> 250L
    else -> 1_000L
}
