package io.github.truongfelix.idenanode

import android.graphics.BitmapFactory
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * What a post shows: its text and media, as idena.social stores them (getMessage and getMedia in
 * idena.social-ui's asyncUtils.ts): in the transaction, or on IPFS as "ipfs://<cid>". IPFS content comes
 * only through the phone's own node ([IpfsStore]); nothing is asked of a public gateway.
 */

/** Where IPFS content stands: being fetched, fetched, gone from IPFS, or the node not answering. */
internal sealed interface Fetched {
    data object Loading : Fetched
    class Loaded(val bytes: ByteArray) : Fetched
    data object Unavailable : Fetched
    class Failed(val reason: String) : Fetched
}

/** Decoded images, kept while the app runs (about 24 MB), so that scrolling back does not decode again. */
internal val images = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

/** The content of [cid]: from the phone's files, else through the node; and how to try again. */
@Composable
internal fun rememberIpfs(cid: String): Pair<Fetched, () -> Unit> {
    val context = LocalContext.current
    var attempt by remember(cid) { mutableIntStateOf(0) }
    val state by produceState<Fetched>(Fetched.Loading, cid, attempt) {
        value = withContext(Dispatchers.IO) {
            IpfsStore.cached(context, cid)?.let { return@withContext Fetched.Loaded(it) }
            if (IpfsStore.isUnavailable(context, cid)) return@withContext Fetched.Unavailable
            try {
                IpfsStore.fetch(context, cid)?.let { Fetched.Loaded(it) } ?: Fetched.Unavailable
            } catch (e: Exception) {
                Fetched.Failed(e.message ?: t(R.string.social_no_answer))
            }
        }
    }
    return state to {
        IpfsStore.retry(context, cid)
        attempt++
    }
}

/** What is hidden ([Hiding]) and the identity's address ([me]): a text hidden shows folded, but never [me]'s own. */
class HiddenContent(val hiding: Hiding, val me: String?)

val LocalHiding = compositionLocalOf { HiddenContent(Hiding.None, null) }

/**
 * A post's text and media ([PostMediaList]); [showMedia] false shows a short mention instead of the media. [selectable] lets a
 * long press select the text to copy it: only where the whole text shows (the thread), since a tap on a preview
 * opens the thread. A text hidden ([LocalHiding]: by the user, or with a hidden word) shows as one line instead, a tap shows it.
 * [inThread]: a tap on the picture opens it full screen; in a list it opens the thread, as a tap on the text (B-73),
 * so a picture is seen with its post. With "Pictures in posts" at Tap to show, another's picture is one line, shown
 * (and downloaded) only on a tap in its thread.
 */
@Composable
fun PostContent(
    call: PostCall,
    style: TextStyle,
    maxLines: Int = Int.MAX_VALUE,
    showMedia: Boolean = true,
    mediaMaxHeight: Dp = 360.dp,
    selectable: Boolean = false,
    inThread: Boolean = false,
) {
    if (call.deleted) {
        Note(t(R.string.social_post_deleted))
        return
    }
    val hidden = LocalHiding.current
    var shown by remember(call.hash) { mutableStateOf(false) }
    if (!shown && call.author != hidden.me && call.hash.lowercase() in hidden.hiding.posts) {
        HiddenNote(byUser = true) { shown = true }
        return
    }
    val hides = { text: String -> !shown && call.author != hidden.me && hidden.hiding.words.matches(text) }
    // A text on IPFS is checked once fetched.
    var ipfsHidden by remember(call.hash) { mutableStateOf(false) }
    val cid = ipfsCid(call.message)
    when {
        cid != null -> IpfsText(cid, style, maxLines, selectable, hides, { ipfsHidden = it }) { shown = true }
        call.message.startsWith("ipfs://") -> Note(t(R.string.social_text_invalid_address))
        hides(call.message) -> {
            HiddenNote(byUser = false) { shown = true }
            return
        }
        call.message.isNotEmpty() -> PostText(call.message, style, maxLines, selectable)
    }
    if (call.hasMedia && !(ipfsHidden && !shown)) {
        val tapToShow = hidden.hiding.pictures == PicturesMode.TapToShow && call.author != hidden.me
        var mediaShown by remember(call.hash) { mutableStateOf(false) }
        val media = call.allMedia
        val kind = kindOfType(call.mediaType)
        when {
            !showMedia -> Note(t(R.string.social_media))
            tapToShow && !mediaShown && media.size > 1 && inThread -> TapToShow(t(R.string.social_media_several_tap, media.size)) { mediaShown = true }
            tapToShow && !mediaShown && media.size > 1 -> Note(t(R.string.social_media_several_open_post, media.size))
            tapToShow && !mediaShown && inThread -> TapToShow(kind) { mediaShown = true }
            // A video or a sound waits for its own tap in a list, whatever the setting ([PlayInList]).
            tapToShow && !mediaShown && kind != MediaKind.VIDEO && kind != MediaKind.AUDIO -> Note(t(R.string.social_picture_open_post))
            else -> PostMediaList(call.hash, media, mediaMaxHeight, inThread)
        }
    }
}

/** The line in place of a media of [kind] not shown (nor downloaded) until a tap. */
@Composable
private fun TapToShow(kind: MediaKind?, onShow: () -> Unit) = TapToShow(
    when (kind) {
        MediaKind.VIDEO -> t(R.string.social_video_tap)
        MediaKind.AUDIO -> t(R.string.social_audio_tap)
        else -> t(R.string.social_picture_tap)
    },
    onShow,
)

@Composable
private fun TapToShow(text: String, onShow: () -> Unit) {
    Text(
        text,
        Modifier.clickable(onClick = onShow),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * A message's media, in its bubble; a tap on a picture opens it full screen. With [ask] it is one line, shown (and
 * downloaded) only on a tap: a stranger's in Requests, or with "Pictures in posts" not at Show.
 */
@Composable
fun MessageMedia(message: ChatMessage, ask: Boolean) {
    var shown by remember(message.hash) { mutableStateOf(false) }
    when {
        message.lacksMedia -> Note(t(R.string.socialb_picture_not_shown))
        ask && !shown -> TapToShow(kindOfType(message.mediaType)) { shown = true }
        else -> MediaContent(MediaRef(message.hash, message.media, message.mediaType, message.mediaPassword), 300.dp, inThread = true, snug = true)
    }
}

/** A message's picture filling a square, as its conversation's details show them ([ChatDetailsView]); a tap opens it full screen. */
@Composable
fun MessagePicture(message: ChatMessage) =
    MediaContent(MediaRef(message.hash, message.media, message.mediaType, message.mediaPassword), 300.dp, inThread = true, cell = 1f)

@Composable
private fun PostText(text: String, style: TextStyle, maxLines: Int, selectable: Boolean) {
    if (selectable) SelectionContainer { LinkedText(text, style, maxLines, selectable = true) } else LinkedText(text, style, maxLines)
}

@Composable
private fun IpfsText(
    cid: String,
    style: TextStyle,
    maxLines: Int,
    selectable: Boolean,
    hides: (String) -> Boolean,
    onHidden: (Boolean) -> Unit,
    onShow: () -> Unit,
) {
    val (state, retry) = rememberIpfs(cid)
    when (state) {
        Fetched.Loading -> Note(t(R.string.social_loading_text))
        is Fetched.Loaded -> {
            val text = remember(state) { String(state.bytes, Charsets.UTF_8) }
            val hidden = hides(text)
            SideEffect { onHidden(hidden) }
            if (hidden) HiddenNote(byUser = false, onShow) else PostText(text, style, maxLines, selectable)
        }
        Fetched.Unavailable -> Unavailable(retry)
        is Fetched.Failed -> Note(t(R.string.social_scan_no_answer, state.reason))
    }
}

/**
 * A media to show: that of the post or message [hash], as it was sent ([media]: "ipfs://<cid>" or inline base64), its
 * declared [type] and, when it is encrypted on IPFS (a private message's), its key ([password]).
 */
private class MediaRef(val hash: String, val media: String, val type: String, val password: String = "", val place: Int = 0, val description: String? = null) {
    /** What names its inline bytes: a post's media after the first have their own names. */
    val key: String
        get() = if (place == 0) hash else "$hash-$place"
}

/** The pictures of a post ([kinds] of its media) as rows of places: two side by side, the last one alone when it is odd. */
fun pictureRows(kinds: List<MediaKind?>): List<List<Int>> =
    kinds.indices.filter { kinds[it] != MediaKind.VIDEO && kinds[it] != MediaKind.AUDIO }.chunked(2)

/**
 * The media of the post [hash]: one alone at its own shape; several as the website shows them, the pictures side by side,
 * cut to fill their place (a tap in the thread shows one whole), then each video and sound.
 */
@Composable
private fun PostMediaList(hash: String, media: List<PostMedia>, maxHeight: Dp, inThread: Boolean) {
    val rows = pictureRows(media.map { kindOfType(it.type) })
    val pictures = rows.flatten()
    val grid = pictures.size > 1
    val refs = media.mapIndexed { i, item ->
        MediaRef(hash, item.media, item.type, place = i, description = if (grid && i in pictures) t(R.string.social_image_of, pictures.indexOf(i) + 1, pictures.size) else null)
    }
    if (refs.size == 1) {
        MediaContent(refs[0], maxHeight, inThread)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { place ->
                    Box(Modifier.weight(1f).heightIn(min = 96.dp), contentAlignment = Alignment.Center) {
                        MediaContent(refs[place], maxHeight, inThread, cell = (if (row.size == 1) 2f else 1f).takeIf { grid })
                    }
                }
            }
        }
        refs.filterIndexed { i, _ -> i !in pictures }.forEach { MediaContent(it, maxHeight, inThread) }
    }
}

