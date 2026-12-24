package io.github.truongfelix.idenanode

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The picture or video chosen for a message, sent as the website does: stored on IPFS, encrypted with a key of its own
 * that only the message carries, except in a public conversation. It is encrypted once ([sealed]): a message tried
 * again then finds its file stored already, and does not pay for it twice.
 */
class ChatMedia(
    val image: ImageDraft,
    /** Its name among the files kept on the phone ([ChatDraftStore]). */
    val id: String = UUID.randomUUID().toString(),
    kept: Pair<ByteArray, String>? = null,
) {
    /** The encrypted file and its key (base64). */
    val sealed: Pair<ByteArray, String> by lazy { kept ?: encryptIpfsFile(image.bytes) }

    /** What goes on IPFS in a conversation of [kind], and the key the message carries ("" when not encrypted). */
    fun stored(kind: String): Pair<ByteArray, String> = if (kind == KIND_PUBLIC) image.bytes to "" else sealed
}

/** The picture of [media], [size] pixels at most; null for a video or a sound, and while it is read. */
@Composable
private fun chosenPicture(media: ChatMedia, size: Int): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(null, media) {
        value = if (kindOfType(media.image.type) in setOf(MediaKind.VIDEO, MediaKind.AUDIO)) null
        else withContext(Dispatchers.Default) { decodeScaled(media.image.bytes, size) }
    }
    return picture
}

/** The media of a message on its way, in its bubble. */
@Composable
fun OutgoingMedia(media: ChatMedia) {
    val picture = chosenPicture(media, 600)
    if (picture == null) Text(draftLabel(media.image), style = MaterialTheme.typography.bodyMedium)
    else Image(picture, contentDescription = t(R.string.social_image_description), Modifier.heightIn(max = 300.dp).clip(RoundedCornerShape(8.dp)))
}

/** Over the message's text field: the media it carries, a tap for its size and cost, ✕ to take it out. */
@Composable
fun ChatMediaBar(media: ChatMedia, kind: String, picker: ImagePicker, onChange: (ChatMedia?) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var options by remember { mutableStateOf(false) }
    val picture = chosenPicture(media, 200)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.weight(1f).clickable { options = true },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                picture?.let {
                    Image(it, contentDescription = t(R.string.social_draft_image_description), Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                }
                Text(draftLabel(media.image) + " ›", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            SmallIconButton(Icons.Filled.Close, t(R.string.social_remove_image), muted) { onChange(null) }
        }
        // What became of the file (a moving picture sent still).
        media.image.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
    }
    if (options) ChatMediaSheet(media, kind, picker, onChange) { options = false }
}

/** The panel for a message's media: its sizes and cost, and who can open it in a conversation of [kind]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatMediaSheet(media: ChatMedia, kind: String, picker: ImagePicker, onChange: (ChatMedia?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { picker.loadFee(context) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DraftImageChoice(media.image, picker.feePerGas) { onChange(ChatMedia(it)) }
            Text(if (kind == KIND_PUBLIC) t(R.string.chat_media_public) else t(R.string.chat_media_private), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onDismiss(); onChange(null) }) { Text(t(R.string.social_remove_image_button)) }
                Spacer(Modifier.weight(1f))
                Button(onClick = onDismiss) { Text(t(R.string.social_done)) }
            }
        }
    }
}
