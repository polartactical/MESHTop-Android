package org.meshtop.android.ui.screens

import java.nio.ByteBuffer
import java.security.MessageDigest

internal const val MAX_HISTORY_MESSAGES = 500
internal const val MAX_HISTORY_SUPPRESSED = 2000

internal data class RadioChatArchive(
    val radioKey: String,
    val radioName: String = "",
    val conversations: List<RadioConversation> = emptyList()
)

/** A public-key identity is required: names and Bluetooth addresses are not identities. */
internal fun chatRadioKey(snapshot: RadioSnapshot): String? = watchKey(snapshot.selfKey)

internal fun conversationSelectionKey(radioKey: String, historyId: String): String =
    "$radioKey/$historyId"

/** Channels are scoped by the reported slot and name; DMs use the complete peer key when known. */
internal fun liveHistoryConversation(conversation: RadioConversation, contacts: List<RadioContact>,
    channels: List<RadioChannel>): RadioConversation? {
    val id = conversation.id
    if (conversation.isChannel) {
        val slot = id.takeIf { it.startsWith("c:") }?.removePrefix("c:")?.toIntOrNull() ?: return null
        if (slot !in 0..255) return null
        val channel = channels.singleOrNull { it.index == slot } ?: return null
        val token = watchKey(channel.historyToken) ?: return null
        return conversation.copy(title = channel.name, historyId = "c:$slot|${channel.name}|$token", peerKey = "", sendAvailable = false)
    }
    val prefix = id.takeIf { it.startsWith("d:") }?.removePrefix("d:")?.lowercase() ?: return null
    if (prefix.length != 12 || !prefix.all { it in '0'..'9' || it in 'a'..'f' }) return null
    val matches = contacts.mapNotNull { watchKey(it.key) }.distinct().filter { it.startsWith(prefix) }
    val peer = when (matches.size) {
        1 -> matches.single()
        0 -> watchKey(conversation.peerKey)?.takeIf { it.startsWith(prefix) }.orEmpty()
        else -> ""  // the wire prefix is ambiguous; keep it read-only
    }
    return conversation.copy(historyId = if (peer.isNotBlank()) "d:$peer" else "u:$prefix",
        peerKey = peer, sendAvailable = false)
}

