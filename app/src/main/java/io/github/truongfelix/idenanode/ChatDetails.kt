package io.github.truongfelix.idenanode

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/* What a conversation is, apart from its messages: who it is with, what can be done with it, its pictures. */

/** The pictures of [messages] that can be shown, the newest first; not the videos and sounds. */
fun sharedPictures(messages: List<ChatMessage>): List<ChatMessage> = messages.filter {
    it.hasMedia && it.media.isNotEmpty() && !it.lacksMedia && it.mediaType.lowercase() != "image/svg+xml" && kindOfType(it.mediaType) !in setOf(MediaKind.VIDEO, MediaKind.AUDIO)
}.asReversed()

/** How many people are in the conversation with [others], the account included; null with one person, who is named by their status. */
fun peopleCount(others: List<String>, group: GroupState?): Int? = group?.members?.size ?: (others.size + 1).takeIf { others.size > 1 }

/** Under a conversation's title: the person's identity status, or how many people it has; and that it is public. Nothing while it is not known. */
@Composable
fun ChatSubtitle(model: SocialModel, others: List<String>, group: GroupState?, kind: String, modifier: Modifier = Modifier) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val people = peopleCount(others, group)
    if (people == null) LaunchedEffect(others, model.ready, others.all { it in model.states }) { model.lookUpStates(others) }
    val state = if (people == null) model.states[others.first()]?.copy(vouched = others.first() in LocalVouched.current) else null
    val text = people?.let { tp(R.plurals.chat_n_people, it, it) } ?: state?.status
    val public = if (kind == KIND_PUBLIC) t(R.string.chat_kind_public) else null
    if (text == null && public == null) return
    Row(modifier) {
        if (text != null) Text(text, style = MaterialTheme.typography.labelMedium, color = state?.let { statusPalette()(it.colorKey) } ?: quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (public != null) Text(if (text == null) public else "  ·  $public", style = MaterialTheme.typography.labelMedium, color = quiet, maxLines = 1)
    }
}

