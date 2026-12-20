package org.meshtop.android.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageComposerModelTest {
    @Test fun utf8LimitCountsBytesNotUtf16UnitsAndMatchesTrimmedPayload() {
        assertTrue(validateComposer("a".repeat(150)).canSend)
        assertFalse(validateComposer("a".repeat(151)).canSend)
        val accented = validateComposer("é".repeat(75))
        assertEquals(150, accented.bytes)
        assertTrue(accented.canSend)
        assertEquals(148, validateComposer("😀".repeat(37)).bytes)
        assertFalse(validateComposer("😀".repeat(38)).canSend)
        assertEquals(150, validateComposer("  " + "a".repeat(150) + "  ").bytes)
        assertTrue(validateComposer("  " + "a".repeat(150) + "  ").canSend)
        assertFalse(validateComposer("   ").canSend)
        assertFalse(validateComposer("hi\u0000there").canSend)
        assertFalse(validateComposer("\uD800").canSend)
        assertFalse(validateComposer("\uDC00").canSend)
    }

    @Test fun emojiInsertionReplacesSelectionWithoutBreakingSurrogatePairs() {
        val edit = insertIntoDraft("hello world", 6, 11, "👋")!!
        assertEquals("hello 👋", edit.text)
        assertEquals(edit.text.length, edit.cursor)
        val insidePair = insertIntoDraft("a😀b", 2, 2, "👍")!!
        assertEquals("a😀👍b", insidePair.text)
        val reverseSelection = insertIntoDraft("abc", 2, 1, "✅")!!
        assertEquals("a✅c", reverseSelection.text)
        assertNull(insertIntoDraft("a".repeat(MAX_DRAFT_CHARS), 0, 0, "x"))
    }

    @Test fun conversationDraftsAreScopedToLinkIdentityAndDestination() {
        val drafts = ConversationDraftBook(limit = 2)
        val a = DraftKey(1L, "radio1", "c:0", "Public")
        val b = DraftKey(1L, "radio1", "d:abc", "Peer")
        val newLink = a.copy(link = 2L)
        val otherRadio = a.copy(radioIdentity = "radio2")
        val otherChannel = a.copy(title = "Different channel")
        drafts.write(a, "first")
        drafts.write(b, "second")
        assertEquals("first", drafts.read(a))
        assertEquals("second", drafts.read(b))
        assertEquals("", drafts.read(newLink))
        assertEquals("", drafts.read(otherRadio))
        assertEquals("", drafts.read(otherChannel))
        drafts.write(a, "")
        assertEquals("", drafts.read(a))
        drafts.write(newLink, "new")
        drafts.write(otherRadio, "other")
        assertEquals("", drafts.read(b))
        assertEquals("new", drafts.read(newLink))
    }

    private fun message(status: Int, mine: Boolean = true, id: Long = 7L, link: Long = 2L) =
        RadioMessage("Me", "Test", 1234, mine, status, -1, attemptId = id, attemptLink = link)

    @Test fun retryRequiresFailedCurrentAttemptAndIsNotAutomaticForMissingReceipts() {
        val failed = message(4)
        assertTrue(canRetryMessage(failed, 2L, true, emptySet()))
        assertFalse(canRetryMessage(failed, 2L, false, emptySet()))
        assertFalse(canRetryMessage(failed, 3L, true, emptySet()))
        assertFalse(canRetryMessage(failed, 2L, true, setOf(7L)))
        assertFalse(canRetryMessage(message(4, id = 0L), 2L, true, emptySet()))
        assertFalse(canRetryMessage(message(4, mine = false), 2L, true, emptySet()))
        for (status in listOf(0, 1, 2, 3, 5)) {
            assertFalse(canRetryMessage(message(status), 2L, true, emptySet()))
        }
    }

    @Test fun deliveryLabelsDoNotTurnRelayOrUnknownStatusIntoDeliveryProof() {
        assertEquals("Acknowledged", deliveryDisplay(message(3), false).title)
        assertFalse(deliveryDisplay(message(3), true).title == "Acknowledged")
        assertEquals("Radio accepted", deliveryDisplay(message(2), true).title)
        assertTrue(deliveryDisplay(message(4), false).caution)
        assertTrue(deliveryDisplay(message(5), false).caution)
        assertEquals("Status unavailable", deliveryDisplay(message(0), false).title)
        assertEquals("Received", deliveryDisplay(message(0, mine = false), true).title)
    }
}
