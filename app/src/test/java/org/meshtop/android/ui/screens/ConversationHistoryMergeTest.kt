package org.meshtop.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class ConversationHistoryMergeTest {
    private val id = "d:123456789abc"
    private fun msg(ts: Long, text: String, mine: Boolean = false, status: Int = 0, heardBy: Int = 0) =
        RadioMessage(if (mine) "me" else "peer", text, ts, mine, status, 0, heardBy)
    private fun conv(vararg messages: RadioMessage, unread: Int = 0) =
        RadioConversation(id, "Peer", false, unread, messages.size, messages.toList())

    @Test fun liveStatusAndReadStateOverrideCache() {
        val before = msg(100L, "hello", mine = true, status = 1)
        val after = before.copy(status = 3, heardByCount = 2)
        val result = mergeConversationHistory(listOf(conv(before, unread = 1)), listOf(conv(after)))
            .single()
        assertEquals(listOf(after), result.messages)
        assertEquals(0, result.unread)
        assertEquals(1, result.messageCount)
    }

    @Test fun peerClockBehindDoesNotHideNewMessageAboveOlderHistory() {
        val prior = msg(10000L, "previous")
        val arrival = msg(100L, "new")
        val result = mergeConversationHistory(listOf(conv(prior)), listOf(conv(arrival, unread = 1))).single()
        assertEquals(listOf(prior, arrival), result.messages)
        assertEquals(1, result.unread)
        assertEquals(2, result.messageCount)
    }

    @Test fun reopeningLiveEmptyConversationPreservesSavedTranscript() {
        val prior = msg(100L, "saved")
        val result = mergeConversationHistory(listOf(conv(prior)), listOf(conv())).single()
        assertEquals(listOf(prior), result.messages)
        assertEquals(1, result.messageCount)
    }

    @Test fun distinctDirectionDoesNotCollapseMessages() {
        val incoming = msg(100L, "same").copy(who = "same")
        val outgoing = incoming.copy(mine = true)
        val result = mergeConversationHistory(listOf(conv(incoming)), listOf(conv(outgoing))).single()
        assertEquals(2, result.messages.size)
    }

    @Test fun storedOnlyConversationSurvivesWhenLiveListEmpty() {
        val saved = conv(msg(100L, "saved"))
        assertEquals(listOf(saved), mergeConversationHistory(listOf(saved), emptyList()))
    }
}
