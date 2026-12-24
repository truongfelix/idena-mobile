package io.github.truongfelix.idenanode

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A profile's ✉: opens the conversation with an address, tells whether a message can be encrypted for it (true, false
 * when no public key is known, null while not looked up) and looks it up.
 */
class ChatAccess(val open: (String) -> Unit, val canReceive: (String) -> Boolean?, val lookUp: (String) -> Unit)

/** The profile's ✉ ([ChatAccess]); null where conversations cannot open. */
val LocalOpenChat = staticCompositionLocalOf<ChatAccess?> { null }

/** Why no message can be sent to [addresses]: no public key is known for them. */
fun noKeyText(addresses: List<String>, names: Map<String, String>): String =
    tp(R.plurals.socialb_no_key, addresses.size, addresses.joinToString(", ") { displayName(it, names) })

/** The people of a conversation as a title: their names, or short addresses. */
fun othersTitle(others: List<String>, names: Map<String, String>): String =
    others.joinToString(", ") { displayName(it, names) }


/**
 * The Messages tab: the conversations, the latest first, with what was not read; Requests (strangers) behind their
 * own line; first those only started ([SocialModel.startedChats]). The search finds conversations and people by name or
 * address, and messages by their words ([findMessages]): a person found opens a new conversation, a message its own.
 */
