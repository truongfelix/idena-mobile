package io.github.truongfelix.idenanode

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The likes to show: [likes] as the scan read them, with the identity's own like or unlike that is sent but not read
 * yet ([pending]: liked or not, null for none). [counted]: whether [likes] holds the identity's like.
 */
fun shownLikes(likes: Int, counted: Boolean, pending: Boolean?): Int = when {
    pending == true && !counted -> likes + 1
    pending == false && counted -> maxOf(0, likes - 1)
    else -> likes
}

/** What the answer action of an [ActionBar] shows: how many answers (the feed), or the word "Reply" (a thread). */
sealed interface AnswerAction {
    data class Count(val answers: Int) : AnswerAction
    data object Reply : AnswerAction
}

/**
 * The actions under a post, reply or comment, on one line: the heart with its likes (filled once the identity liked
 * it or sent a like, which a tap takes back: [LocalUnlike]), the answer ([answer]), and the tip (not on one's own
 * posts, which show only their tipped total). The likes' count and the tipped total open who liked and tipped. The
 * words next to the icons ("Reply", "Tip"; longer in French) leave together when the line is too narrow for them: a
 * small phone, a large font or a deep comment. Last, Save ([LocalSaved]) and Share (its link copied, or
 * [sharePost]), also of what can only be read. An older
 * contract's post is read only: the answer then only opens its thread ([answerEnabled] in the feed).
 */
@Composable
fun ActionBar(
    post: SocialPost,
    myAddress: String?,
    canAct: Boolean,
    answer: AnswerAction,
    answerEnabled: Boolean = canAct && !post.isOlder,
    onLike: () -> Unit,
    onAnswer: () -> Unit,
    onTip: () -> Unit,
    onWho: () -> Unit,
) {
    val act = canAct && !post.isOlder
    val counted = myAddress != null && myAddress in post.likedBy
    // A like or unlike sent counts at once, until the scan reads it.
    val pending = LocalPendingLikes.current[post.id]
    val liked = pending ?: counted
    val likes = shownLikes(post.likes, counted, pending)
    val unlike = LocalUnlike.current
    val who = t(R.string.social_who_description)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val mine = post.call.author == myAddress
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val publicName = LocalPublicName.current
    val hidden = LocalHiding.current
    val saved = LocalSaved.current
    val clipboard = LocalClipboardManager.current
    val actions: @Composable (Boolean) -> Unit = { words ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            PostAction(
                rememberVectorPainter(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder), null,
                t(if (liked) R.string.social_unlike else R.string.social_what_like), act, if (liked) likedColor() else muted, counted = likes > 0,
            ) { if (liked) unlike(post.id) else onLike() }
            if (likes > 0) CountAction("$likes", who, enabled = post.likes > 0, if (liked) likedColor() else muted, onWho)
        }
        when (answer) {
            is AnswerAction.Count -> PostAction(
                R.drawable.ic_reply, answer.answers.takeIf { it > 0 }?.toString(),
                tp(R.plurals.social_thread_answers, answer.answers, answer.answers), answerEnabled, muted, onClick = onAnswer,
            )
            AnswerAction.Reply -> PostAction(
                R.drawable.ic_reply, t(R.string.social_reply_pill).takeIf { words }, t(R.string.social_reply_pill), answerEnabled, muted, onClick = onAnswer,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val tipped = post.tips.isNotEmpty()
            // Once tipped the amount says what the coin is: no word.
            if (!mine) PostAction(R.drawable.ic_tip, t(R.string.social_tip_pill).takeIf { words && !tipped }, t(R.string.social_tip_pill), act, muted, counted = tipped, onTip)
            else if (tipped) Icon(painterResource(R.drawable.ic_tip), contentDescription = null, Modifier.padding(start = ACTION_PADDING).size(ACTION_ICON), tint = muted)
            if (tipped) CountAction("${tipText(post.tipTotal)} iDNA", who, enabled = true, muted, onWho)
        }
        saved?.let {
            val isSaved = it.isSaved(post.call)
            PostAction(
                rememberVectorPainter(if (isSaved) AppIcons.Saved else AppIcons.Save), null, t(if (isSaved) R.string.social_unsave else R.string.social_save),
                true, if (isSaved) MaterialTheme.colorScheme.primary else muted,
            ) { it.onSave(post.call.hash, !isSaved) }
        }
        Box {
            var open by remember { mutableStateOf(false) }
            PostAction(R.drawable.ic_share, null, t(R.string.social_share), true, muted) { open = true }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text(t(R.string.social_copy_link)) }, leadingIcon = { Icon(AppIcons.Link, contentDescription = null) }, onClick = {
                    open = false
                    clipboard.setText(AnnotatedString(postLink(post)))
                })
                DropdownMenuItem(text = { Text(t(R.string.social_share)) }, leadingIcon = { Icon(painterResource(R.drawable.ic_share), contentDescription = null) }, onClick = {
                    open = false
                    scope.launch { sharePost(context, post, publicName(post.call.author), hidden) }
                })
            }
        }
    }
    WideOrCompact(
        // The first icon stands under the text's edge, its touch area a little outside.
        Modifier.fillMaxWidth().offset(x = -ACTION_PADDING),
        wide = { Row(horizontalArrangement = Arrangement.spacedBy(ACTION_GAP), verticalAlignment = Alignment.CenterVertically) { actions(true) } },
        compact = { CompactActions { actions(false) } },
    )
}

