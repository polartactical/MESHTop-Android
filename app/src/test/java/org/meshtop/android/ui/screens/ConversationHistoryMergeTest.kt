package org.meshtop.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class ConversationHistoryMergeTest {
    private val radioA = "a".repeat(64)
    private val radioB = "b".repeat(64)
    private val peer = "c".repeat(64)
    private val prefix = peer.take(12)
    private val historyId = "d:$peer"
    private val channelToken = "1".repeat(64)
    private fun msg(id: String, ts: Long, text: String, mine: Boolean = false, status: Int = 0,
        heardBy: Int = 0, unread: Boolean = !mine) =
        RadioMessage(if (mine) "me" else "peer", text, ts, mine, status, 0, heardBy,
            archiveId = id, unread = unread)
    private fun conv(vararg messages: RadioMessage, draft: String = "") =
        RadioConversation("d:$prefix", "Peer", false, messages.count { it.unread }, messages.size,
            messages.toList(), peerKey = peer, historyId = historyId, draft = draft)

    @Test fun replayPreservesReadStateAndNewArrivalsIncrementIt() {
        val prior = msg("a", 10000, "previous", unread = false)
        val arrival = msg("b", 100, "new")
        val saved = conv(prior, draft = "unfinished")
        val result = mergeConversationHistory(listOf(saved), listOf(conv(prior.copy(unread = true), arrival))).single()
        assertEquals(listOf(prior, arrival), result.messages)
        assertEquals(1, result.unread)
        assertEquals("unfinished", result.draft)
        val read = markLocalConversationRead(result)
        val replay = mergeConversationHistory(listOf(read), listOf(conv(prior, arrival))).single()
        assertEquals(0, replay.unread)
        assertEquals(2, replay.messageCount)
    }

    @Test fun liveDeliveryAndRelayEvidenceUpdateTheSameRow() {
        val before = msg("send1", 100, "hello", mine = true, status = 1)
        val after = before.copy(status = 3, heardByCount = 2, attemptId = 7, attemptLink = 2)
        val result = mergeConversationHistory(listOf(conv(before)), listOf(conv(after))).single()
        assertEquals(listOf(after), result.messages)
        assertEquals(0, result.unread)
        val frozen = persistentArchive(RadioChatArchive(radioA, conversations = listOf(result))).conversations.single().messages.single()
        assertEquals(3, frozen.status)
        assertEquals(2, frozen.heardByCount)
        assertEquals(0L, frozen.attemptId)
        assertEquals(0L, frozen.attemptLink)
        assertEquals(4, restoredMessage(before).status)
    }

    @Test fun clearRetainsDraftAndSuppressesPreviouslySeenRows() {
        val prior = msg("a", 1, "old")
        val archived = conv(prior, draft = "keep me")
        val cleared = clearLocalConversation(archived)
        assertEquals(emptyList<RadioMessage>(), cleared.messages)
        assertEquals("keep me", cleared.draft)
        assertEquals(0, cleared.unread)
        val newer = msg("b", 2, "new")
        val result = mergeConversationHistory(listOf(cleared), listOf(conv(prior, newer))).single()
        assertEquals(listOf(newer), result.messages)
        assertEquals("keep me", result.draft)
        assertEquals(1, result.unread)
    }

    @Test fun archiveTrimsOldestArrivalButDoesNotRestoreEvictedRows() {
        val all = (0..MAX_HISTORY_MESSAGES).map { msg("m$it", it.toLong(), "body") }
        val bounded = mergeConversationHistory(emptyList(), listOf(conv(*all.toTypedArray()))).single()
        assertEquals(MAX_HISTORY_MESSAGES, bounded.messages.size)
        assertEquals("m1", bounded.messages.first().archiveId)
        assertEquals(listOf("m0"), bounded.clearedIds)
        assertEquals(bounded, mergeConversationHistory(listOf(bounded), listOf(conv(*all.toTypedArray()))).single())
    }

    @Test fun outgoingSameTextAndClockAreDistinctButRadioReplayIsStable() {
        val conversation = conv()
        val incoming = msg("", 1000, "hello").copy(sentTimestamp = 1, senderIdentity = prefix, nativeSequence = 1)
        assertEquals(archiveMessageId("run1", conversation, incoming),
            archiveMessageId("run2", conversation, incoming.copy(who = "renamed", nativeSequence = 2)))
        val sent = incoming.copy(mine = true)
        assertNotEquals(archiveMessageId("run1", conversation, sent),
            archiveMessageId("run1", conversation, sent.copy(nativeSequence = 2)))
        assertNotEquals(archiveMessageId("run1", conversation, sent),
            archiveMessageId("run2", conversation, sent))
        assertNotEquals(archiveMessageId("run1", conversation, incoming.copy(sentTimestamp = 0)),
            archiveMessageId("run2", conversation, incoming.copy(sentTimestamp = 0)))
    }

    @Test fun radioNamesDoNotDefineIdentityAndAmbiguousPeerIsReadOnly() {
        assertEquals(radioA, chatRadioKey(RadioSnapshot(selfKey = radioA, selfName = "same")))
        assertEquals(radioB, chatRadioKey(RadioSnapshot(selfKey = radioB, selfName = "same")))
        assertNull(chatRadioKey(RadioSnapshot(selfName = "same")))
        assertNotEquals(conversationSelectionKey(radioA, historyId), conversationSelectionKey(radioB, historyId))
        val contact = RadioContact(peer, "Peer renamed", 1, false)
        val other = RadioContact(prefix + "d".repeat(52), "Other", 1, false)
        val snapshot = RadioSnapshot(contacts = listOf(contact))
        assertEquals("Peer renamed", currentChatTitle(conv(), snapshot))
        assertNull(currentChatTitle(conv(), snapshot.copy(contacts = listOf(contact, other))))
        assertEquals("u:$prefix", liveHistoryConversation(conv(), listOf(contact, other), emptyList())!!.historyId)
    }

    @Test fun channelReconfigurationCannotReuseOldDraftOrTranscript() {
        val raw = RadioConversation("c:0", "Public", true, 0, 1,
            listOf(msg("", 5, "hello").copy(sentTimestamp = 1, nativeSequence = 5)))
        val channel = RadioChannel(0, "Public", 0, channelToken)
        val original = RadioSnapshot(channels = listOf(channel), conversations = listOf(raw))
        val owners = mutableMapOf<Long, String>()
        val first = archiveLiveConversations("run", original, owners).single()
        val changed = original.copy(channels = listOf(channel.copy(historyToken = "2".repeat(64))))
        val second = archiveLiveConversations("run", changed, owners).single()
        assertNotEquals(first.historyId, second.historyId)
        assertEquals("Public", currentChatTitle(first, original))
        assertNull(currentChatTitle(first, changed))
        assertTrue(second.messages.isEmpty())
        assertEquals(2, mergeConversationHistory(listOf(first.copy(draft = "old draft")), listOf(second)).size)
        assertNull(liveHistoryConversation(raw, emptyList(), listOf(channel.copy(historyToken = ""))))
    }

    @Test fun shutdownBeforeLoadCompletesPreservesReadDraftAndSuppression() {
        val read = msg("read", 100, "previous", unread = false)
        val removed = msg("removed", 101, "cleared")
        val saved = RadioChatArchive(radioA, conversations = listOf(
            conv(read, draft = "unfinished").copy(clearedIds = listOf(removed.archiveId))))
        val fresh = msg("fresh", 102, "new").copy(nativeSequence = 9)
        val pending = RadioChatArchive(radioA, radioName = "Renamed", conversations = listOf(
            conv(read.copy(unread = true), removed, fresh)))
        val result = mergeShutdownArchive(saved, pending)
        val merged = result.conversations.single()
        assertEquals("Renamed", result.radioName)
        assertEquals("unfinished", merged.draft)
        assertEquals(listOf("read", "fresh"), merged.messages.map { it.archiveId })
        assertFalse(merged.messages.first().unread)
        assertEquals(1, merged.unread)
        assertEquals(0L, merged.messages.last().nativeSequence)
    }

    @Test(expected = IllegalArgumentException::class)
    fun shutdownCannotMergeDifferentRadios() {
        mergeShutdownArchive(RadioChatArchive(radioA), RadioChatArchive(radioB))
    }
}