@Composable
fun MessagesList(model: SocialModel, modifier: Modifier) {
    val me = model.myAddress.orEmpty()
    val all = model.conversations
    var requests by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val waiting = all.count { it.isRequest }
    val searching = query.isNotBlank()
    val shown = if (searching) findConversations(all, query, model.names) else all.filter { it.isRequest == requests }
    // Searching, the people with no one-to-one conversation shown come after the conversations.
    // A name typed is also looked up in the profiles contract, and a message code pasted gives its account (its key
    // kept): anyone can be written to, followed or not.
    val coded = rememberMessageCodeAddress(model, query)
    val holder = rememberNameHolder(query)
    val people = if (!searching) emptyList() else {
        val withChat = shown.filter { !it.isGroup }.map { it.others.first() }.toSet()
        chatCandidates(query, model.people, all, me, model.names, coded ?: holder).filter { it !in withChat }
    }
    val started = if (searching || requests) emptyList() else model.startedChats
    // The messages found and what they were searched for, once the typing pauses; those found before stay until then.
    val found by produceState("" to emptyList<FoundMessage>(), query, all) {
        delay(200)
        value = query to withContext(Dispatchers.Default) { findMessages(all, query) }
    }
    val messagesFound = if (searching) found.second else emptyList()
    // The conversation about to be hidden ([HideChatDialog]).
    var hiding by remember { mutableStateOf<Conversation?>(null) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (requests) t(R.string.socialb_requests) else t(R.string.socialb_messages), Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        RoundSearchField(query, { query = it }, t(R.string.chat_search))
        PullRefresh(model.refreshing, model::refresh, model.messagesState, Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), state = model.messagesState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = POST_BUTTON_ROOM)) {
                if (!searching && (requests || waiting > 0)) item(key = "head") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (requests) LinkButton(t(R.string.socialb_back_to_conversations)) { requests = false }
                        else LinkButton(t(R.string.socialb_requests_count, waiting)) { requests = true }
                        if (requests) Text(
                            t(R.string.socialb_requests_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(started, key = { "started:$it" }) { key ->
                    val others = peopleOfConversation(key).split('-').filter { it != me }.ifEmpty { listOf(me) }
                    val outgoing = model.outgoing(key)
                    ConversationRow(
                        others, false, othersTitle(others, model.names), rowLine(null, others.size > 1, me, model.names, model.drafts.texts[key].orEmpty(), model.drafts.media[key], outgoing),
                        outgoing.lastOrNull()?.time, 0,
                    ) { model.open(SocialPage.Chat(key)) }
                }
                if (all.isEmpty() && started.isEmpty() && !searching && !requests && model.firstChatLoad) item(key = "none") { ConversationsPlaceholder(Modifier.padding(top = 8.dp)) }
                else if (shown.isEmpty() && people.isEmpty() && started.isEmpty() && messagesFound.isEmpty() && !(searching && found.first != query)) item(key = "none") {
                    EmptyNote(
                        when {
                            searching -> t(R.string.chat_nothing_found)
                            requests -> t(R.string.socialb_no_request)
                            model.cache?.messagesPending == true -> t(R.string.socialb_no_conversation_pending)
                            else -> t(R.string.socialb_no_conversation)
                        },
                    )
                }
                items(shown, key = { it.key }) { conversation ->
                    val unread = model.chats.store.unreadCount(conversation, me)
                    val names = model.chatNames(conversation.key)
                    val outgoing = model.outgoing(conversation.key)
                    val last = conversation.last
                    val line = if (last.kind.isEmpty()) rowLine(last, conversation.isGroup, me, names, model.drafts.texts[conversation.key].orEmpty(), model.drafts.media[conversation.key], outgoing)
                    else RowLine(groupEventText(last, previousKeyLine(conversation, last), me, names).lines().first())
                    ConversationRow(
                        conversation.others, conversation.group != null, model.chatTitle(conversation), line, outgoing.lastOrNull()?.time ?: last.time, unread,
                        pinned = conversation.key in model.chats.store.pinnedChats, muted = conversation.key in model.chats.store.mutedChats,
                        menu = { open, close -> ConversationMenu(model, conversation, unread > 0, open, close) { hiding = conversation } },
                    ) { model.open(SocialPage.Chat(conversation.key)) }
                }
                items(people, key = { "person:$it" }) { address -> PersonRow(address, model.names) { model.openChat(listOf(address)) } }
                if (messagesFound.isNotEmpty()) {
                    item(key = "found") { SectionTitle(t(R.string.socialb_messages), Modifier.padding(top = 8.dp)) }
                    items(messagesFound, key = { "found:${it.message.hash}" }) { hit ->
                        val chat = hit.conversation
                        val writer = if (hit.message.from == me) t(R.string.chat_you) else displayName(hit.message.from, model.chatNames(chat.key))
                        // With one person, the title says who writes, unless it is the account.
                        val line = if (chat.isGroup || hit.message.from == me) t(R.string.chat_row_from, writer, hit.line) else hit.line
                        ConversationRow(chat.others, chat.group != null, model.chatTitle(chat), RowLine(line), hit.message.time, 0) { model.openMessage(chat.key, hit.message.hash) }
                    }
                }
                // The way back to what was hidden, also from Social settings.
                val hidden = model.hiddenConversations.size
                if (!searching && !requests && hidden > 0) item(key = "hidden") {
                    LinkButton(tp(R.plurals.chat_hidden_count, hidden, hidden)) { model.open(SocialPage.HiddenChats) }
                }
            }
        }
    }
    hiding?.let { conversation -> HideChatDialog(onHide = { hiding = null; model.hideChat(conversation) }, onDismiss = { hiding = null }) }
}

