package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/* The posts, replies and comments saved for later: a private list, kept on the phone and in the exported lists file, never published. */

/** The posts saved, by transaction hash (lowercase), and what saves one or takes it out; null where nothing can be saved. */
class SavedAccess(private val hashes: Set<String>, val onSave: (hash: String, save: Boolean) -> Unit) {
    fun isSaved(call: PostCall): Boolean = call.hash.lowercase() in hashes
}

val LocalSaved = compositionLocalOf<SavedAccess?> { null }

/** Why a saved post shows as one line. */
enum class NotShown { NotRead, Blocked, Moderated, Deleted }

/** A saved post, in the thread of [threadId]; [why] it does not show, null when it does. */
data class SavedEntry(val hash: String, val threadId: Long? = null, val post: SocialPost? = null, val why: NotShown? = null)

/**
 * The entries of the [saved] posts, the last saved first: from the feed Community moderation shows ([moderated]), else from the
 * whole one ([scanned]), which still has those the moderators hid. Nothing of the accounts [blocked] shows, nor what
 * was written in their threads.
 */
fun savedEntries(saved: List<String>, moderated: ModeratedFeed, scanned: List<SocialPost>, blocked: Set<String>, me: String?): List<SavedEntry> {
    val wanted = saved.toHashSet()
    fun find(feed: List<SocialPost>): Map<String, Pair<Long, SocialPost>> {
        val found = HashMap<String, Pair<Long, SocialPost>>()
        for (thread in feed) for (node in withReplies(thread)) {
            val hash = node.call.hash.lowercase()
            if (hash in wanted) found[hash] = thread.id to node
        }
        return found
    }
    val shown = find(visibleFeed(moderated.feed, Hiding(blocked = blocked), me))
    val inFeed = find(moderated.feed)
    val read = if (scanned === moderated.feed) inFeed else find(scanned)
    return saved.asReversed().map { hash ->
        val (threadId, post) = shown[hash] ?: inFeed[hash] ?: read[hash] ?: return@map SavedEntry(hash, why = NotShown.NotRead)
        val why = when {
            hash !in inFeed || hash in moderated.placeholders -> NotShown.Moderated
            hash !in shown -> NotShown.Blocked
            post.deleted -> NotShown.Deleted
            else -> null
        }
        SavedEntry(hash, threadId, post, why)
    }
}

/** The posts saved, the last saved first, each as in the feed ([card]), or one line saying why not, with Remove. */
@Composable
fun SavedPostsView(model: SocialModel, listState: LazyListState, modifier: Modifier = Modifier, card: @Composable (threadId: Long, post: SocialPost) -> Unit) {
    val moderated = model.moderated
    val scanned = model.scannedFeed
    val entries = remember(model.savedPosts, moderated, scanned, model.blocked, model.myAddress) {
        savedEntries(model.savedPosts, moderated, scanned, model.blocked, model.myAddress)
    }
    LazyColumn(modifier, state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Text(
                t(R.string.social_saved_note), Modifier.padding(bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Until moderation's first read ends nothing is known to be hidden or not.
        if (model.moderation.loading && model.savedPosts.isNotEmpty()) {
            // The reading's own state: with the node off or syncing, it says why this waits.
            item { EmptyNote(model.scanStatus) }
            return@LazyColumn
        }
        if (entries.isEmpty()) item { EmptyNote(t(R.string.social_saved_none)) }
        items(entries, key = { it.hash }) { entry ->
            Column {
                if (entry.why == null) card(entry.threadId!!, entry.post!!)
                // The button under the text: beside it, a large font left no room for either.
                else Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    NotShownLine(entry, moderated)
                    OutlinedButton(onClick = { model.setPostSaved(entry.hash, false) }) { Text(t(R.string.social_unsave)) }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun NotShownLine(entry: SavedEntry, moderated: ModeratedFeed) {
    val text = when (entry.why) {
        NotShown.Moderated -> return ModeratedLine(moderated.placeholders[entry.hash].orEmpty())
        NotShown.Deleted -> t(R.string.social_post_deleted)
        NotShown.Blocked -> t(R.string.social_saved_blocked)
        else -> t(R.string.socialb_not_in_posts_read)
    }
    if (entry.why == NotShown.NotRead) Text(shortHash(entry.hash), style = MaterialTheme.typography.bodyLarge, maxLines = 1)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
