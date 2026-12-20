package org.meshtop.android.ui.screens

import java.util.Locale
import java.util.UUID

internal const val MAX_FAVORITE_GROUPS = 32
internal const val MAX_GROUP_NAME_LENGTH = 48
internal const val MAX_GROUP_MEMBERSHIPS = 4096

internal data class FavoriteGroup(val id: String, val name: String, val members: Set<String> = emptySet())

internal fun isFavoriteGroupId(id: String): Boolean =
    runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

internal fun normalizedGroupFilter(value: Any?): Set<String> =
    (value as? Set<*>)?.filterIsInstance<String>()?.filter(::isFavoriteGroupId)
        ?.take(MAX_FAVORITE_GROUPS)?.toSet().orEmpty()

internal fun favoriteGroupNameProblem(groups: List<FavoriteGroup>, name: String, editingId: String? = null): String? {
    val trimmed = name.trim()
    return when {
        trimmed.isBlank() -> "Enter a group name."
        trimmed.length > MAX_GROUP_NAME_LENGTH -> "Use at most $MAX_GROUP_NAME_LENGTH characters."
        trimmed.any { it.isISOControl() } -> "Group names cannot contain control characters."
        groups.any { it.id != editingId && it.name.lowercase(Locale.ROOT) == trimmed.lowercase(Locale.ROOT) } ->
            "A group with that name already exists."
        editingId == null && groups.size >= MAX_FAVORITE_GROUPS -> "Group limit reached ($MAX_FAVORITE_GROUPS)."
        else -> null
    }
}

internal fun createFavoriteGroup(groups: List<FavoriteGroup>, id: String, name: String): List<FavoriteGroup>? {
    if (!isFavoriteGroupId(id) || groups.any { it.id == id } ||
        favoriteGroupNameProblem(groups, name) != null) return null
    return groups + FavoriteGroup(id, name.trim())
}

/** Manager edits may rename a group and remove existing memberships, but never add an unreviewed key. */
internal fun editFavoriteGroup(groups: List<FavoriteGroup>, id: String, name: String, members: Set<String>): List<FavoriteGroup>? {
    val group = groups.firstOrNull { it.id == id } ?: return null
    if (!group.members.containsAll(members) || favoriteGroupNameProblem(groups, name, id) != null) return null
    return groups.map { if (it.id == id) it.copy(name = name.trim(), members = members.toSet()) else it }
}

/** Membership edits refer only to the complete, normalized public key. */
internal fun setNodeFavoriteGroups(groups: List<FavoriteGroup>, rawKey: String, selectedIds: Set<String>): List<FavoriteGroup>? {
    val key = watchKey(rawKey) ?: return null
    if (!groups.map { it.id }.toSet().containsAll(selectedIds)) return null
    val next = groups.map { group ->
        group.copy(members = if (group.id in selectedIds) group.members + key else group.members - key)
    }
    return next.takeIf { it.sumOf { group -> group.members.size } <= MAX_GROUP_MEMBERSHIPS }
}

/** Multiple selected groups are a union. No selection means no group restriction. */
internal fun favoriteGroupMemberFilter(groups: List<FavoriteGroup>, selectedIds: Set<String>): Set<String>? {
    val selected = groups.filter { it.id in selectedIds }
    return if (selected.isEmpty()) null else selected.flatMap { it.members }.toSet()
}
