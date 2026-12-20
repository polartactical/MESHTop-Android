package org.meshtop.android.ui.screens

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private const val GROUPS_PREF = "named_favorite_groups_v1"

internal data class FavoriteGroupState(
    val overrides: Map<String, Boolean>,
    val groups: List<FavoriteGroup>,
    val error: String? = null
)

/**
 * Keep existing key -> Boolean overrides untouched on upgrade. The single
 * versioned JSON value is ignored by older clients and My Nodes. Group
 * membership and the legacy favorite flag are committed in one prefs edit.
 */
internal class FavoriteGroupStore(private val prefs: SharedPreferences) {
    fun read(): FavoriteGroupState {
        val values = prefs.all
        // Match the original map behavior even for a legacy non-full-key favorite.
        val overrides = values.mapNotNull { (key, value) ->
            (value as? Boolean)?.let { key to it }
        }.toMap()
        val raw = values[GROUPS_PREF] ?: return FavoriteGroupState(overrides, emptyList())
        return runCatching {
            require(raw is String)
            val root = JSONObject(raw)
            require(root.getInt("version") == 1)
            val array = root.getJSONArray("groups")
            require(array.length() <= MAX_FAVORITE_GROUPS)
            val groups = mutableListOf<FavoriteGroup>()
            var membershipCount = 0
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val id = item.getString("id")
                val name = item.getString("name")
                require(isFavoriteGroupId(id) && groups.none { it.id == id })
                require(name == name.trim() && favoriteGroupNameProblem(groups, name) == null)
                val keys = item.getJSONArray("members")
                require(keys.length() <= MAX_GROUP_MEMBERSHIPS - membershipCount)
                val members = linkedSetOf<String>()
                for (i in 0 until keys.length()) {
                    val key = keys.getString(i)
                    require(watchKey(key) == key && members.add(key))
                }
                membershipCount += members.size
                groups += FavoriteGroup(id, name, members)
            }
            FavoriteGroupState(overrides, groups)
        }.getOrElse {
            // Never overwrite unreadable group data with an empty list.
            FavoriteGroupState(overrides, emptyList(), "Favorite groups could not be read. Group editing is disabled to protect the saved data.")
        }
    }

    private fun save(groups: List<FavoriteGroup>, favorite: Pair<String, Boolean>? = null) {
        val array = JSONArray()
        groups.forEach { group ->
            array.put(JSONObject().put("id", group.id).put("name", group.name)
                .put("members", JSONArray().apply { group.members.sorted().forEach { put(it) } }))
        }
        val editor = prefs.edit().putString(GROUPS_PREF, JSONObject().put("version", 1).put("groups", array).toString())
        favorite?.let { (key, value) -> editor.putBoolean(key, value) }
        editor.apply()
    }

    fun create(name: String): Boolean {
        val state = read()
        if (state.error != null) return false
        val next = createFavoriteGroup(state.groups, UUID.randomUUID().toString(), name) ?: return false
        save(next)
        return true
    }

    fun edit(id: String, name: String, members: Set<String>): Boolean {
        val state = read()
        if (state.error != null) return false
        val next = editFavoriteGroup(state.groups, id, name, members) ?: return false
        save(next)
        return true
    }

    fun delete(id: String): Boolean {
        val state = read()
        if (state.error != null || state.groups.none { it.id == id }) return false
        save(state.groups.filterNot { it.id == id })
        return true
    }

    fun setMembership(rawKey: String, selectedIds: Set<String>): Boolean {
        val key = watchKey(rawKey) ?: return false
        val state = read()
        if (state.error != null) return false
        val next = setNodeFavoriteGroups(state.groups, key, selectedIds) ?: return false
        // Joining a named group also marks the node as a regular map favorite.
        save(next, if (selectedIds.isNotEmpty()) key to true else null)
        return true
    }

    fun setFavorite(rawKey: String, favorite: Boolean): Boolean {
        val key = watchKey(rawKey)
        if (key == null) {
            // Regular favorites existed before groups. Preserve that behavior for
            // legacy non-full-key entries, but never give them group membership.
            if (rawKey.isBlank() || rawKey == GROUPS_PREF) return false
            prefs.edit().putBoolean(rawKey, favorite).apply()
            return true
        }
        val state = read()
        if (state.error != null) return false
        val next = if (favorite) state.groups else setNodeFavoriteGroups(state.groups, key, emptySet()) ?: return false
        save(next, key to favorite)
        return true
    }
}