/**
 * A conversation with [others] ([group]: one with a shared key): its [title], its [line], when (seconds), and how many are
 * not read; [pinned] at the top or [muted], it says so. A long press opens its [menu], given whether it is open and how to close it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    others: List<String>,
    group: Boolean,
    title: String,
    line: RowLine,
    time: Long?,
    unread: Int,
    pinned: Boolean = false,
    muted: Boolean = false,
    menu: (@Composable (Boolean, () -> Unit) -> Unit)? = null,
    onOpen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    val press = if (menu == null) Modifier.clickable(onClick = onOpen) else Modifier.combinedClickable(
        onLongClickLabel = t(R.string.chat_actions),
        onLongClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            menuOpen = true
        },
        onClick = onOpen,
    )
    Row(Modifier.fillMaxWidth().then(press).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // Under the row's start, beside the avatar pressed.
        if (menu != null) Box { menu(menuOpen) { menuOpen = false } }
        Box {
            if (group) GroupAvatar(44.dp) else PersonAvatar(others.first(), 44.dp)
            if (!group && others.size > 1) {
                Text(
                    "+${others.size - 1}",
                    Modifier.align(Alignment.BottomEnd).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (unread > 0) FontWeight.Bold else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                line.text,
                style = MaterialTheme.typography.bodyMedium,
                color = when (line.kind) {
                    RowLine.Kind.Message -> colors.onSurfaceVariant
                    RowLine.Kind.Draft -> colors.primary
                    RowLine.Kind.NotSent -> colors.error
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (time != null) Text(ago(time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (muted) Icon(AppIcons.Muted, t(R.string.chat_muted), Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                if (pinned) Icon(AppIcons.Pin, t(R.string.chat_pinned), Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                if (unread > 0) Text(
                    "$unread",
                    // Muted, its count does not call.
                    Modifier.background(if (muted) colors.surfaceContainerHighest else colors.primary, CircleShape).padding(horizontal = 8.dp),
                    color = if (muted) colors.onSurfaceVariant else colors.onPrimary,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

/** What a conversation shows of who reads it, by its [kind] of contract v7 ([kindOfConversation]). */
fun conversationNote(kind: String): String = when (kind) {
    KIND_PUBLIC -> t(R.string.chat_note_public)
    KIND_CLEAR -> t(R.string.chat_note_clear)
    else -> t(R.string.socialb_privacy_note)
}

/**
 * The kind of a new conversation's messages (contract v7, Q-70): private, the recipients hidden (the default, as the
 * website); private with the recipients shown; public, anyone can read it. Each on its own line (French is longer).
 * Not [enabled] while a picture is made ready, or a message is being sent: they belong to the conversation left.
 */
