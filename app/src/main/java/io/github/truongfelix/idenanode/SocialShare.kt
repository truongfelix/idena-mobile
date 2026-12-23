package io.github.truongfelix.idenanode

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Sharing a post, reply or comment with Android's share sheet: its text, its author and its page on the website.
 * Everything in it is public already: a name given on this phone only never goes in ([LocalPublicName]).
 */

private const val SITE = "https://idena.social"

/** The most characters of a post's text a share holds; the link leads to the rest. */
const val MAX_SHARED_TEXT = 1_000

/** An author's public name by address: the one of their profile, or the short address; not the one given on this phone. */
val LocalPublicName = staticCompositionLocalOf<(String) -> String> { ::shortAddress }

/**
 * The website's page of [post] (a post, reply or comment), as its own "Copy link" writes it: /post/<id>, the id of an
 * older contract's behind its version, which the website numbers from 1 (its v6 is [SocialVersion.name] v12 here).
 */
fun postLink(post: SocialPost): String {
    val version = versionNamed(post.call.version)
    val index = SOCIAL_VERSIONS.indexOf(version)
    val id = post.id + OLDER_ID_SPAN * index
    return "$SITE/post/" + if (version.isCurrent) "$id" else "v${SOCIAL_VERSIONS.size - index}:$id"
}

private val POST_LINK = Regex("^https?://(?:www\\.)?idena\\.social/post/(?:v(\\d{1,3})(?::|%3a))?(\\d{1,15})/?(?:[?#].*)?$", RegexOption.IGNORE_CASE)

/** The id in the app of the post whose page on the website [url] is ([postLink]); null for any other address. */
fun linkedPost(url: String): Long? {
    val (version, number) = POST_LINK.matchEntire(url)?.destructured ?: return null
    val id = number.toLong()
    if (version.isEmpty()) return id
    val index = SOCIAL_VERSIONS.size - version.toInt()
    // Past the span the id would be another version's.
    return if (index in 1..SOCIAL_VERSIONS.lastIndex && id < OLDER_ID_SPAN) SOCIAL_VERSIONS[index].appId(id) else null
}

/** The thread holding the post, reply or comment [id], as opened ([threadPost]); null when it was not read or does not show. */
fun threadOf(feed: List<SocialPost>, id: Long, hiding: Hiding, me: String?): SocialPost? {
    fun holds(post: SocialPost): Boolean = post.id == id || post.replies.any(::holds)
    return feed.firstOrNull(::holds)?.let { threadPost(feed, it.id, hiding, me) }?.takeIf(::holds)
}

/** What a share holds: the text ([MAX_SHARED_TEXT] at most; none for a picture alone), who wrote it, the link. */
fun shareText(name: String, text: String, link: String): String {
    val whole = text.trim()
    val shown = if (whole.length <= MAX_SHARED_TEXT) whole else whole.takeWhole(MAX_SHARED_TEXT).trimEnd() + "…"
    return if (shown.isEmpty()) "$name\n$link" else "$shown\n\n— $name\n$link"
}

/** [text] of [call] as a share holds it: nothing when the reader hides it ([hidden]), the link alone then leads to it. */
fun sharedText(call: PostCall, text: String, hidden: HiddenContent): String =
    if (call.author != hidden.me && (hidden.hiding.hidesText(call, hidden.me) || hidden.hiding.words.matches(text))) "" else text

/**
 * Opens Android's share sheet for [post], by [name]; a text kept on IPFS goes in when the phone has it already, one
 * that is [hidden] never does ([sharedText]): the sheet would show it.
 */
suspend fun sharePost(context: Context, post: SocialPost, name: String, hidden: HiddenContent) {
    val message = post.call.message
    val text = if (!message.startsWith("ipfs://")) message else withContext(Dispatchers.IO) {
        runCatching {
            ipfsCid(message)?.let { IpfsStore.cached(context, it) }?.takeIf { it.size <= MAX_IPFS_FILE }?.toString(Charsets.UTF_8)
        }.getOrNull()
    }.orEmpty()
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText(name, sharedText(post.call, text, hidden), postLink(post)))
    context.startActivity(Intent.createChooser(send, null))
}