/**
 * A media: a picture, a moving picture, a video or a sound (inline or on IPFS); SVG is only mentioned. A video
 * or a sound in a list is a button until it is tapped ([PlayInList]). [snug]: a still picture takes its own width
 * only (a message's bubble). [cell]: the width over the height of its place among several, which the picture fills.
 */
@Composable
private fun MediaContent(ref: MediaRef, maxHeight: Dp, inThread: Boolean, snug: Boolean = false, cell: Float? = null) {
    val type = ref.type.lowercase()
    val kind = kindOfType(type)
    val playable = kind == MediaKind.VIDEO || kind == MediaKind.AUDIO
    when {
        ref.media.isEmpty() -> Note(t(R.string.social_media_too_large))
        type == "image/svg+xml" -> Note(t(R.string.social_media_svg))
        playable && !inThread -> PlayInList(ref, type, video = kind == MediaKind.VIDEO, maxHeight)
        else -> MediaBytes(ref, if (playable) t(R.string.social_loading_media) else t(R.string.social_loading_image)) { key, bytes ->
            if (playable) PlayableMedia(key, type, bytes, maxHeight) else PostImage(key, bytes, maxHeight, inThread, snug, cell, ref.description ?: t(R.string.social_image_description))
        }
    }
}

/** A video or a sound in a list: nothing is downloaded before the tap on its button, then it plays there. */
@Composable
private fun PlayInList(ref: MediaRef, type: String, video: Boolean, maxHeight: Dp) {
    var asked by remember(ref.key) { mutableStateOf(false) }
    if (asked) {
        MediaBytes(ref, t(R.string.social_loading_media)) { key, bytes -> PlayableMedia(key, type, bytes, maxHeight, playNow = true) }
        return
    }
    OutlinedButton(onClick = { asked = true }) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, Modifier.padding(end = 8.dp).size(20.dp))
        Text(t(if (video) R.string.social_media_play_video else R.string.social_media_play_audio))
    }
}