@Composable
private fun MessageKindChoice(kind: String, others: Int, enabled: Boolean, onChange: (String) -> Unit) {
    // A public message names at most 19 others (SocialMessageFormat.kt): a larger group gets no Public.
    val publicFits = others <= MAX_PUBLIC_PARTICIPANTS - 1
    Column {
        listOfNotNull(KIND_PRIVATE to R.string.chat_kind_private, KIND_CLEAR to R.string.chat_kind_clear, (KIND_PUBLIC to R.string.chat_kind_public).takeIf { publicFits })
            .forEach { (value, label) ->
                Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(value) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = kind == value, onClick = { onChange(value) }, enabled = enabled)
                    Text(t(label), style = MaterialTheme.typography.bodyMedium)
                }
            }
        if (!publicFits) Text(t(R.string.chat_public_limit, MAX_PUBLIC_PARTICIPANTS - 1), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(conversationNote(kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The conversation of [key]: who it is with and their status (a tap, or ⓘ: [onDetails]), its messages, oldest first, the
 * account's on the right; Accept for a request; and the box to answer, sent to every other participant after the fee is shown.
 * With no message yet it opens with the keyboard and the choice of its kind ([MessageKindChoice]); a group made
 * before contract v7 is read only. In a [bubble] it has no Back, and [onDetails] opens the app.
 */
@Composable
fun ChatView(
    model: SocialModel,
    key: String,
    listState: LazyListState,
    canSend: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    bubble: Boolean = false,
    onDetails: () -> Unit = { model.open(SocialPage.ChatDetails(key)) },
) {
    val me = model.myAddress.orEmpty()
    val conversation = model.conversations.firstOrNull { it.key == key }
    val group = conversation?.group
    val names = model.chatNames(key)
    val others = conversation?.others ?: peopleOfConversation(key).split('-').filter { it != me }.ifEmpty { listOf(me) }
    val messages = conversation?.messages.orEmpty()
    // Contract v7: "clear:" and "public:" keys hold those kinds' conversations, the others private.
    val kind = kindOfConversation(key)
    // A public message is not encrypted: no key to look up. A group made before v7 gets no new message.
    val needsKeys = !isGroupKey(key) && kind != KIND_PUBLIC
    // The text is the model's: it stays while the conversation is closed, another tab shown or the node panel open.
    val draft = model.drafts.texts[key].orEmpty()
    val setDraft = { text: String -> model.drafts.texts[key] = text }
    // The text stays until its fee is accepted (its dialog can be cancelled): then it shows among the messages.
    // A group's messages need no member's key: they are encrypted with the group's.
    LaunchedEffect(key) { if (needsKeys) model.lookUpKeys(others) }
    val noKey = if (!needsKeys) emptyList() else others.filter { model.messageKeys[it] == "" }
    val looking = needsKeys && others.any { it !in model.messageKeys }
    val reply = model.drafts.replies[key]
    val media = model.drafts.media[key]
    val picker = rememberImagePicker { model.drafts.media[key] = ChatMedia(it) }
    val canWrite = canSend && noKey.isEmpty() && !looking && !isGroupKey(key)
    val pendingLikes = model.sending.sent.messageLikes
    // The message whose likes are shown by name.
    var likesShown by remember { mutableStateOf<List<String>?>(null) }
    // A group hidden on this phone (shown again from Social settings).
    val outOfGroup = isGroupKey(key) && group == null
    // Those on their way, after the messages read.
    val outgoing = model.outgoing(key)
    val lastItem = messages.size + outgoing.size
    // The one that did not go whose choices are shown.
    var notSent by remember(key) { mutableStateOf<Long?>(null) }
    // The first message not read before the conversation was opened: a line marks it, until one is written.
    var opened by remember(key) { mutableStateOf(false) }
    var firstNew by remember(key) { mutableStateOf<String?>(null) }
    // The message the conversation was opened at (one found by the search): it stands out for a moment.
    var pointed by remember(key) { mutableStateOf<String?>(null) }
    LaunchedEffect(pointed) { if (pointed != null) { delay(POINTED_MS); pointed = null } }
    // The last message seen with the list at its end: those after it are counted on the button that goes there.
    var seenTo by remember(key) { mutableStateOf<String?>(null) }
    val atLast by remember(listState) { derivedStateOf { listState.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) >= it.totalItemsCount - 1 } } }
    LaunchedEffect(atLast, conversation?.last?.hash, opened) { if (opened && atLast) seenTo = conversation?.last?.hash }
    // Whether the newest message was in view when the last scroll ended: only then does the list follow what comes.
    var atEnd by remember(key) { mutableStateOf(true) }
    LaunchedEffect(conversation?.last?.hash) {
        if (!opened && conversation != null) {
            val first = model.chats.store.unreadMessages(conversation, me).firstOrNull()?.hash
            val at = messages.indexOfFirst { it.hash == first }
            firstNew = first
            seenTo = messages.getOrNull((if (at < 0) messages.size else at) - 1)?.hash
            val asked = model.takeOpenAt(key)
            val askedAt = messages.indexOfFirst { it.hash == asked }
            when {
                // Some of what was said before it stays in view.
                askedAt >= 0 -> {
                    listState.scrollToItem(askedAt + 1, -listState.layoutInfo.viewportSize.height / 3)
                    pointed = asked
                }
                at < 0 -> listState.scrollToItem(lastItem)
                else -> listState.scrollToItem(at + 1)
            }
            atEnd = !listState.canScrollForward
            opened = true
        }
        // Older messages being read stay in place when a new one comes.
        else if (lastItem > 0 && atEnd) listState.scrollToItem(lastItem)
        conversation?.let { model.chats.markSeen(it) }
    }
    // One's own message is always shown as it leaves; those there before leave the list where it is.
    val leaving = remember(key) { SeenLeaving(outgoing) }
    LaunchedEffect(outgoing.lastOrNull()?.let { it.id to it.time }) {
        if (!leaving.leaves(outgoing.lastOrNull())) return@LaunchedEffect
        firstNew = null
        listState.scrollToItem(lastItem)
        atEnd = true
    }
    LaunchedEffect(key) { snapshotFlow { listState.isScrollInProgress }.drop(1).collect { if (!it) atEnd = !listState.canScrollForward } }
    // The keyboard shortens the list: the newest message stays in view over it.
    LaunchedEffect(key) {
        snapshotFlow { listState.layoutInfo.viewportSize.height }.drop(1).collect {
            val last = listState.layoutInfo.totalItemsCount - 1
            if (atEnd && last > 0) listState.scrollToItem(last)
        }
    }
    // The address whose message code is being pasted.
    var addingCode by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // A message picked to answer takes the keyboard.
    LaunchedEffect(reply?.hash) { if (reply != null) runCatching { focus.requestFocus() } }
    LaunchedEffect(key) { if (messages.isEmpty()) runCatching { focus.requestFocus() } }
    Column(modifier.imePadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (bubble) Spacer(Modifier.width(12.dp))
            else IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = t(R.string.common_back)) }
            Row(Modifier.weight(1f).clickable(onClick = onDetails).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (group != null) GroupAvatar(36.dp) else PersonAvatar(others.first(), 36.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        conversation?.let(model::chatTitle) ?: othersTitle(others, names),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ChatSubtitle(model, others, group, kind)
                }
            }
            IconButton(onClick = onDetails) {
                if (bubble) Icon(AppIcons.OpenApp, contentDescription = t(R.string.chat_open_app)) else Icon(Icons.Outlined.Info, contentDescription = t(R.string.chat_details))
            }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                item(key = "head") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (conversation?.isRequest == true) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(t(R.string.socialb_not_in_conversations), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                OutlinedButton(onClick = { model.acceptChat(conversation) }) { Text(t(R.string.socialb_accept)) }
                            }
                        }
                        if (lastItem == 0) Text(t(R.string.socialb_no_message_yet), style = MaterialTheme.typography.bodyMedium)
                        if (lastItem == 0 && !isGroupKey(key)) MessageKindChoice(kind, others.size, enabled = !picker.preparing && !model.sending.busy) { model.switchChatKind(key, it) }
                    }
                }
                itemsIndexed(messages, key = { _, message -> message.hash }) { i, message ->
                    val previous = messages.getOrNull(i - 1)
                    if (startsDay(previous, message, ZoneId.systemDefault())) DayLine(message.time)
                    if (message.hash == firstNew) NewMessagesLine()
                    if (message.kind.isNotEmpty()) GroupEventLine(groupEventText(message, conversation?.previousKeys?.get(message.hash), me, names))
                    // A like whose message is not known here (the older contracts' have no id): one line, not a message.
                    else if (message.isLike) GroupEventLine(likeLine(message, me, names))
                    else {
                        val likedBy = conversation?.likedBy(message).orEmpty()
                        val pending = message.canAnswer && message.messageId in pendingLikes && me !in likedBy
                        Bubble(
                            message, mine = message.from == me, first = message.hash == firstNew || startsRun(previous, message), showSender = group != null || others.size > 1,
                            askMedia = conversation?.isRequest == true || model.hiding.pictures != PicturesMode.Show, names = names,
                            answered = conversation?.answered(message),
                            likedBy = if (pending) likedBy + me else likedBy,
                            liked = pending || me in likedBy,
                            onLike = { model.likeMessage(others, message, key) }.takeIf { canWrite && message.canAnswer },
                            onReply = { model.drafts.replies[key] = message }.takeIf { canWrite && message.canAnswer },
                            pointed = message.hash == pointed,
                            onLikes = { likesShown = it },
                            delivery = Delivery.Sent.takeIf { message.from == me },
                        )
                    }
                }
                itemsIndexed(outgoing, key = { _, out -> "out:${out.id}" }) { i, out ->
                    val message = out.asMessage(me)
                    val previous = outgoing.getOrNull(i - 1)?.asMessage(me) ?: messages.lastOrNull()
                    if (startsDay(previous, message, ZoneId.systemDefault())) DayLine(message.time)
                    Bubble(
                        message, mine = true, first = startsRun(previous, message), showSender = false, askMedia = false, names = names,
                        answered = out.draft.reply, outgoingMedia = out.draft.media,
                        delivery = when (out.step) {
                            is SendStep.Failed -> if (out.step.unsure) Delivery.Unsure else Delivery.NotSent
                            SendStep.InBlock -> Delivery.Sent
                            else -> Delivery.Waiting
                        },
                        onNotSent = { notSent = out.id },
                    )
                }
            }
            if (opened && !atLast) JumpToLast(
                messages.takeLastWhile { it.hash != seenTo }.count { it.from != me && !it.isLike },
                Modifier.align(Alignment.BottomEnd).padding(12.dp),
            ) { scope.launch { listState.animateScrollToItem(lastItem) } }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            when {
                outOfGroup -> Text(t(R.string.chat_hidden), Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                isGroupKey(key) -> Text(t(R.string.group_before_v7), Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                noKey.isNotEmpty() -> {
                    LearnMore(noKeyText(noKey, model.names), t(R.string.socialb_no_key_more), color = MaterialTheme.colorScheme.error)
                    if (noKey.size == 1) LinkButton(t(R.string.msgcode_add)) { addingCode = noKey.first() }
                }
                looking -> Text(t(R.string.socialb_looking_up_keys), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (media != null && !isGroupKey(key)) ChatMediaBar(media, kind, picker) { if (it == null) model.drafts.media.remove(key) else model.drafts.media[key] = it }
            picker.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (reply != null && !isGroupKey(key)) ReplyingTo(reply, names) { model.drafts.replies.remove(key) }
            if (!isGroupKey(key)) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { setDraft(it.take(MAX_MESSAGE)) },
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text(t(R.string.socialb_message_placeholder)) },
                    trailingIcon = {
                        IconButton(onClick = picker::pick, enabled = !picker.preparing) {
                            Icon(painterResource(R.drawable.ic_attach), contentDescription = t(R.string.chat_attach))
                        }
                    },
                    maxLines = 5,
                    shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                // Sending does not accept a request: once the message is in a block, the conversation holds one of the
                // account's and leaves Requests ([conversations]); a send that fails leaves it there.
                FilledIconButton(
                    onClick = { model.sendMessage(others, draft.trim(), key) },
                    enabled = canWrite && (draft.isNotBlank() || media != null) && !picker.preparing,
                    modifier = Modifier.padding(bottom = 4.dp).size(SEND_BUTTON),
                ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = t(R.string.common_send)) }
            }
        }
    }
    outgoing.firstOrNull { it.id == notSent }?.let { out ->
        out.failed?.let { failed ->
            NotSentDialog(
                failed, canSend = canWrite, canEdit = draft.isBlank() && media == null,
                onAgain = { notSent = null; model.sendAgain(others, out) },
                onEdit = { notSent = null; model.editOutgoing(out) },
                onDelete = { notSent = null; model.outbox.remove(out.id) },
                onDismiss = { notSent = null },
            )
        }
    }
    likesShown?.let { people ->
        AppDialog(
            onDismissRequest = { likesShown = null },
            title = { Text(tp(R.plurals.social_who_likes, people.size, LIKE, people.size)) },
            text = { Text(people.joinToString("\n") { if (it == me) t(R.string.chat_you) else displayName(it, names) }) },
            confirmButton = { TextButton(onClick = { likesShown = null }) { Text(t(R.string.common_close)) } },
        )
    }
    addingCode?.let { address ->
        AddMessageCodeDialog(address, onAdd = { model.addMessageCode(address, it); addingCode = null }, onDismiss = { addingCode = null })
    }
}

