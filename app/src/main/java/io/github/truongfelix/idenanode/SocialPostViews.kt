package io.github.truongfelix.idenanode

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The time now (Unix seconds), moved on every 30 s while the tab is shown: the posts' ages follow it. */
val LocalNow = compositionLocalOf { System.currentTimeMillis() / 1000 }

/** How long ago [seconds] was ([timeAgo]): 5s, 10min, 7h, 1d, 5mo, 2y. */
@Composable
fun ago(seconds: Long): String = timeAgo(seconds, LocalNow.current)

/** The names of the contact list by lowercase address, shown instead of the addresses. */
val LocalNames = compositionLocalOf<Map<String, String>> { emptyMap() }

/** The accounts shown that act as vouched members ([vouchedMembers]), lowercase: their status reads "Vouched" (B-316). */
val LocalVouched = compositionLocalOf<Set<String>> { emptySet() }

/** The posts, replies and comments of a like or unlike sent and not read by the scan yet: liked or not ([SentList]). */
val LocalPendingLikes = compositionLocalOf<Map<Long, Boolean>> { emptyMap() }

/** Takes back the account's like of a v7 post, reply or comment (its id): the like pill once liked. */
val LocalUnlike = compositionLocalOf<(Long) -> Unit> { {} }

/** How an address shows as a link to its profile: the style, and the names to show. */
class AddressLink(val styles: TextLinkStyles, val names: Map<String, String>)

@Composable
fun addressLinkStyles() =
    AddressLink(TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)), LocalNames.current)

/** [address], by its name or shortened ([displayName]), as a link that opens its profile. */
fun AnnotatedString.Builder.appendAddress(address: String, styles: AddressLink, onProfile: (String) -> Unit) {
    withLink(LinkAnnotation.Clickable(address, styles.styles) { onProfile(address) }) { append(displayName(address, styles.names)) }
}

/**
 * The author of a post, reply or comment on two lines next to their avatar ([avatar] high): the name (or
 * the short address) with how long ago at the top right, then the state and age in the state's color. A tap on the avatar
 * or the name opens the profile.
 */
@Composable
fun PostHeader(
    call: PostCall,
    states: Map<String, AuthorIdentity>,
    onProfile: (String) -> Unit,
    avatar: Dp = 42.dp,
    compact: Boolean = false,
    op: Boolean = false,
) {
    // No state while the node is asked for it.
    val identity = states[call.author]?.among(call.author, LocalVouched.current)
    val styles = addressLinkStyles()
    val palette = statusPalette()
    // With large fonts the name keeps its line: what stands beside it goes under it.
    val below = largeFonts()
    if (compact) {
        // The feed's one line, as Reddit's: avatar, name, state, time, and ⋮ on the right; the name is cut first.
        Row(verticalAlignment = Alignment.CenterVertically) {
          Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            PersonAvatar(call.author, 32.dp, Modifier.clickable { onProfile(call.author) })
            Spacer(Modifier.width(8.dp))
            Text(
                buildAnnotatedString { appendAddress(call.author, styles, onProfile) },
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!below) {
                identity?.let { StatusText("  ·  " + it.status, palette(it.colorKey)) }
                BannedLabel(call.author)
                TimeText("  ·  " + ago(call.time))
            }
          }
          PostMenuButton(call)
        }
        if (below) Row(Modifier.padding(start = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            identity?.let { StatusText(it.status + "  ·  ", palette(it.colorKey)) }
            TimeText(ago(call.time))
            BannedLabel(call.author)
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(call.author, avatar, Modifier.clickable { onProfile(call.author) })
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            // The time stays at the top right; the name is cut first.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        buildAnnotatedString { appendAddress(call.author, styles, onProfile) },
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // A tag: the names are blue too.
                    if (op) Text(
                        "OP",
                        Modifier.padding(start = 8.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (!below) TimeText(ago(call.time))
                PostMenuButton(call)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                identity?.let {
                    Text(
                        it.label,
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette(it.colorKey),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (below) TimeText((if (identity != null) "  ·  " else "") + ago(call.time))
                BannedLabel(call.author)
            }
        }
    }
}

/** The state of a post's author, in the state's color. */
@Composable
private fun StatusText(text: String, color: Color) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)

/** How long ago a post was written. */
@Composable
private fun TimeText(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)

/**
 * A post of the feed: its start and its actions ([ActionBar]); a tap on the text or on the answers opens the thread, a tap
 * on the address the author's profile.
 */
@Composable
fun PostCard(
    post: SocialPost,
    states: Map<String, AuthorIdentity>,
    myAddress: String?,
    canAct: Boolean,
    onOpen: () -> Unit,
    onProfile: (String) -> Unit,
    onLike: () -> Unit,
    onTip: () -> Unit,
    onWho: () -> Unit,
    topicShown: TopicShown = TopicShown.AsTag,
) {
    val topic = post.topic?.takeIf { topicShown != TopicShown.Not }
    // Deleted by its author, or hidden by Community moderation, with answers under it: one line and the answers'
    // count, no author or actions.
    if (post.deleted || LocalModeration.current?.isPlaceholder(post) == true) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 12.dp)) {
            PlaceholderLine(post)
            QuietText(tp(R.plurals.social_thread_answers, replyCount(post), replyCount(post)), style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    // Flat, as Reddit's feed: the list draws a thin line between posts.
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PostHeader(post.call, states, onProfile, compact = true)
            if (topic != null) TopicTag(topic)
            PostContent(post.call, MaterialTheme.typography.bodyLarge, maxLines = FEED_TEXT_LINES, mediaMaxHeight = 220.dp)
        }
        ActionBar(post, myAddress, canAct, AnswerAction.Count(replyCount(post)), answerEnabled = true, onLike = onLike, onAnswer = onOpen, onTip = onTip, onWho = onWho)
    }
}

