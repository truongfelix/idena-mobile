package io.github.truongfelix.idenanode

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * A post with its answers, as Reddit shows a post and its comments: the replies, and under each reply
 * its comments nested by what they answer ([commentTree]), each level foldable. Every item has its actions.
 * Opened at [focusId] (from a profile or the Activity), the thread scrolls to it once and marks it. The item a
 * reply is being written to ([answeringId]) is marked too; [footer] (the reply bar) stays under the list, over the
 * keyboard. While the posts are first read ([loading]), a post not there yet is a placeholder.
 */
@Composable
fun ThreadView(
    post: SocialPost?,
    ad: (@Composable () -> Unit)?,
    focusId: Long?,
    pageState: PageState,
    states: Map<String, AuthorIdentity>,
    myAddress: String?,
    canAct: Boolean,
    header: @Composable () -> Unit,
    onProfile: (String) -> Unit,
    onLike: (PostTarget) -> Unit,
    onAnswer: (Draft) -> Unit,
    onTip: (SocialPost) -> Unit,
    onWho: (SocialPost) -> Unit,
    answeringId: Long? = null,
    loading: Boolean = false,
    footer: @Composable (SocialPost) -> Unit = {},
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        header()
        if (post == null) {
            if (loading) ThreadPlaceholder(Modifier.padding(16.dp)) else Text(t(R.string.social_thread_missing), Modifier.padding(16.dp))
            return
        }
        val trees = remember(post.replies) { replyTrees(post) }
        val indent = maxIndent(LocalConfiguration.current.screenWidthDp)
        val hiding = LocalHiding.current.hiding
        val me = LocalHiding.current.me
        val placeholders = LocalModeration.current?.placeholders.orEmpty()
        // A muted author's reply, or one with a picture while pictures are hidden, starts folded ([Hiding.leavesFeeds]); one
        // deleted or hidden by Community moderation is a line already.
        val rows by remember(trees, indent, hiding, me, placeholders) {
            derivedStateOf {
                threadRows(trees, indent) { item ->
                    !item.deleted && item.call.hash.lowercase() !in placeholders && (pageState.collapsed[item.id] ?: hiding.leavesFeeds(item, me))
                }
            }
        }
        val scope = rememberCoroutineScope()
        val fold = { id: Long, folded: Boolean ->
            pageState.collapsed[id] = folded
            // Folded by its rail from far under it: the list goes back to its line.
            val place = rows.indexOfFirst { it.item.id == id && it.folded } + 1
            if (folded && place in 1 until pageState.list.firstVisibleItemIndex) scope.launch { pageState.list.scrollToItem(place) }
        }
        LaunchedEffect(post.id) {
            if (pageState.focused || focusId == null) return@LaunchedEffect
            pageState.focused = true
            // Item 0 is the post, then one item per line of the thread.
            rowOf(rows, post, focusId)?.let { pageState.list.scrollToItem(it + 1) }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), state = pageState.list) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // The topic, then its author (who shows the time); a post deleted or hidden by Community
                    // moderation: one line.
                    if (!PlaceholderLine(post)) {
                        post.topic?.let { TopicLine(it, time = null) }
                        PostHeader(post.call, states, onProfile)
                        PostContent(post.call, MaterialTheme.typography.bodyLarge, selectable = true, inThread = true)
                        if (post.isOlder) {
                            Text(
                                t(R.string.social_thread_older, post.call.version),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ActionBar(post, myAddress, canAct, AnswerAction.Reply, onLike = { onLike(PostTarget.onPost(post.id)) }, onAnswer = {
                            onAnswer(replyDraft(post))
                        }, onTip = { onTip(post) }, onWho = { onWho(post) })
                    }
                    ad?.invoke()
                    HorizontalDivider()
                    val answers = replyCount(post)
                    Text(tp(R.plurals.social_thread_answers, answers, answers), style = MaterialTheme.typography.titleSmall)
                }
            }
            // One item per line, however long the discussion: only those on screen are built.
            items(rows, key = { it.item.id }) { row ->
                val thread = ThreadContext(states, myAddress, canAct, focusId, answeringId, fold, onProfile, onLike, onAnswer, onTip, onWho, post.call.author)
                ThreadLine(row, thread)
            }
        }
        footer(post)
    }
}

/** What every reply and comment of a thread shares: who is shown how, what is folded, and the actions. */
private class ThreadContext(
    val states: Map<String, AuthorIdentity>,
    val myAddress: String?,
    val canAct: Boolean,
    val focusId: Long?,
    /** The reply or comment the reply bar answers. */
    val answeringId: Long?,
    /** Folds or unfolds a reply or comment. */
    val fold: (Long, Boolean) -> Unit,
    val onProfile: (String) -> Unit,
    val onLike: (PostTarget) -> Unit,
    val onAnswer: (Draft) -> Unit,
    val onTip: (SocialPost) -> Unit,
    val onWho: (SocialPost) -> Unit,
    /** The post's author: "OP" on their replies and comments. */
    val opAuthor: String,
)