/** How long a message the search opened stands out. */
private const val POINTED_MS = 2_000L

/** The most characters of a message written here (the fee grows with the text). */
private const val MAX_MESSAGE = 2000

/** Messages of one person less than this apart read as one run. */
private const val RUN_SECONDS = 5 * 60L

/** Whether [message] starts a new run after [previous]: another sender, a line between, or a pause. */
fun startsRun(previous: ChatMessage?, message: ChatMessage): Boolean =
    previous == null || previous.kind.isNotEmpty() || previous.isLike || previous.from != message.from || message.time - previous.time > RUN_SECONDS

/** Whether [message] is the first of its day in [zone]. */
fun startsDay(previous: ChatMessage?, message: ChatMessage, zone: ZoneId): Boolean =
    previous == null || dayOf(previous.time, zone) != dayOf(message.time, zone)

private fun dayOf(seconds: Long, zone: ZoneId) = Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()

/** The day of the messages under it. */
@Composable
private fun DayLine(seconds: Long) {
    Text(
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(seconds)),
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** Over the first message that was not read when the conversation was opened. */
@Composable
private fun NewMessagesLine() {
    val color = MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(Modifier.weight(1f), color = color)
        Text(t(R.string.chat_new_messages), style = MaterialTheme.typography.labelMedium, color = color)
        HorizontalDivider(Modifier.weight(1f), color = color)
    }
}