/** How a post card shows the post's topic: as a tag under the author, or not (the topic's page). */
enum class TopicShown { AsTag, Not }

/** The lines of a post's text in the feed; the thread shows all of it. */
const val FEED_TEXT_LINES = 8

/** A secondary button, with an [icon] before its text when given; a long text takes two lines. */
@Composable
fun Pill(text: String, enabled: Boolean, description: String? = null, icon: ImageVector? = null, onClick: () -> Unit) {
    OutlinedButton(
        onClick, if (description != null) Modifier.semantics { contentDescription = description } else Modifier, enabled = enabled,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        icon?.let { Icon(it, contentDescription = null, Modifier.padding(end = 8.dp).size(20.dp)) }
        Text(text)
    }
}

/** Who liked and who tipped [post], newest first, as idena.social's likes and tips lists; a tap on a line opens the profile. */
@Composable
fun WhoDialog(post: SocialPost, states: Map<String, AuthorIdentity>, onProfile: (String) -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        scrolls = false,
        onDismissRequest = onDismiss,
        title = { Text(t(R.string.social_who_title)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (post.likeCalls.isNotEmpty()) {
                    item { Text(tp(R.plurals.social_who_likes, post.likes, LIKE, post.likes), Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.titleSmall) }
                    items(post.likeCalls.sortedByDescending { it.height }, key = { it.hash }) { like ->
                        WhoRow(like.author, states[like.author], ago(like.time), null, onProfile)
                    }
                }
                if (post.tips.isNotEmpty()) {
                    item {
                        Text(
                            tp(R.plurals.social_who_tips, post.tips.size, tipText(post.tipTotal), post.tips.size),
                            Modifier.padding(top = 8.dp, bottom = 4.dp),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    items(post.tips.sortedByDescending { it.height }, key = { it.hash }) { tip ->
                        WhoRow(tip.from, states[tip.from], ago(tip.time), tip.validAmount?.let { "${tipText(it)} iDNA" }, onProfile)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(t(R.string.common_close)) } },
    )
}

/** One account of [WhoDialog]: its avatar, name and state, and on the right the iDNA it tipped, if any, and when. */
@Composable
private fun WhoRow(address: String, identity: AuthorIdentity?, time: String, amount: String?, onProfile: (String) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val palette = statusPalette()
    Row(Modifier.fillMaxWidth().clickable { onProfile(address) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(address, 32.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                displayName(address, LocalNames.current),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            identity?.among(address, LocalVouched.current)?.let {
                Text(it.label, style = MaterialTheme.typography.bodySmall, color = palette(it.colorKey), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            amount?.let { Text(it, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
            Text(time, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1)
        }
    }
}
