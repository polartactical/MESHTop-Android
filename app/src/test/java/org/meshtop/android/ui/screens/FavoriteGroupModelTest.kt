package org.meshtop.android.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteGroupModelTest {
    private val aId = "11111111-1111-4111-8111-111111111111"
    private val bId = "22222222-2222-4222-8222-222222222222"
    private val cId = "33333333-3333-4333-8333-333333333333"
    private val nodeA = "a".repeat(64)
    private val nodeB = "b".repeat(64)
    private val nodeC = "c".repeat(64)

    @Test fun groupNamesAreTrimmedUniqueAndBounded() {
        val groups = createFavoriteGroup(emptyList(), aId, "  Repeaters  ")!!
        assertEquals("Repeaters", groups.single().name)
        assertNull(createFavoriteGroup(groups, bId, "REPEATERS"))
        assertNull(createFavoriteGroup(groups, bId, " "))
        assertNull(createFavoriteGroup(groups, bId, "a".repeat(MAX_GROUP_NAME_LENGTH + 1)))
        assertNull(createFavoriteGroup(groups, bId, "bad\nname"))
        assertNull(createFavoriteGroup(groups, "not-a-uuid", "Other"))
        assertNull(createFavoriteGroup(groups, aId, "Other"))
        assertNotNull(createFavoriteGroup(groups, bId, "Herbergi"))
        assertEquals("Repeaters", editFavoriteGroup(groups, aId, "Repeaters", emptySet())!!.single().name)
    }

    @Test fun multiGroupMembershipUsesOnlyCompleteNormalizedKey() {
        val groups = listOf(FavoriteGroup(aId, "One", setOf(nodeB)), FavoriteGroup(bId, "Two", setOf(nodeC)))
        val joined = setNodeFavoriteGroups(groups, nodeA.uppercase(), setOf(aId, bId))!!
        assertEquals(setOf(nodeA, nodeB), joined[0].members)
        assertEquals(setOf(nodeA, nodeC), joined[1].members)
        val removed = setNodeFavoriteGroups(joined, nodeA, setOf(bId))!!
        assertEquals(setOf(nodeB), removed[0].members)
        assertEquals(setOf(nodeA, nodeC), removed[1].members)
        assertEquals(groups, setNodeFavoriteGroups(joined, nodeA, emptySet()))
        assertNull(setNodeFavoriteGroups(groups, nodeA.take(12), setOf(aId)))
        assertNull(setNodeFavoriteGroups(groups, nodeA, setOf(cId)))
        assertNull(setNodeFavoriteGroups(groups, "x".repeat(64), setOf(aId)))
    }

    @Test fun unionAndEmptyGroupSemanticsAreDistinctFromAllNodes() {
        val groups = listOf(FavoriteGroup(aId, "One", setOf(nodeA, nodeB)),
            FavoriteGroup(bId, "Two", setOf(nodeB, nodeC)), FavoriteGroup(cId, "Empty"))
        assertNull(favoriteGroupMemberFilter(groups, emptySet()))
        assertEquals(setOf(nodeA, nodeB), favoriteGroupMemberFilter(groups, setOf(aId)))
        assertEquals(setOf(nodeA, nodeB, nodeC), favoriteGroupMemberFilter(groups, setOf(aId, bId)))
        assertEquals(emptySet<String>(), favoriteGroupMemberFilter(groups, setOf(cId)))
        assertNull(favoriteGroupMemberFilter(groups.filterNot { it.id == aId }, setOf(aId)))
    }

    @Test fun membershipLimitRejectsAdditionalNodesWithoutEvictingSavedMembers() {
        val members = (0 until MAX_GROUP_MEMBERSHIPS).map { it.toString(16).padStart(64, '0') }.toSet()
        val full = listOf(FavoriteGroup(aId, "Full", members))
        assertNull(setNodeFavoriteGroups(full, nodeA, setOf(aId)))
        assertEquals(members, full.single().members)
        assertNotNull(setNodeFavoriteGroups(full, members.first(), emptySet()))
    }

    @Test fun renameKeepsIdAndManagerCanRemoveButNotAddMembers() {
        val groups = listOf(FavoriteGroup(aId, "One", setOf(nodeA, nodeB)),
            FavoriteGroup(bId, "Two", setOf(nodeA)))
        val edited = editFavoriteGroup(groups, aId, "Renamed", setOf(nodeB))!!
        assertEquals(FavoriteGroup(aId, "Renamed", setOf(nodeB)), edited[0])
        assertEquals(groups[1], edited[1])
        assertNull(editFavoriteGroup(groups, aId, "Two", setOf(nodeA)))
        assertNull(editFavoriteGroup(groups, aId, "Renamed", setOf(nodeC)))
        assertTrue(normalizedGroupFilter(listOf(aId)).isEmpty())
        assertEquals(setOf(aId, bId), normalizedGroupFilter(setOf(aId, bId, 123, "bad")))
    }
}