/** Goes to the last message, with how many came since the list was at its end. */
@Composable
private fun JumpToLast(news: Int, modifier: Modifier, onClick: () -> Unit) {
    BadgedBox(badge = { if (news > 0) Badge { Text("$news") } }, modifier) {
        SmallFloatingActionButton(onClick, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = t(R.string.chat_to_last))
        }
    }
}

/** Where one's own message stands, beside its hour. */
private enum class Delivery { Waiting, Sent, NotSent, Unsure }

/** What to do with a message that did not go, and why it did not. [canEdit]: nothing else is being written. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotSentDialog(failed: SendStep.Failed, canSend: Boolean, canEdit: Boolean, onAgain: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(t(if (failed.unsure) R.string.chat_unsure else R.string.chat_not_sent)) },
        text = { Text(failed.reason) },
        confirmButton = { TextButton(onClick = onAgain, enabled = canSend) { Text(t(R.string.common_try_again)) } },
        dismissButton = {
            FlowRow {
                TextButton(onClick = onDelete, colors = dangerText()) { Text(t(R.string.common_delete)) }
                TextButton(onClick = onEdit, enabled = canEdit) { Text(t(R.string.chat_edit)) }
            }
        },
    )
}

/** The line of a like whose message is not known. */
private fun likeLine(like: ChatMessage, me: String, names: Map<String, String>): String =
    if (like.from == me) t(R.string.chat_you_liked, LIKE) else t(R.string.chat_liked, LIKE, displayName(like.from, names))

