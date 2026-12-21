package org.meshtop.android.ui.screens

/** Matches Companion::sendText's utf8Clip(text0, 150) client limit. */
internal const val MESSAGE_UTF8_LIMIT = 150
internal const val MAX_DRAFT_CHARS = 4096
internal const val MAX_CONVERSATION_DRAFTS = 64

internal data class ComposerValidation(val bytes: Int, val problem: String?) {
    val canSend: Boolean get() = problem == null
}

/** Reject embedded NUL and malformed UTF-16 before JNI converts the text. */
internal fun validateComposer(raw: String): ComposerValidation {
    val message = raw.trim()
    val bytes = message.toByteArray(Charsets.UTF_8).size
    var index = 0
    while (index < message.length) {
        val ch = message[index]
        if (ch == '\u0000') return ComposerValidation(bytes, "Message contains an unsupported NUL character.")
        if (Character.isHighSurrogate(ch)) {
            if (index + 1 >= message.length || !Character.isLowSurrogate(message[index + 1])) {
                return ComposerValidation(bytes, "Message contains an incomplete Unicode character.")
            }
            index += 2
        } else {
            if (Character.isLowSurrogate(ch)) return ComposerValidation(bytes, "Message contains an incomplete Unicode character.")
            index++
        }
    }
    return ComposerValidation(bytes, when {
        message.isBlank() -> "Enter a message."
        bytes > MESSAGE_UTF8_LIMIT -> "Message exceeds the $MESSAGE_UTF8_LIMIT-byte limit."
        else -> null
    })
}

internal data class DraftKey(val link: Long, val radioIdentity: String, val conversationId: String, val title: String,
    val historyId: String = conversationId)

/** In-memory, bounded, scoped to the actual link/destination. Never persisted as chat history. */
internal class ConversationDraftBook(private val limit: Int = MAX_CONVERSATION_DRAFTS) {
    init { require(limit > 0) }
    private val entries = linkedMapOf<DraftKey, String>()
    fun read(key: DraftKey): String = entries[key].orEmpty()
    fun write(key: DraftKey, text: String) {
        if (text.length > MAX_DRAFT_CHARS) return
        entries.remove(key)
        if (text.isNotEmpty()) entries[key] = text
        while (entries.size > limit) entries.remove(entries.keys.first())
    }
}

internal data class DraftEdit(val text: String, val cursor: Int)

internal fun insertIntoDraft(text: String, selectionStart: Int, selectionEnd: Int, insert: String): DraftEdit? {
    var start = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
    var end = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)
    fun splitsPair(at: Int): Boolean = at in 1 until text.length &&
        Character.isHighSurrogate(text[at - 1]) && Character.isLowSurrogate(text[at])
    if (start == end && splitsPair(start)) { start++; end++ }
    else {
        if (splitsPair(start)) start--
        if (splitsPair(end)) end++
    }
    if (text.length - (end - start) + insert.length > MAX_DRAFT_CHARS) return null
    return DraftEdit(text.substring(0, start) + insert + text.substring(end), start + insert.length)
}

internal fun canRetryMessage(message: RadioMessage, link: Long, connected: Boolean, retried: Set<Long>): Boolean =
    connected && link > 0 && message.mine && message.status == 4 &&
        message.attemptId > 0 && message.attemptLink == link && message.attemptId !in retried &&
        validateComposer(message.text).canSend

internal data class DeliveryDisplay(val title: String, val detail: String, val caution: Boolean = false)

/** Use only actual native states; a response/relay is never a channel delivery receipt. */
internal fun deliveryDisplay(message: RadioMessage, channel: Boolean): DeliveryDisplay {
    if (!message.mine) return DeliveryDisplay("Received", "Received by the companion. Hop data is shown only when reported.")
    return when (message.status) {
        1 -> DeliveryDisplay("Queued / sending", "Waiting for the connected radio to respond to the send request.")
        2 -> DeliveryDisplay("Radio accepted", if (channel) "Radio accepted the send; channel recipients do not provide individual delivery receipts."
            else "Radio accepted the send; recipient acknowledgment is not confirmed.")
        3 -> if (channel) DeliveryDisplay("Radio reported acknowledgment", "Channel recipient delivery cannot be established.")
            else DeliveryDisplay("Acknowledged", "The companion reported a direct-message delivery receipt.")
        4 -> DeliveryDisplay("Failed / uncertain", "The send request failed, timed out or was interrupted. The message may still have been transmitted.", true)
        5 -> DeliveryDisplay("No delivery receipt", "No receipt arrived in time. This does not prove the recipient missed the message.", true)
        else -> DeliveryDisplay("Status unavailable", "No reliable send or delivery status is available.", true)
    }
}