/** The actions without their words; what still does not fit goes to a second line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactActions(content: @Composable () -> Unit) {
    FlowRow(verticalArrangement = Arrangement.Center) { content() }
}

private val ACTION_ICON = 20.dp
private val ACTION_PADDING = 8.dp
private val ACTION_GAP = 12.dp

/** The height of an action's touch area. */
private val ACTION_HEIGHT = 48.dp

/** The red of a like: lighter on the dark theme. */
@Composable
internal fun likedColor(): Color = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFFFF6B81) else Color(0xFFD81B45)

/** A disabled action, as Material's disabled content. */
private fun Color.dimmed(enabled: Boolean) = if (enabled) this else copy(alpha = 0.45f)

@Composable
private fun PostAction(@DrawableRes icon: Int, label: String?, description: String, enabled: Boolean, color: Color, counted: Boolean = false, onClick: () -> Unit) =
    PostAction(painterResource(icon), label, description, enabled, color, counted, onClick)

/** One action: its icon, and its word or count if any; [description] is what a screen reader says. [counted]: a [CountAction] follows. */
@Composable
private fun PostAction(icon: Painter, label: String?, description: String, enabled: Boolean, color: Color, counted: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            // Alone, an icon is as wide as a finger; the like's or the tip's count beside it opens another thing.
            .widthIn(min = if (counted) 0.dp else ACTION_HEIGHT)
            .heightIn(min = ACTION_HEIGHT)
            .padding(start = ACTION_PADDING, end = if (counted) 0.dp else ACTION_PADDING),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(ACTION_ICON), tint = color.dimmed(enabled))
        label?.let { ActionText(it, color.dimmed(enabled)) }
    }
}

/** A count next to an action's icon, with its own tap. */
@Composable
private fun CountAction(text: String, description: String, enabled: Boolean, color: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = description, onClick = onClick)
            .heightIn(min = ACTION_HEIGHT)
            .widthIn(min = 28.dp)
            .padding(start = 4.dp, end = ACTION_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) { ActionText(text, color) }
}

@Composable
private fun ActionText(text: String, color: Color) =
    Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = color, maxLines = 1, softWrap = false)

/** [wide] when it fits the width, else [compact]. */
@Composable
fun WideOrCompact(modifier: Modifier, wide: @Composable () -> Unit, compact: @Composable () -> Unit) {
    SubcomposeLayout(modifier) { constraints ->
        val free = Constraints(maxHeight = constraints.maxHeight)
        val full = subcompose("wide", wide).map { it.measure(free) }
        val shown = if (full.all { it.width <= constraints.maxWidth }) full
        else subcompose("compact", compact).map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        layout(constraints.maxWidth, shown.maxOfOrNull { it.height } ?: 0) { shown.forEach { it.placeRelative(0, 0) } }
    }
}