/** Over the text field: the message it answers, and ✕ to answer none. */
@Composable
private fun ReplyingTo(message: ChatMessage, names: Map<String, String>, onCancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Quote(message, names, Modifier.weight(1f))
        SmallIconButton(Icons.Filled.Close, t(R.string.chat_reply_cancel), MaterialTheme.colorScheme.onSurfaceVariant, onClick = onCancel)
    }
}

/** A message answered, on two lines beside a bar: who wrote it, and its beginning. */
@Composable
private fun Quote(message: ChatMessage, names: Map<String, String>, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.height(IntrinsicSize.Min).clip(RoundedCornerShape(8.dp)).background(colors.surface.copy(alpha = 0.5f))) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(colors.primary))
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text(displayName(message.from, names), style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(messagePreview(message), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A message: the account's own on the right, the others' on the left, at most 82% of the width so that the side shows on a
 * narrow screen too. The [first] of a run has the sender's name (in a group) and a pointed corner. An answer quotes
 * the message it answers ([answered]; null when it is not known). Under it, its likes ([likedBy], the account's sent
 * ones too), a tap shows by whom. A long press offers to like it ([onLike], once: a message's like cannot be taken
 * back), answer it ([onReply]) and copy it; both are null where nothing can be sent.
 * [askMedia]: another's picture shows on a tap only ([MessageMedia]). A swipe answers it too ([SwipeToReply]); [pointed],
 * it stands out.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(
    message: ChatMessage,
    mine: Boolean,
    first: Boolean,
    showSender: Boolean,
    askMedia: Boolean,
    names: Map<String, String>,
    answered: ChatMessage? = null,
    likedBy: List<String> = emptyList(),
    liked: Boolean = false,
    onLike: (() -> Unit)? = null,
    onReply: (() -> Unit)? = null,
    onLikes: (List<String>) -> Unit = {},
    delivery: Delivery? = null,
    outgoingMedia: ChatMedia? = null,
    onNotSent: () -> Unit = {},
    pointed: Boolean = false,
) = SwipeToReply(onReply) {
    val stuck = delivery == Delivery.NotSent || delivery == Delivery.Unsure
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    // The text as it shows: one on IPFS is known once fetched.
    var shownText by remember(message.hash) { mutableStateOf<String?>(null) }
    val corner = if (first) 4.dp else 16.dp
    val shape = if (mine) RoundedCornerShape(16.dp, corner, 16.dp, 16.dp) else RoundedCornerShape(corner, 16.dp, 16.dp, 16.dp)
    val behind by animateColorAsState(if (pointed) colors.primary.copy(alpha = 0.18f) else Color.Transparent, label = "pointed")
    BoxWithConstraints(Modifier.fillMaxWidth().background(behind, RoundedCornerShape(16.dp)).padding(top = if (first) 6.dp else 0.dp), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        val widest = minOf(maxWidth * 0.82f, 420.dp)
        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            Box {
                Column(
                    Modifier
                        .widthIn(max = widest)
                        .clip(shape)
                        .background(if (mine) colors.primaryContainer else colors.surfaceContainerHigh)
                        .combinedClickable(
                            interactionSource = null,
                            indication = null,
                            onLongClickLabel = t(R.string.chat_message_actions),
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menu = true
                            },
                            onClick = { if (stuck) onNotSent() },
                        )
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showSender && !mine && first) {
                        Text(displayName(message.from, names), style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (answered != null) Quote(answered, names, Modifier.padding(vertical = 2.dp))
                    else if (message.isReply) Text(t(R.string.socialb_reply_note), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    if (message.text.isNotEmpty()) MessageText(message.text, message.textPassword, MaterialTheme.typography.bodyLarge) { shownText = it }
                    if (outgoingMedia != null) OutgoingMedia(outgoingMedia)
                    else if (message.hasMedia) MessageMedia(message, ask = askMedia && !mine)
                    // The hour: the day is above ([DayLine]).
                    Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(message.time)),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                        if (delivery == Delivery.Waiting) Icon(AppIcons.Clock, t(R.string.chat_waiting), Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                        if (delivery == Delivery.Sent) Icon(Icons.Filled.Check, t(R.string.chat_sent), Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (onLike != null) DropdownMenuItem(
                        text = { Text(t(if (liked) R.string.chat_liked_already else R.string.social_what_like)) },
                        leadingIcon = { Icon(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, contentDescription = null, tint = if (liked) likedColor() else colors.onSurfaceVariant) },
                        enabled = !liked,
                        onClick = { menu = false; onLike() },
                    )
                    if (onReply != null) DropdownMenuItem(
                        text = { Text(t(R.string.social_reply_pill)) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_reply), contentDescription = null) },
                        onClick = { menu = false; onReply() },
                    )
                    DropdownMenuItem(
                        text = { Text(t(R.string.chat_copy)) },
                        enabled = shownText != null,
                        onClick = { menu = false; shownText?.let { clipboard.setText(AnnotatedString(it)) } },
                    )
                }
            }
            if (stuck) Text(
                t(if (delivery == Delivery.Unsure) R.string.chat_unsure_tap else R.string.chat_not_sent_tap),
                Modifier.clickable(onClick = onNotSent).padding(horizontal = 4.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium, color = colors.error,
            )
            if (likedBy.isNotEmpty()) LikesChip(likedBy.size, liked) { onLikes(likedBy) }
        }
    }
}

/** The likes of a message, over its bubble's lower edge. */
@Composable
private fun LikesChip(likes: Int, liked: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = tp(R.plurals.social_who_likes, likes, LIKE, likes)
    Row(
        Modifier
            .padding(horizontal = 10.dp)
            .offset(y = (-4).dp)
            .clip(CircleShape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, CircleShape)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Filled.Favorite, contentDescription = null, Modifier.size(14.dp), tint = likedColor())
        if (likes > 1) Text("$likes", style = MaterialTheme.typography.labelMedium, color = if (liked) likedColor() else colors.onSurfaceVariant)
    }
}
