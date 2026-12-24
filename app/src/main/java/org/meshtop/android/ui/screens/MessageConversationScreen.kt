package org.meshtop.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import org.meshtop.android.ui.conversationWindowLayout

private val ChatPanel = Color(0xFF192328)
private val ChatTeal = Color(0xFF39C6A5)
private val ChatMuted = Color(0xFFB0C0C4)
private val ChatAmber = Color(0xFFFFB45C)

@Composable
internal fun MessageConversationScreen(
    conversation: RadioConversation,
    snapshot: RadioSnapshot,
    vm: RadioViewModel,
    imeVisible: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val connected = snapshot.stateName == "Connected" && conversation.sendAvailable
    val key = DraftKey(snapshot.radioSession, snapshot.historyRadioKey,
        conversation.id, conversation.title, conversation.historyId)
    var field by remember(snapshot.historyRadioKey, conversation.historyId) {
        val text = conversation.draft
        mutableStateOf(TextFieldValue(text, TextRange(text.length)))
    }
    LaunchedEffect(snapshot.historyRadioKey, conversation.historyId, conversation.unread) {
        if (conversation.unread > 0) vm.markRead(snapshot.historyRadioKey, conversation.historyId)
    }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var emojiOpen by remember(key) { mutableStateOf(false) }
    var locationPreview by remember(key) { mutableStateOf<String?>(null) }
    val locationMessage = if (connected) radioLocationMessage(snapshot, conversation) else null
    var historyMenu by remember(key) { mutableStateOf(false) }
    var confirmClear by remember(key) { mutableStateOf(false) }
    var actionMessage by remember(key) { mutableStateOf<RadioMessage?>(null) }
    var retryTarget by remember(key) { mutableStateOf<RadioMessage?>(null) }
    val retried by vm.retriedAttempts.collectAsState()
    val historyStatus by vm.historyStatus.collectAsState()
    val validation = remember(field.text) { validateComposer(field.text) }

    fun changeField(value: TextFieldValue) {
        if (value.text.length > MAX_DRAFT_CHARS) {
            error = "Draft is too large; enter a shorter section."
            return
        }
        if (value.text != field.text && !vm.writeDraft(key, value.text)) {
            error = "Could not save draft. Check the radio history or clear another draft."
            return
        }
        field = value
        error = null
    }
    fun insertText(text: String) {
        val edit = insertIntoDraft(field.text, field.selection.start, field.selection.end, text)
        if (edit == null) error = "Draft is too large; enter a shorter section."
        else changeField(TextFieldValue(edit.text, TextRange(edit.cursor)))
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var previousCount by remember(key) { mutableIntStateOf(0) }
    LaunchedEffect(key, conversation.messages.size) {
        val count = conversation.messages.size
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        val nearEnd = previousCount == 0 || lastVisible >= previousCount - 2
        if (count > 0 && nearEnd) {
            if (previousCount == 0) listState.scrollToItem(count - 1)
            else listState.animateScrollToItem(count - 1)
        }
        previousCount = count
    }
    // Keep the latest message in view if the user was at the bottom before
    // the keyboard or the multiline composer reduced the transcript height.
    // Never jump away from older history the user has deliberately scrolled to.
    LaunchedEffect(key, listState) {
        var previousHeight = 0
        var previousItems = 0
        var wasAtEnd = false
        snapshotFlow {
            val layout = listState.layoutInfo
            Triple(layout.viewportSize.height, layout.totalItemsCount, !listState.canScrollForward)
        }.collect { (height, items, atEnd) ->
            val shouldFollow = previousHeight > 0 && height in 1 until previousHeight &&
                items > 0 && previousItems == items && wasAtEnd && !atEnd && !listState.isScrollInProgress
            previousHeight = height
            previousItems = items
            wasAtEnd = atEnd
            if (shouldFollow) {
                listState.scrollToItem(items - 1)
                wasAtEnd = true
            }
        }
    }
    val showLatest by remember(listState, conversation.messages.size) {
        derivedStateOf {
            conversation.messages.isNotEmpty() &&
                (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) < conversation.messages.lastIndex
        }
    }

    // The resized app shell already accounts for the IME; the transcript
    // alone receives the remaining height above the fixed composer.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Capture the outer BoxWithConstraintsScope value before entering ColumnScope.
        val availableHeight = maxHeight
        val layout = conversationWindowLayout(maxWidth.value, availableHeight.value, imeVisible, LocalDensity.current.fontScale)
        val compact = layout.compact
        val veryCompact = layout.veryCompact
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 8.dp)) {
            if (layout.showHeader) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = ChatTeal) }
                Column(Modifier.weight(1f)) {
                    Text(conversation.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!veryCompact) Text(
                        (if (conversation.isChannel) "CHANNEL · SLOT ${conversation.id.removePrefix("c:")}" else "DIRECT MESSAGE") +
                            if (connected) "" else " · SAVED / OFFLINE",
                        color = ChatMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (!conversation.isChannel && !layout.compactActions) {
                    IconButton(
                        enabled = locationMessage != null,
                        onClick = { locationPreview = locationMessage }
                    ) {
                        Icon(Icons.Default.LocationOn,
                            contentDescription = if (locationMessage != null) "Insert radio location" else "Radio location unavailable",
                            tint = if (locationMessage != null) ChatTeal else ChatMuted)
                    }
                }
                if (showLatest && !layout.compactActions) IconButton(onClick = {
                    scope.launch { if (conversation.messages.isNotEmpty()) listState.animateScrollToItem(conversation.messages.lastIndex) }
                }) { Icon(Icons.Default.ArrowDownward, "Jump to latest message", tint = ChatTeal) }
                Box {
                    IconButton(onClick = { historyMenu = true }) {
                        Icon(Icons.Default.MoreVert, "Conversation options", tint = ChatTeal)
                    }
                    DropdownMenu(expanded = historyMenu, onDismissRequest = { historyMenu = false }) {
                        if (layout.compactActions && !conversation.isChannel) DropdownMenuItem(
                            text = { Text("Insert radio location") }, enabled = locationMessage != null,
                            onClick = { historyMenu = false; locationPreview = locationMessage }
                        )
                        if (layout.compactActions && showLatest) DropdownMenuItem(
                            text = { Text("Jump to latest message") },
                            onClick = {
                                historyMenu = false
                                scope.launch { if (conversation.messages.isNotEmpty()) listState.animateScrollToItem(conversation.messages.lastIndex) }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Clear local history") },
                            enabled = snapshot.historyCanClear && conversation.messages.isNotEmpty(),
                            onClick = { historyMenu = false; confirmClear = true }
                        )
                    }
                }
            }
            if (layout.showHeader && !veryCompact) HorizontalDivider(color = ChatPanel)
            if (conversation.messages.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("No messages yet.", color = ChatMuted, fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp)
                ) {
                    items(conversation.messages) { message ->
                        ConversationBubble(message, conversation.isChannel, onActions = { actionMessage = message })
                    }
                }
            }
            // In the smallest resized IME windows, the input and send action
            // take priority over transcript height. The byte count and any
            // validation issue remain reachable by scrolling this compact area.
            Column(
                Modifier.fillMaxWidth().then(if (layout.scrollComposer)
                    Modifier.heightIn(max = availableHeight).verticalScroll(rememberScrollState()) else Modifier),
                verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    IconButton(onClick = { emojiOpen = true }) {
                        Icon(Icons.Default.EmojiEmotions, "Insert emoji", tint = ChatTeal)
                    }
                    OutlinedTextField(
                        value = field,
                        onValueChange = ::changeField,
                        placeholder = { Text(if (connected) "Message" else "Draft (offline)") },
                        // The placeholder disappears after typing, so keep an accessible field name.
                        modifier = Modifier.weight(1f).semantics { contentDescription = if (connected) "Message" else "Offline draft" },
                        isError = field.text.isNotBlank() && !validation.canSend,
                        maxLines = if (veryCompact) 1 else if (compact) 2 else 3,
                        shape = RoundedCornerShape(14.dp)
                    )
                    IconButton(
                        enabled = connected && validation.canSend,
                        onClick = {
                            if (vm.sendDraft(key, field.text)) {
                                field = TextFieldValue("")
                                error = null
                                scope.launch {
                                    val count = listState.layoutInfo.totalItemsCount
                                    if (count > 0) listState.animateScrollToItem(count - 1)
                                }
                            } else error = "Could not queue message. Check the connection and destination."
                        }
                    ) {
                        Icon(Icons.Default.Send, "Send message", tint = if (connected && validation.canSend) ChatTeal else ChatMuted)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (veryCompact) Arrangement.End else Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    if (!veryCompact) Text(if (conversation.isChannel) "No individual channel receipt" else "Direct receipt required for acknowledgment",
                        modifier = Modifier.weight(1f), color = ChatMuted, fontSize = 9.sp, maxLines = 2)
                    Text("${validation.bytes}/$MESSAGE_UTF8_LIMIT UTF-8 bytes",
                        color = if (validation.bytes > MESSAGE_UTF8_LIMIT) ChatAmber else ChatMuted, fontSize = 10.sp)
                }
                val issue = error ?: historyStatus.takeIf { it.contains("failed") } ?: validation.problem?.takeIf { field.text.isNotBlank() }
                issue?.let { Text(it, color = ChatAmber, fontSize = 11.sp) }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear local conversation history?") },
            text = { Text("Remove saved messages and unread indicators for ${conversation.title} on this device? The draft, radio contacts and other conversations stay. This does not remove messages already held by the radio or other devices.") },
            confirmButton = { TextButton(onClick = {
                confirmClear = false
                if (!vm.clearConversation(snapshot.historyRadioKey, conversation.historyId)) {
                    error = "Could not clear history. Check local storage and try again."
                }
            }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }

    if (emojiOpen) EmojiPicker(onDismiss = { emojiOpen = false }, onSelect = {
        emojiOpen = false
        insertText(it)
    })

    locationPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = { locationPreview = null },
            title = { Text("Share radio location?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("To: ${conversation.title}", color = ChatTeal, fontWeight = FontWeight.SemiBold)
                    Text(preview, color = Color.White)
                    Text("This is the connected radio's reported position, not live phone GPS. Only share it with a recipient you trust. Nothing is sent until you tap Send.", color = ChatMuted, fontSize = 12.sp)
                    if (locationMessage != preview) Text("Radio location is no longer available or has changed. Reopen to review the latest position.", color = ChatAmber, fontSize = 12.sp)
                }
            },
            confirmButton = {
                TextButton(enabled = locationMessage == preview, onClick = {
                    val edit = appendLocationToDraft(field.text, preview)
                    if (edit == null) {
                        error = "Location does not fit the current message. Shorten the draft and try again."
                    } else {
                        changeField(TextFieldValue(edit.text, TextRange(edit.cursor)))
                    }
                    locationPreview = null
                }) { Text("Insert into draft") }
            },
            dismissButton = { TextButton(onClick = { locationPreview = null }) { Text("Cancel") } }
        )
    }

    // Re-resolve by native attempt ID so a status update while the dialog is open is reflected.
    actionMessage?.let { original ->
        val message = conversation.messages.firstOrNull { it.archiveId == original.archiveId } ?: original
        MessageActions(
            message = message, channel = conversation.isChannel,
            canRetry = canRetryMessage(message, snapshot.radioSession, connected, retried),
            alreadyRetried = message.attemptId > 0 && message.attemptLink == snapshot.radioSession && message.attemptId in retried,
            onDismiss = { actionMessage = null },
            onCopy = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("MeshHalla message", message.text))
                Toast.makeText(context, "Message copied", Toast.LENGTH_SHORT).show()
                actionMessage = null
            },
            onInsert = { insertText(message.text); actionMessage = null },
            onRetry = { retryTarget = message; actionMessage = null }
        )
    }
    retryTarget?.let { message ->
        AlertDialog(
            onDismissRequest = { retryTarget = null },
            title = { Text("Retry this message?") },
            text = { Text("This queues a new transmission. The original request may already have reached the recipient, so a duplicate is possible. The original entry remains in the conversation.") },
            confirmButton = { TextButton(onClick = {
                retryTarget = null
                if (!vm.retryMessage(key, message.attemptId, message.attemptLink)) {
                    error = "Retry unavailable: the connection or message state changed. You can still insert the text into a draft."
                } else {
                    error = null
                    scope.launch {
                        val count = listState.layoutInfo.totalItemsCount
                        if (count > 0) listState.animateScrollToItem(count - 1)
                    }
                }
            }) { Text("Retry") } },
            dismissButton = { TextButton(onClick = { retryTarget = null }) { Text("Cancel") } }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ConversationBubble(message: RadioMessage, channel: Boolean, onActions: () -> Unit) {
    val status = deliveryDisplay(message, channel)
    val time = remember(message.timestamp) {
        if (message.timestamp > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.timestamp)) else ""
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.mine) Arrangement.End else Arrangement.Start) {
        Surface(
            color = if (message.mine) Color(0xFF16483F) else ChatPanel,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.widthIn(max = 340.dp).combinedClickable(
                onClickLabel = "Message details", onLongClickLabel = "Message actions",
                onClick = onActions, onLongClick = onActions
            )
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (!message.mine && message.who.isNotBlank()) Text(message.who, color = ChatTeal, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Text(message.text, color = Color.White, fontSize = 14.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(time, color = ChatMuted, fontSize = 10.sp)
                    if (message.mine) Text(status.title, color = if (status.caution) ChatAmber else ChatTeal, fontSize = 10.sp)
                    else if (message.hops >= 0) Text("${message.hops} reported hops", color = ChatMuted, fontSize = 10.sp)
                }
                if (message.mine && channel && message.heardByCount > 0) {
                    Text("Heard ${message.heardByCount} repeater(s) relay", color = ChatTeal, fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun MessageActions(message: RadioMessage, channel: Boolean, canRetry: Boolean, alreadyRetried: Boolean,
    onDismiss: () -> Unit, onCopy: () -> Unit, onInsert: () -> Unit, onRetry: () -> Unit) {
    val status = deliveryDisplay(message, channel)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message details") },
        text = {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(message.who.ifBlank { if (message.mine) "You" else "Unknown sender" }, color = ChatTeal, fontWeight = FontWeight.Bold)
                if (message.timestamp > 0) Text(DateFormat.getDateTimeInstance().format(Date(message.timestamp)), color = ChatMuted, fontSize = 11.sp)
                Text(message.text, color = Color.White)
                Text("${message.text.toByteArray(Charsets.UTF_8).size} UTF-8 bytes", color = ChatMuted, fontSize = 11.sp)
                HorizontalDivider(color = ChatMuted.copy(alpha = 0.25f))
                Text(status.title, color = if (status.caution) ChatAmber else ChatTeal, fontWeight = FontWeight.SemiBold)
                Text(status.detail, fontSize = 12.sp)
                if (!message.mine && message.hops >= 0) Text("Reported hops: ${message.hops}", color = ChatMuted, fontSize = 11.sp)
                if (message.mine && channel && message.heardByCount > 0) {
                    Text("Relay evidence: ${message.heardByCount} repeater(s). Not proof of delivery to a channel member.", fontSize = 12.sp)
                }
                if (alreadyRetried) Text("A retry was already queued as a separate message.", color = ChatMuted, fontSize = 11.sp)
                else if (message.mine && message.status == 4 && !canRetry) {
                    Text("Direct retry is available only for an eligible failed attempt on the current link. You can insert the text into a draft and review the destination.", color = ChatMuted, fontSize = 11.sp)
                }
                TextButton(onClick = onCopy, modifier = Modifier.fillMaxWidth()) { Text("Copy message") }
                TextButton(onClick = onInsert, modifier = Modifier.fillMaxWidth()) { Text("Insert into draft") }
                if (canRetry) TextButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("Retry failed message") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

private val commonEmoji = listOf(
    "😀" to "Grin", "🙂" to "Smile", "😂" to "Laughing", "👍" to "Thumbs up", "👎" to "Thumbs down",
    "👌" to "OK", "🙏" to "Thank you", "👏" to "Clap", "🙌" to "Celebrate", "🤝" to "Handshake",
    "✅" to "Check mark", "❌" to "Cross", "⚠️" to "Warning", "❓" to "Question", "💡" to "Idea",
    "📡" to "Antenna", "📍" to "Location pin", "🗺️" to "Map", "🔋" to "Battery", "🔧" to "Tool",
    "☀️" to "Sun", "🌧️" to "Rain", "❄️" to "Snow", "🌬️" to "Wind", "🚗" to "Car",
    "🎉" to "Celebration", "⭐" to "Star", "💯" to "Hundred", "🇮🇸" to "Iceland flag", "👋" to "Wave"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmojiPicker(onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Insert emoji") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    commonEmoji.forEach { (emoji, name) ->
                        TextButton(onClick = { onSelect(emoji) }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = name }, contentPadding = PaddingValues(2.dp)) {
                            Text(emoji, fontSize = 23.sp, maxLines = 1)
                        }
                    }
                }
                Text("Emoji use multiple UTF-8 bytes. The keyboard's emoji input also works.", color = ChatMuted, fontSize = 11.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