private fun fingerprint(vararg parts: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val bytes = part.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

/**
 * A nonzero incoming radio timestamp + wire sender + body identifies replays.
 * An outgoing attempt or zero-timestamp receipt instead uses a process run
 * and distinct native sequence: no global MeshCore message UUID is available.
 */
internal fun archiveMessageId(runId: String, conversation: RadioConversation, message: RadioMessage): String {
    if (!message.mine && message.sentTimestamp > 0) {
        val sender = if (conversation.isChannel) message.who else
            message.senderIdentity.ifBlank { conversation.id }
        return fingerprint("rx", message.sentTimestamp.toString(), sender, message.text)
    }
    if (message.nativeSequence > 0) return fingerprint("local", runId, message.nativeSequence.toString())
    return fingerprint("fallback", runId, message.timestamp.toString(), message.who, message.text, message.mine.toString())
}

internal fun archiveLiveConversations(runId: String, live: RadioSnapshot,
    sequenceOwners: MutableMap<Long, String>): List<RadioConversation> {
    // The native transcript can retain old rows if a channel or resolved peer
    // changes mid-link. Never reassign an observed sequence to a new destination.
    val presentSequences = live.conversations.flatMap { it.messages }.map { it.nativeSequence }.toSet()
    sequenceOwners.keys.retainAll(presentSequences)
    return live.conversations.mapNotNull { raw ->
        val conversation = liveHistoryConversation(raw, live.contacts, live.channels) ?: return@mapNotNull null
        val messages = conversation.messages.filter { message ->
            val seq = message.nativeSequence
            if (seq <= 0) true else sequenceOwners.getOrPut(seq) { conversation.historyId } == conversation.historyId
        }.takeLast(MAX_HISTORY_MESSAGES).map { message ->
            message.copy(archiveId = archiveMessageId(runId, conversation, message), unread = !message.mine)
        }
        conversation.copy(messages = messages)
    }
}

private fun normalizeTranscript(conversation: RadioConversation, messages: List<RadioMessage>,
    suppressed: List<String> = conversation.clearedIds): RadioConversation {
    val overflow = (messages.size - MAX_HISTORY_MESSAGES).coerceAtLeast(0)
    val kept = messages.drop(overflow)
    val nextSuppressed = (suppressed + messages.take(overflow).map { it.archiveId }).distinct().takeLast(MAX_HISTORY_SUPPRESSED)
    return conversation.copy(messages = kept, messageCount = kept.size,
        unread = kept.count { it.unread && !it.mine }, clearedIds = nextSuppressed, sendAvailable = false)
}

/**
 * Merge by explicit archive ID, never UI text alone or native unread totals.
 * Preserve the local read flag and draft on replay. Live evidence updates a
 * row without moving its arrival-order position or counting it twice.
 */
internal fun mergeConversationHistory(saved: List<RadioConversation>, live: List<RadioConversation>): List<RadioConversation> {
    val result = saved.associateBy { it.historyId }.toMutableMap()
    for (current in live) {
        if (current.historyId.isBlank()) continue
        val prior = result[current.historyId]
        val suppressed = (prior?.clearedIds.orEmpty() + current.clearedIds).distinct().takeLast(MAX_HISTORY_SUPPRESSED)
        val hidden = suppressed.toSet()
        val byMessage = linkedMapOf<String, RadioMessage>()
        prior?.messages?.forEach { if (it.archiveId !in hidden) byMessage[it.archiveId] = it }
        current.messages.forEach { incoming ->
            if (incoming.archiveId.isBlank() || incoming.archiveId in hidden) return@forEach
            val before = byMessage[incoming.archiveId]
            // A replay may supply a new display name or more relay evidence.
            byMessage[incoming.archiveId] = if (before == null) incoming.copy(unread = !incoming.mine)
            else incoming.copy(unread = before.unread, heardByCount = maxOf(before.heardByCount, incoming.heardByCount))
        }
        result[current.historyId] = normalizeTranscript(current.copy(draft = prior?.draft ?: current.draft),
            byMessage.values.toList(), suppressed)
    }
    return result.values.sortedWith(compareByDescending<RadioConversation> { it.isChannel }
        .thenBy { it.id }.thenBy { it.historyId })
}

internal fun clearLocalConversation(conversation: RadioConversation): RadioConversation =
    normalizeTranscript(conversation, emptyList(),
        (conversation.clearedIds + conversation.messages.map { it.archiveId }).distinct().takeLast(MAX_HISTORY_SUPPRESSED))

internal fun markLocalConversationRead(conversation: RadioConversation): RadioConversation =
    conversation.copy(unread = 0, messages = conversation.messages.map { if (it.unread) it.copy(unread = false) else it })

/** Runtime native IDs must never be reused to retry a restored message. */
internal fun persistentArchive(archive: RadioChatArchive): RadioChatArchive = archive.copy(
    conversations = archive.conversations.map { conversation ->
        conversation.copy(sendAvailable = false, messages = conversation.messages.map {
            it.copy(attemptId = 0, attemptLink = 0, nativeSequence = 0, sentTimestamp = 0, senderIdentity = "")
        })
    }
)

internal fun restoredMessage(message: RadioMessage): RadioMessage =
    if (message.mine && message.status == 1) message.copy(status = 4) else message

/** Current contact/slot proof is required even when a cached conversation exists. */
internal fun currentChatTitle(conversation: RadioConversation, live: RadioSnapshot): String? {
    if (conversation.isChannel) {
        val slot = conversation.id.removePrefix("c:").toIntOrNull() ?: return null
        val current = live.channels.singleOrNull { it.index == slot } ?: return null
        val token = watchKey(current.historyToken) ?: return null
        return current.name.takeIf { conversation.historyId == "c:$slot|$it|$token" }
    }
    val peer = watchKey(conversation.peerKey) ?: return null
    val prefix = conversation.id.removePrefix("d:")
    if (prefix.length != 12 || !peer.startsWith(prefix) || conversation.historyId != "d:$peer") return null
    val contact = live.contacts.singleOrNull { it.key.startsWith(prefix, ignoreCase = true) } ?: return null
    return contact.name.takeIf { watchKey(contact.key) == peer && contact.type == 1 }
}

/** A profile may still be loading at teardown. Merge only with the full-key
 * archive loaded successfully on the finalizer; never overwrite unread data. */
internal data class HistoryShutdownEntry(val archive: RadioChatArchive, val loaded: Boolean)
internal data class HistoryShutdown(val entries: List<HistoryShutdownEntry>, val recentKey: String?)

internal fun mergeShutdownArchive(saved: RadioChatArchive, pending: RadioChatArchive): RadioChatArchive {
    require(saved.radioKey == pending.radioKey)
    return persistentArchive(saved.copy(
        radioName = pending.radioName.ifBlank { saved.radioName },
        conversations = mergeConversationHistory(saved.conversations, pending.conversations)
    ))
}
