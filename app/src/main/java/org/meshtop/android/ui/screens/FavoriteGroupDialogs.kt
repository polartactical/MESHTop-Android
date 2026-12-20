package org.meshtop.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val GroupPanel = Color(0xFF192328)
private val GroupMuted = Color(0xFFB0C0C4)
private val GroupTeal = Color(0xFF39C6A5)
private val GroupError = Color(0xFFFFB4AB)

@Composable
internal fun FavoriteGroupsDialog(
    state: FavoriteGroupState,
    nodeNames: Map<String, String>,
    store: FavoriteGroupStore,
    onChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    var creating by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var deletingId by remember { mutableStateOf<String?>(null) }
    var deleteError by remember { mutableStateOf(false) }
    val editing = state.groups.firstOrNull { it.id == editingId }
    val deleting = state.groups.firstOrNull { it.id == deletingId }

    if (creating || editing != null) {
        FavoriteGroupEditor(
            groups = state.groups,
            group = editing,
            nodeNames = nodeNames,
            onDismiss = { creating = false; editingId = null },
            onSave = { name, members ->
                val saved = if (creating) store.create(name) else
                    editing?.let { store.edit(it.id, name, members) } ?: false
                if (saved) {
                    creating = false
                    editingId = null
                    onChanged()
                }
                saved
            }
        )
    } else if (deleting != null) {
        AlertDialog(
            onDismissRequest = { deletingId = null },
            containerColor = GroupPanel,
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Delete favorite group?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Delete ${deleting.name} and its ${deleting.members.size} memberships? Nodes, regular favorites and other groups will stay.")
                    if (deleteError) Text("Could not delete the group.", color = GroupError)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (store.delete(deleting.id)) {
                        deletingId = null
                        onChanged()
                    } else deleteError = true
                }) { Text("Delete", color = GroupError) }
            },
            dismissButton = { TextButton(onClick = { deletingId = null }) { Text("Cancel", color = GroupTeal) } }
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = GroupPanel,
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Favorite groups") },
            text = {
                LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("Create groups here. Assign nodes from their map marker details. A node can belong to more than one group.", color = GroupMuted, fontSize = 12.sp)
                    }
                    state.error?.let { error -> item { Text(error, color = GroupError, fontSize = 12.sp) } }
                    if (state.groups.isEmpty() && state.error == null) item { Text("No groups yet.", color = GroupMuted) }
                    items(state.groups, key = { it.id }) { group ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(group.name, fontWeight = FontWeight.SemiBold)
                            Text("${group.members.size} member(s)", color = GroupMuted, fontSize = 11.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(enabled = state.error == null, onClick = { editingId = group.id }) { Text("Edit", color = GroupTeal) }
                                TextButton(enabled = state.error == null, onClick = {
                                    deleteError = false
                                    deletingId = group.id
                                }) { Text("Delete", color = GroupError) }
                            }
                            HorizontalDivider(color = GroupMuted.copy(alpha = 0.25f))
                        }
                    }
                    if (state.groups.size >= MAX_FAVORITE_GROUPS) item {
                        Text("Group limit reached ($MAX_FAVORITE_GROUPS).", color = GroupMuted, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = { TextButton(enabled = state.error == null && state.groups.size < MAX_FAVORITE_GROUPS,
                onClick = { creating = true; editingId = null }) { Text("New group", color = GroupTeal) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Close", color = GroupMuted) } }
        )
    }
}

@Composable
private fun FavoriteGroupEditor(
    groups: List<FavoriteGroup>,
    group: FavoriteGroup?,
    nodeNames: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (String, Set<String>) -> Boolean
) {
    var name by remember(group?.id) { mutableStateOf(group?.name.orEmpty()) }
    var members by remember(group?.id) { mutableStateOf(group?.members.orEmpty()) }
    var saveError by remember(group?.id) { mutableStateOf(false) }
    val nameProblem = favoriteGroupNameProblem(groups, name, group?.id)
    val originalMembers = remember(group) {
        group?.members.orEmpty().sortedWith(compareBy<String> { nodeNames[it].orEmpty().lowercase() }.thenBy { it })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = GroupPanel,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text(if (group == null) "New favorite group" else "Edit favorite group") },
        text = {
            LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    OutlinedTextField(value = name,
                        onValueChange = { if (it.length <= MAX_GROUP_NAME_LENGTH) { name = it; saveError = false } },
                        label = { Text("Group name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        isError = name.isNotBlank() && nameProblem != null)
                    if (name.isNotBlank()) nameProblem?.let { Text(it, color = GroupError, fontSize = 11.sp) }
                    if (saveError) Text("Could not save changes.", color = GroupError, fontSize = 12.sp)
                }
                if (group != null) {
                    item { Text("Uncheck members to remove them from this group. Regular favorites are kept.", color = GroupMuted, fontSize = 12.sp) }
                    if (originalMembers.isEmpty()) item { Text("No members yet.", color = GroupMuted, fontSize = 12.sp) }
                    items(originalMembers, key = { it }) { key ->
                        GroupCheckRow(
                            title = nodeNames[key]?.takeIf { it.isNotBlank() } ?: "Node ${key.take(12)}",
                            subtitle = key.take(12) + if (nodeNames[key].isNullOrBlank()) " · not currently named" else "",
                            checked = key in members,
                            onChecked = { checked -> members = if (checked) members + key else members - key; saveError = false }
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = nameProblem == null, onClick = {
            if (!onSave(name, members)) saveError = true
        }) { Text("Save", color = GroupTeal) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = GroupMuted) } }
    )
}

@Composable
internal fun NodeFavoriteGroupsDialog(
    nodeKey: String,
    nodeName: String,
    state: FavoriteGroupState,
    onSave: (Set<String>) -> Boolean,
    onManage: () -> Unit,
    onDismiss: () -> Unit
) {
    var selected by remember(nodeKey, state.groups) {
        mutableStateOf(state.groups.filter { nodeKey in it.members }.map { it.id }.toSet())
    }
    var saveError by remember(nodeKey) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = GroupPanel,
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = { Text("Favorite groups") },
        text = {
            LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item { Text(nodeName, fontWeight = FontWeight.SemiBold) }
                item { Text("Joining a group also adds the regular favorite star. Removing memberships keeps the star.", color = GroupMuted, fontSize = 12.sp) }
                state.error?.let { error -> item { Text(error, color = GroupError, fontSize = 12.sp) } }
                if (state.groups.isEmpty() && state.error == null) item { Text("Create a group first.", color = GroupMuted) }
                items(state.groups, key = { it.id }) { group ->
                    GroupCheckRow(group.name, "${group.members.size} member(s)", group.id in selected) { checked ->
                        selected = if (checked) selected + group.id else selected - group.id
                        saveError = false
                    }
                }
                if (saveError) item { Text("Could not save memberships. The group may have changed or the membership limit was reached.", color = GroupError, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            if (state.groups.isEmpty()) TextButton(enabled = state.error == null, onClick = onManage) { Text("Manage groups", color = GroupTeal) }
            else TextButton(enabled = state.error == null, onClick = { if (!onSave(selected)) saveError = true }) { Text("Save", color = GroupTeal) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = GroupMuted) } }
    )
}

@Composable
private fun GroupCheckRow(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = onChecked)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = GroupMuted, fontSize = 11.sp)
        }
    }
}
