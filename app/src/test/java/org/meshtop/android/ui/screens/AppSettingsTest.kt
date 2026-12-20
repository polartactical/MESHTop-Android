package org.meshtop.android.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {
    @Test fun originalDefaultsArePreserved() {
        val p = readAppPreferences(emptyMap<String, Any>())
        assertTrue(p.map.nodes)
        assertTrue(p.map.repeaters)
        assertTrue(p.map.rooms)
        assertFalse(p.map.favoritesOnly)
        assertFalse(p.map.labels)
        assertTrue(p.map.routes)
        assertEquals(ALL_ROUTE_KINDS_MASK, p.map.routeKindMask)
        assertFalse(p.map.legend)
        assertFalse(p.map.diagnostics)
        assertTrue(p.map.favoriteGroupIds.isEmpty())
        assertFalse(p.compactHeader)
        assertFalse(p.keepScreenAwake)
        assertFalse(p.confirmConnectionActions)
        assertTrue(p.showRecentProtocolEvents)
        assertFalse(p.openSavedAnalytics)
    }

    @Test fun legacyNodeLabelChoiceSurvivesMigration() {
        val p = readAppPreferences(mapOf("show_node_names" to true))
        assertTrue(p.map.labels)
        assertTrue(p.map.nodes)
        assertTrue(p.map.routes)
        assertEquals(true, preferenceValues(p)["show_node_names"])
    }

    @Test fun changingPreferencesRoundTripsAllOwnedKeys() {
        val p = AppPreferences(
            map = MapDisplayPreferences(nodes = false, repeaters = false, rooms = false,
                favoritesOnly = true, labels = true, routes = false,
                routeKindMask = 1 shl RouteKind.TRACE.ordinal, legend = true, diagnostics = true,
                favoriteGroupIds = setOf("11111111-1111-4111-8111-111111111111")),
            compactHeader = true,
            keepScreenAwake = true,
            confirmConnectionActions = true,
            showRecentProtocolEvents = false,
            openSavedAnalytics = true
        )
        assertEquals(p, readAppPreferences(preferenceValues(p)))
    }

    @Test fun emptyRouteMaskIsAllowedAndUnknownBitsAreIgnored() {
        assertEquals(0, readAppPreferences(mapOf("route_kind_mask" to 0)).map.routeKindMask)
        assertEquals(ALL_ROUTE_KINDS_MASK, readAppPreferences(mapOf("route_kind_mask" to -1)).map.routeKindMask)
        assertEquals(0, readAppPreferences(mapOf("route_kind_mask" to (1 shl 30))).map.routeKindMask)
    }

    @Test fun malformedValuesFallBackWithoutDeletingOtherPreferences() {
        val p = readAppPreferences(mapOf("show_node_names" to "yes", "route_kind_mask" to "bad", "show_nodes" to 3))
        assertFalse(p.map.labels)
        assertTrue(p.map.nodes)
        assertEquals(ALL_ROUTE_KINDS_MASK, p.map.routeKindMask)
        val keys = preferenceValues(AppPreferences()).keys
        for (key in listOf("basemap", "quiet_minutes", "nodes", "retention_days", "watched_nodes")) {
            assertFalse(keys.contains(key))
        }
    }
}
