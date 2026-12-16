package org.meshtop.android.ui.screens

/**
 * The live companion is authoritative for a message's status, hop evidence,
 * unread count and title. Keep already observed history in arrival order and
 * append newly observed messages, even if a peer's clock is behind.
 */
internal fun mergeConversationHistory(
    saved: List<RadioConversation>,
    live: List<RadioConversation>
): List<RadioConversation> {
    data class Identity(val timestamp: Long, val who: String, val text: String, val mine: Boolean)
    fun key(message: RadioMessage) = Identity(message.timestamp, message.who, message.text, message.mine)
    val bySaved = saved.associateBy { it.id }
    val byLive = live.associateBy { it.id }
    return (bySaved.keys + byLive.keys).map { id ->
        val prior = bySaved[id]
        val current = byLive[id]
        if (current == null) {
            prior!!
        } else if (prior == null) {
            current
        } else {
            val messages = linkedMapOf<Identity, RadioMessage>()
            prior.messages.forEach { messages[key(it)] = it }
            current.messages.forEach { messages[key(it)] = it }
            val transcript = messages.values.toList()
            current.copy(messageCount = transcript.size, messages = transcript)
        }
    }.sortedWith(compareByDescending<RadioConversation> { it.isChannel }.thenBy { it.id })
}
