package org.meshtop.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

internal data class LegacyChatState(
    val radioLabels: List<String> = emptyList(), val selected: String? = null,
    val conversations: List<RadioConversation> = emptyList(),
    val loading: Boolean = false, val error: String? = null
)

@Composable
internal fun LegacyChatHistoryDialog(state: LegacyChatState, onSelect: (String?) -> Unit, onDismiss: () -> Unit) {
    var selectedConversation by remember(state.selected) { mutableStateOf<String?>(null) }
    val conversation = state.conversations.firstOrNull { it.id == selectedConversation }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(conversation?.title ?: "Legacy history") },
        text = {
            LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                item { Text("Read-only archive from earlier versions. Radio identities were not verified; these messages are not merged into current chats.", fontSize = 12.sp) }
                if (state.loading) item { Text("Loading…") }
                state.error?.let { error -> item { Text(error, color = Color(0xFFFFB4AB)) } }
                if (!state.loading && state.error == null) {
                    when {
                        conversation != null -> {
                            if (conversation.messages.isEmpty()) item { Text("No messages") }
                            items(conversation.messages) { message ->
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(message.who + if (message.mine) " · outgoing" else "", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    if (message.timestamp > 0) Text(DateFormat.getDateTimeInstance().format(Date(message.timestamp)), fontSize = 10.sp)
                                    SelectionContainer { Text(message.text) }
                                    HorizontalDivider()
                                }
                            }
                        }
                        state.selected != null -> {
                            item { Text(state.selected, fontWeight = FontWeight.SemiBold) }
                            if (state.conversations.isEmpty()) item { Text("No saved conversations") }
                            items(state.conversations, key = { it.id }) { chat ->
                                TextButton(onClick = { selectedConversation = chat.id }, modifier = Modifier.fillMaxWidth()) { Text("${chat.title} · ${chat.messages.size} messages") }
                            }
                        }
                        else -> {
                            if (state.radioLabels.isEmpty()) item { Text("No legacy conversations") }
                            items(state.radioLabels) { label ->
                                TextButton(onClick = { onSelect(label) }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            if (selectedConversation != null || state.selected != null) TextButton(onClick = {
                if (selectedConversation != null) selectedConversation = null else onSelect(null)
            }) { Text("Back") }
        }
    )
}