/**
 * The bytes of [ref], known by [content]'s key: its IPFS id, or the post's or message's hash for inline and encrypted
 * media.
 */
@Composable
private fun MediaBytes(ref: MediaRef, loading: String, content: @Composable (key: String, bytes: ByteArray) -> Unit) {
    val cid = ipfsCid(ref.media)
    when {
        cid != null -> {
            val (state, retry) = rememberIpfs(cid)
            when (state) {
                Fetched.Loading -> Note(loading)
                is Fetched.Loaded -> if (ref.password.isEmpty()) content(cid, state.bytes) else {
                    val opened = remember(state, ref.password) { decryptIpfsFile(state.bytes, ref.password) }
                    if (opened == null) Note(t(R.string.social_media_locked)) else content(ref.key, opened)
                }
                Fetched.Unavailable -> Unavailable(retry)
                is Fetched.Failed -> Note(t(R.string.social_scan_no_answer, state.reason))
            }
        }
        ref.media.startsWith("ipfs://") -> Note(t(R.string.social_media_invalid_address))
        else -> {
            val bytes = remember(ref.key) { runCatching { Base64.getDecoder().decode(ref.media) }.getOrNull() }
            if (bytes == null) Note(t(R.string.social_media_unreadable)) else content(ref.key, bytes)
        }
    }
}

/** A video or a sound declared as [type], played only when its file really is one ([playableKind]). */
@Composable
private fun PlayableMedia(key: String, type: String, bytes: ByteArray, maxHeight: Dp, playNow: Boolean = false) {
    val kind = remember(key) { playableKind(type, bytes) }
    if (kind == null) {
        Note(t(R.string.social_media_not_as_declared))
        return
    }
    val file = rememberMediaFile(key, bytes)
    if (file == null) Note(t(R.string.social_loading_media)) else MediaPlayerView(file, kind == MediaKind.VIDEO, maxHeight, playNow)
}

/**
 * An image decoded off the main thread, at most 1,080 pixels on its longer side; a GIF or an animated WebP moves. In a
 * thread ([inThread]) a tap shows it full screen, in a list the tap goes to the post (its thread). A still picture fills
 * the width, or takes its own only ([snug]), or fills its place among several ([cell]).
 */
