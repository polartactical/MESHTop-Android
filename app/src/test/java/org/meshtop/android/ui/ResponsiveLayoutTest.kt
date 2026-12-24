package org.meshtop.android.ui

import org.junit.Assert.*
import org.junit.Test

class ResponsiveLayoutTest {
    @Test fun normalPortraitKeepsBottomNavigationAndFullTitle() {
        val result = appWindowLayout(393f, 800f, false, false, false, 1f)
        assertTrue(result.bottomBar)
        assertTrue(result.fullHeader)
        assertFalse(result.rail)
        assertFalse(result.compactMesh)
    }

    @Test fun compactPortraitRetainsSettingsCog() {
        val result = appWindowLayout(393f, 800f, false, false, true, 1f)
        assertTrue(result.compactHeader)
        assertFalse(result.fullHeader)
        assertTrue(result.bottomBar)
    }

    @Test fun landscapeAndWideTabletUseRail() {
        val landscape = appWindowLayout(740f, 340f, true, false, false, 1f)
        assertTrue(landscape.rail)
        assertTrue(landscape.compactMesh)
        assertFalse(landscape.bottomBar)
        assertFalse(landscape.fullHeader)
        assertTrue(appWindowLayout(720f, 1024f, false, false, false, 1f).rail)
    }

    @Test fun narrowMultiWindowDoesNotReserveRail() {
        val result = appWindowLayout(320f, 240f, true, false, false, 1f)
        assertFalse(result.rail)
        assertTrue(result.bottomBar)
        assertFalse(result.fullHeader)
        assertFalse(result.compactHeader)
    }

    @Test fun keyboardLeavesOnlyActivePage() {
        val result = appWindowLayout(740f, 155f, true, true, false, 1f)
        assertFalse(result.rail)
        assertFalse(result.bottomBar)
        assertFalse(result.fullHeader)
        assertFalse(result.compactHeader)
    }

    @Test fun largeTextUsesCompactHeaderAndActionMenu() {
        val root = appWindowLayout(393f, 800f, false, false, false, 1.8f)
        assertTrue(root.compactHeader)
        assertFalse(root.fullHeader)
        val chat = conversationWindowLayout(360f, 420f, false, 1.8f)
        assertTrue(chat.compactActions)
        assertTrue(chat.showHeader)
    }

    @Test fun tinyKeyboardViewportPrioritizesComposerButRestoresHeader() {
        val typing = conversationWindowLayout(650f, 110f, true, 1f)
        assertTrue(typing.veryCompact)
        assertTrue(typing.scrollComposer)
        assertFalse(typing.showHeader)
        val browsing = conversationWindowLayout(650f, 110f, false, 1f)
        assertTrue(browsing.showHeader)
        assertTrue(browsing.scrollComposer)
    }

    @Test fun ordinaryPortraitTypingKeepsConversationHeader() {
        val chat = conversationWindowLayout(360f, 350f, true, 1f)
        assertTrue(chat.showHeader)
        assertFalse(chat.veryCompact)
        assertFalse(chat.scrollComposer)
        assertFalse(chat.compactActions)
    }
}
