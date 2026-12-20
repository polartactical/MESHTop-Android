package org.meshtop.android.ui.screens

import java.util.Locale

/**
 * Share only the current companion's reported position, never a cached contact
 * location or the phone's GPS. Plain text works with other MeshCore clients.
 */
internal fun radioLocationMessage(snapshot: RadioSnapshot, conversation: RadioConversation): String? {
    if (conversation.isChannel || !conversation.id.startsWith("d:") ||
        snapshot.stateName != "Connected" || snapshot.radioSession <= 0 ||
        snapshot.selfKey.isBlank() || !snapshot.hasSelfLocation) return null
    val lat = snapshot.selfLatitude
    val lon = snapshot.selfLongitude
    // Companion self-info uses (0, 0) as the unset sentinel.
    if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 ||
        lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
    return String.format(Locale.ROOT, "Radio location: %.4f, %.4f", lat, lon)
}

/** Append as a separate line without replacing selected or existing draft text. */
internal fun appendLocationToDraft(draft: String, location: String): DraftEdit? {
    val text = if (draft.isBlank()) location else "$draft\n$location"
    return if (text.length <= MAX_DRAFT_CHARS && validateComposer(text).canSend)
        DraftEdit(text, text.length) else null
}