/** The page behind ⓘ: the conversation of [key]. */
@Composable
fun ChatDetailsView(model: SocialModel, key: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val me = model.myAddress.orEmpty()
    val conversation = model.conversations.firstOrNull { it.key == key }
    val group = conversation?.group
    val others = conversation?.others ?: peopleOfConversation(key).split('-').filter { it != me }.ifEmpty { listOf(me) }
    val names = model.chatNames(key)
    val store = model.chats.store
    val title = conversation?.let(model::chatTitle) ?: othersTitle(others, names)
    val person = others.first().takeIf { group == null && others.size == 1 }
    val pictures = remember(conversation?.messages) { sharedPictures(conversation?.messages.orEmpty()) }
    var picturesShown by remember { mutableStateOf(conversation?.isRequest != true && model.hiding.pictures == PicturesMode.Show) }
    var hiding by remember { mutableStateOf(false) }
    // The person named, and in a group the group ("") or the member.
    var naming by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<String?>(null) }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (group != null) GroupAvatar(72.dp) else PersonAvatar(others.first(), 72.dp)
                Spacer(Modifier.size(4.dp))
                Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                ChatSubtitle(model, others, group, kindOfConversation(key))
                if (person != null && title != shortAddress(person)) {
                    Text(shortAddress(person), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            PageLinks(
                listOfNotNull<@Composable () -> Unit>(
                    person?.let { { PageLink(Icons.Filled.Person, t(R.string.chat_view_profile)) { model.openProfile(it) } } },
                    person?.takeIf { it != me }?.let { { PageLink(Icons.Filled.Edit, t(R.string.group_rename_here)) { naming = true } } },
                    group?.let { { PageLink(Icons.Filled.Edit, t(R.string.group_rename_here)) { renaming = "" } } },
                    conversation?.takeIf { ChatBubbles.supported(context) }?.let { { PageLink(AppIcons.Bubble, t(R.string.chat_open_bubble)) { ChatBubbles.open(context, model, it) } } },
                ),
            )
        }
        if (conversation != null && !conversation.isRequest) item {
            AppCard(Modifier.fillMaxWidth()) {
                SwitchLine(AppIcons.Pin, t(R.string.chat_pin), null, key in store.pinnedChats) { model.chats.setPinned(key, it) }
                HorizontalDivider(Modifier.padding(start = 52.dp))
                SwitchLine(AppIcons.Muted, t(R.string.chat_mute), t(R.string.chat_mute_note), key in store.mutedChats) { model.chats.setMuted(key, it) }
            }
        }
        if (person == null) {
            item { SectionTitle(t(R.string.chat_people), Modifier.padding(top = 4.dp)) }
            items(group?.members ?: (others + me), key = { "member:$it" }) { address ->
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = address != me) { if (group != null) renaming = address else model.openProfile(address) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PersonAvatar(address, 36.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(if (address == me) t(R.string.group_you) else displayName(address, names), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (address == group?.key?.admin) {
                        Text(t(R.string.group_admin), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(t(R.string.socialb_who_sees_what), Modifier.padding(top = 4.dp))
                Text(if (group != null) t(R.string.group_privacy_note) else conversationNote(kindOfConversation(key)), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (pictures.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle(t(R.string.chat_pictures), Modifier.padding(top = 4.dp))
                    // As in the conversation: nothing is downloaded before the tap.
                    if (!picturesShown) LinkButton(tp(R.plurals.chat_show_pictures, pictures.size, pictures.size)) { picturesShown = true }
                }
            }
            if (picturesShown) items(pictures.chunked(PICTURES_IN_ROW), key = { "pictures:${it.first().hash}" }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { Box(Modifier.weight(1f).aspectRatio(1f), contentAlignment = Alignment.Center) { MessagePicture(it) } }
                    repeat(PICTURES_IN_ROW - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        if (conversation != null) item {
            TextButton(onClick = { hiding = true }, colors = dangerText()) { Text(t(R.string.chat_hide)) }
        }
    }
    if (naming && person != null) NameDialog(model.person(person), onDismiss = { naming = false }) { name ->
        naming = false
        model.setPerson(model.person(person).copy(name = name))
    }
    renaming?.let { who ->
        val local = if (who.isEmpty()) store.groupNames[key] else store.memberNames[key]?.get(who)
        NameHereDialog(
            initial = local.orEmpty(),
            shown = if (who.isEmpty()) title else displayName(who, names),
            note = t(if (who.isEmpty()) R.string.group_rename_note else R.string.group_rename_member_note),
            onSave = { if (who.isEmpty()) model.chats.setGroupName(key, it) else model.chats.setMemberName(key, who, it); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    if (hiding && conversation != null) HideChatDialog(onHide = { hiding = false; model.hideChat(conversation) }, onDismiss = { hiding = false })
}

private const val PICTURES_IN_ROW = 3

/** A setting of a card: its [icon], its [title], what it changes ([note]) and its switch; the whole row turns it. */
@Composable
private fun SwitchLine(icon: ImageVector, title: String, note: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(24.dp), tint = quiet)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = quiet)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = null)
    }
}

/** The long press of a conversation in the list: pin, mute, mark as read, a bubble, hide ([onHide] asks first). */
@Composable
fun ConversationMenu(model: SocialModel, conversation: Conversation, unread: Boolean, open: Boolean, onDismiss: () -> Unit, onHide: () -> Unit) {
    val context = LocalContext.current
    val store = model.chats.store
    val key = conversation.key
    val pinned = key in store.pinnedChats
    val muted = key in store.mutedChats
    @Composable
    fun Choice(icon: ImageVector, text: String, action: () -> Unit) =
        DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, contentDescription = null) }, onClick = { onDismiss(); action() })
    DropdownMenu(open, onDismiss) {
        if (unread) Choice(AppIcons.MarkRead, t(R.string.chat_mark_read)) { model.chats.markSeen(conversation) }
        // A stranger's request neither notifies nor stays at the top before it is accepted.
        if (!conversation.isRequest) {
            Choice(AppIcons.Pin, t(if (pinned) R.string.chat_unpin else R.string.chat_pin)) { model.chats.setPinned(key, !pinned) }
            Choice(if (muted) Icons.Filled.Notifications else AppIcons.Muted, t(if (muted) R.string.chat_unmute else R.string.chat_mute)) { model.chats.setMuted(key, !muted) }
            if (ChatBubbles.supported(context)) Choice(AppIcons.Bubble, t(R.string.chat_open_bubble)) { ChatBubbles.open(context, model, conversation) }
        }
        Choice(AppIcons.Hidden, t(R.string.chat_hide), onHide)
    }
}