@Composable
private fun PostImage(key: String, bytes: ByteArray, maxHeight: Dp, inThread: Boolean, snug: Boolean, cell: Float?, description: String) {
    val format = remember(key) { sniffFormat(bytes) }
    var open by remember(key) { mutableStateOf(false) }
    val tap = if (inThread) Modifier.clickable { open = true } else Modifier
    val place = when {
        cell != null -> Modifier.fillMaxWidth().aspectRatio(cell)
        snug -> Modifier.heightIn(max = maxHeight)
        else -> Modifier.fillMaxWidth().heightIn(max = maxHeight)
    }.clip(RoundedCornerShape(8.dp)).then(tap)
    if (format == MediaFormat.GIF || format == MediaFormat.ANIMATED_WEBP) {
        val animation by produceState<Pair<Boolean, AnimatedImageDrawable?>>(false to null, key) {
            value = true to withContext(Dispatchers.Default) { decodeAnimation(bytes) }
        }
        if (!animation.first) {
            Note(t(R.string.social_image_decoding))
            return
        }
        // A GIF of one frame is a still picture, below.
        animation.second?.let {
            AnimationView(it, place, description, fill = cell != null)
            if (open) AnimationViewer(key, bytes) { open = false }
            return
        }
    }
    // Side by side, it is kept smaller: several whole ones in each post of a list would fill the memory.
    val small = cell == 1f
    val name = if (small) "$key small" else key
    val decoded by produceState<Pair<Boolean, ImageBitmap?>>(false to images.get(name), name) {
        if (value.second == null) {
            val bitmap = withContext(Dispatchers.Default) { if (small) decodeScaled(bytes, CELL_SIDE) else decodeScaled(bytes) }
            bitmap?.let { images.put(name, it) }
            value = true to bitmap
        }
    }
    val bitmap = decoded.second
    when {
        bitmap != null -> Image(
            bitmap = bitmap,
            contentDescription = description,
            modifier = place,
            contentScale = if (cell != null) ContentScale.Crop else ContentScale.Fit,
        )
        // Android reads AVIF from version 12 on.
        decoded.first && format == MediaFormat.AVIF && Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> Note(t(R.string.social_image_avif_old_android))
        decoded.first -> Note(t(R.string.social_image_cannot_show))
        else -> Note(t(R.string.social_image_decoding))
    }
    if (open && bitmap != null) {
        val whole by produceState(bitmap, name) { if (small) withContext(Dispatchers.Default) { decodeScaled(bytes) }?.let { value = it } }
        ImageViewer(key, whole, bytes) { open = false }
    }
}

/** The longer side asked of a picture side by side with another, in pixels ([decodeScaled]). */
private const val CELL_SIDE = 720

/**
 * [bytes] as an image at most [maxSide] pixels on its longer side (the phone has little memory), or null
 * when Android cannot read it.
 */
internal fun decodeScaled(bytes: ByteArray, maxSide: Int = 1080): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

/**
 * A private message's text: as it is, or on IPFS ("ipfs://<cid>"), fetched through the node and opened with its key
 * ([password], [decryptIpfsText]) when the website stored it encrypted. [onText] gets the text once it shows. Not
 * selectable: a long press opens the message's actions, Copy among them.
 */
@Composable
fun MessageText(text: String, password: String, style: TextStyle, onText: (String) -> Unit) {
    val cid = ipfsCid(text)
    if (cid == null) {
        if (text.startsWith("ipfs://")) Note(t(R.string.social_text_invalid_address)) else {
            SideEffect { onText(text) }
            LinkedText(text, style)
        }
        return
    }
    val (state, retry) = rememberIpfs(cid)
    when (state) {
        Fetched.Loading -> Note(t(R.string.social_loading_text))
        is Fetched.Loaded -> {
            val opened = remember(state, password) { if (password.isEmpty()) String(state.bytes, Charsets.UTF_8) else decryptIpfsText(state.bytes, password) }
            if (opened == null) Note(t(R.string.social_text_locked)) else {
                SideEffect { onText(opened) }
                LinkedText(opened, style)
            }
        }
        Fetched.Unavailable -> Unavailable(retry)
        is Fetched.Failed -> Note(t(R.string.social_scan_no_answer, state.reason))
    }
}

/**
 * Content no node has: the note, then Retry on a line of its own, so that a long translation (French) never squeezes
 * the button off the screen (B-323).
 */
@Composable
private fun Unavailable(retry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Note(t(R.string.social_ipfs_gone))
        OutlinedButton(onClick = retry) { Text(t(R.string.social_retry)) }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The line in place of a text hidden ([byUser]: by the user, else for a hidden word); a tap shows the text. */
@Composable
private fun HiddenNote(byUser: Boolean, onShow: () -> Unit) {
    Text(
        if (byUser) t(R.string.social_hidden_by_you) else t(R.string.social_hidden_word),
        Modifier.clickable(onClick = onShow),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