/** The width of the rail left of a reply or comment; a tap on it folds it. */
private val RAIL = 18.dp

/** The levels indented at most: deeper answers name who they answer instead. Fewer on a narrow screen. */
fun maxIndent(screenWidthDp: Int): Int = if (screenWidthDp < 400) 4 else 6

/**
 * A reply or a comment ([row]), behind the rails of what it is under and its own, as Reddit nests comments: a
 * comment at depth n has n + 1 rails on its left, each running on along the lines under it. A tap on a rail (or on the
 * header) folds what it belongs to and everything under it to one line ("name · 4d · text…"); a tap on that line unfolds
 * it. Past the last indented level ([maxIndent]) a line says who it answers.
 */
@Composable
private fun ThreadLine(row: ThreadRow, thread: ThreadContext) {
    // The rails' taps outlive a change of the thread: its lines may have moved since.
    val fold by rememberUpdatedState(thread.fold)
    val item = row.item
    val isReply = row.depth == 0
    val line = MaterialTheme.colorScheme.outlineVariant
    val railPx = with(LocalDensity.current) { RAIL.toPx() }
    val gap = if (isReply) 12.dp else 4.dp
    Column(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                row.rails.forEachIndexed { i, id ->
                    val x = railPx * i + railPx / 2
                    drawLine(line, Offset(x, if (id == item.id) gap.toPx() else 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                }
            }
            .pointerInput(row.rails, row.folded) {
                detectTapGestures { tap -> row.rails.getOrNull((tap.x / railPx).toInt())?.let { fold(it, it != item.id || !row.folded) } }
            }
            .padding(start = RAIL * row.rails.size, top = gap),
    ) {
        // Deleted or hidden by Community moderation, answers under it shown: one line, no author or actions.
        if (PlaceholderLine(item)) return@Column
        if (row.folded) {
            FoldedLine(item, hidden = row.hidden, onProfile = thread.onProfile, onUnfold = { thread.fold(item.id, false) })
            return@Column
        }
        Column(Modifier.focused(item.id == thread.focusId || item.id == thread.answeringId), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Box(Modifier.fillMaxWidth().clickable { thread.fold(item.id, true) }) {
                PostHeader(item.call, thread.states, thread.onProfile, avatar = if (isReply) 42.dp else 34.dp, op = item.call.author == thread.opAuthor)
            }
            if (!row.indented && row.answered != null) {
                Text(
                    t(R.string.social_replying_to, displayName(row.answered, LocalNames.current)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PostContent(item.call, MaterialTheme.typography.bodyLarge, selectable = true, inThread = true)
            val target = if (isReply) PostTarget.onReply(item.id) else PostTarget.onComment(row.replyId, item.id)
            ActionBar(
                item, thread.myAddress, thread.canAct, AnswerAction.Reply,
                onLike = { thread.onLike(target) },
                onAnswer = { thread.onAnswer(Draft(t(R.string.social_what_comment), t(R.string.social_what_comment), target, item.call)) },
                onTip = { thread.onTip(item) },
                onWho = { thread.onWho(item) },
            )
        }
    }
}

/** A folded reply or comment: its author, its time, the start of its text and how many answers it hides. */
@Composable
private fun FoldedLine(item: SocialPost, hidden: Int, onProfile: (String) -> Unit, onUnfold: () -> Unit) {
    val styles = addressLinkStyles()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val content = LocalHiding.current
    val preview = when {
        content.hiding.hidesText(item.call, content.me) -> t(R.string.social_folded_hidden)
        item.call.author != content.me && item.call.author in content.hiding.muted -> t(R.string.social_folded_muted)
        content.hiding.leavesFeeds(item, content.me) -> t(R.string.social_folded_picture)
        ipfsCid(item.call.message) != null -> t(R.string.social_text_on_ipfs)
        item.call.message.isEmpty() && item.call.hasMedia -> t(R.string.social_media)
        else -> previewLine(item.call.message)
    }
    Row(Modifier.fillMaxWidth().clickable(onClick = onUnfold).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(item.call.author, 24.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            buildAnnotatedString { appendAddress(item.call.author, styles, onProfile) },
            Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text("  ·  ${ago(item.call.time)}  ·  ", style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, softWrap = false)
        Text(preview, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (hidden > 0) Text("  +$hidden", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** The reply or comment a thread was opened at: a light background behind it. */
@Composable
private fun Modifier.focused(focused: Boolean): Modifier =
    if (!focused) this
    else background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
