package io.github.truongfelix.idenanode

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/**
 * The full-screen editor of a post, reply or comment: the answered message in full above a text box of
 * a few lines, then an image (stored on IPFS, at a size chosen with its cost) and whether the text goes
 * on IPFS; the screen scrolls. The draft stays in [model] when the tab changes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Editor(model: SocialModel, draft: Draft, canPost: Boolean) {
    val focus = remember { FocusRequester() }
    val context = LocalContext.current
    val picker = rememberImagePicker(model)
    val imageNote = picker.note
    val feePerGas = picker.feePerGas
    LaunchedEffect(Unit) { focus.requestFocus() }
    val voice = rememberVoiceNote(model)
    val image = model.sending.draftImage
    // A picture chosen in the reply bar: its sizes' prices.
    LaunchedEffect(image != null) { if (image != null) picker.loadFee(context) }
    val text = model.sending.draftText
    ScreenFrame(
        draft.title, onClose = { model.sending.draft = null }, scroll = rememberScrollState(), closes = true,
        actions = {
            Button(
                onClick = model.sending::prepareDraft, Modifier.padding(end = 8.dp),
                enabled = canPost && (text.isNotBlank() || image != null) && !picker.preparing && !voice.recording,
            ) { Text(t(R.string.social_post_button), maxLines = 1) }
        },
    ) {
        draft.answering?.let {
            AppCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${displayName(it.author, model.names)}  ·  ${ago(it.time)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // The editor covers the pages: a profile opened from here would not be seen.
                    CompositionLocalProvider(LocalMentions provides null) {
                        PostContent(it, MaterialTheme.typography.bodyLarge, selectable = true, inThread = true)
                    }
                }
            }
        }
        UnfinishedDraft(model.sending, draft, enabled = !picker.preparing && !voice.recording)
        OutlinedTextField(
            value = text,
            onValueChange = { model.sending.draftText = it },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            placeholder = { Text(if (draft.answering == null) t(R.string.social_editor_whats_new) else t(R.string.social_editor_your_answer)) },
            minLines = 4,
            maxLines = 10,
        )
        if (draft.target == PostTarget.NEW_POST) {
            TopicField(model.sending.draftTopic, model.feed) { model.sending.draftTopic = it }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val idle = !picker.preparing && !voice.recording
            Pill(if (image == null) t(R.string.social_editor_image) else t(R.string.social_editor_other_image), enabled = idle, icon = AppIcons.Picture, onClick = picker::pick)
            Pill(t(R.string.social_editor_audio), enabled = idle, icon = AppIcons.Sound, onClick = picker::pickAudio)
            Pill(t(R.string.social_editor_files), enabled = idle, icon = AppIcons.Folder, onClick = picker::pickFile)
            if (voice.recording) Pill(voice.stopLabel, enabled = true, icon = AppIcons.Stop, onClick = voice::stop)
            // One media per post: Record once the draft's picture or file is removed.
            else Pill(t(R.string.social_editor_record), enabled = !picker.preparing && image == null, icon = AppIcons.Microphone, onClick = voice::record)
            FilterChip(selected = model.sending.textOnIpfs, onClick = { model.sending.textOnIpfs = !model.sending.textOnIpfs }, label = { Text(t(R.string.social_text_on_ipfs)) })
        }
        model.sending.sendStatus?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        imageNote?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        voice.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (image != null) {
            DraftImageChoice(image, feePerGas) { model.sending.draftImage = it }
            Pill(t(R.string.social_remove_image_button), enabled = true, icon = Icons.Filled.Close) { model.sending.draftImage = null }
        }
        if (model.sending.textOnIpfs) TextOnIpfsNote()
        // With Community moderation on, a banned account is told before it pays: its posts are not shown (B-308).
        model.moderation.takeIf { it.on }?.state?.activeBan(model.myAddress, model.moderation.epoch)?.let { ban ->
            Text(
                if (ban.permanent) t(R.string.mod_editor_banned_permanently) else t(R.string.mod_editor_banned_until, ban.endEpoch),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** The draft's picture as it will be sent, its sizes (each with its weight; [onChange] takes the one chosen) and what storing it costs. */
@Composable
fun DraftImageChoice(image: ImageDraft, feePerGas: BigDecimal?, onChange: (ImageDraft) -> Unit) {
    val cost = feePerGas?.let { t(R.string.social_image_cost, fee(storeToIpfsFeeEstimate(it, image.bytes.size))) } ?: t(R.string.social_image_cost_unknown)
    if (image.isAsIs) {
        DraftFile(image)
        image.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text(t(R.string.social_media_as_is_note, cost, kilobytes(image.bytes.size)), style = MaterialTheme.typography.bodySmall)
        return
    }
    DraftImage(image.bytes)
    image.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        image.sizes.forEach { (side, bytes) ->
            FilterChip(
                selected = side == image.chosen,
                onClick = { onChange(image.copy(chosen = side)) },
                label = { Text("$side px · ${kilobytes(bytes.size)}") },
            )
        }
    }
    Text(
        t(R.string.social_image_note, cost),
        style = MaterialTheme.typography.bodySmall,
    )
}

/** What "Text on IPFS" does. */
@Composable
fun TextOnIpfsNote() {
    LearnMore(t(R.string.social_text_on_ipfs_note), t(R.string.social_text_on_ipfs_note_more), title = t(R.string.social_text_on_ipfs))
}

/**
 * The picture picker of a draft (the editor's and the reply bar's): the picture chosen is encoded at its sizes into
 * the draft ([SocialSending.draftImage]); [note] says it is being prepared or why it was refused; [feePerGas] prices
 * the sizes.
 */
class ImagePicker(private val launch: () -> Unit, private val launchAudio: () -> Unit, private val launchFiles: () -> Unit) {
    var note by mutableStateOf<String?>(null)
    var feePerGas by mutableStateOf<BigDecimal?>(null)

    val preparing: Boolean
        get() = note == PREPARING_IMAGE

    fun pick() = launch()

    /** A sound file, from the phone's files. */
    fun pickAudio() = launchAudio()

    /**
     * A picture, video or sound from the phone's files (B-228): the photo picker lists only what Android has indexed,
     * a file saved by another app or in Download may be missing there.
     */
    fun pickFile() = launchFiles()

    /** Asks the node for [feePerGas] once (none when it does not answer). */
    suspend fun loadFee(context: Context) {
        if (feePerGas == null) feePerGas = withContext(Dispatchers.IO) { runCatching { SocialPosting(rpc(context)).feePerGas() }.getOrNull() }
    }
}

private val PREPARING_IMAGE: String
    get() = t(R.string.social_preparing_image)

@Composable
fun rememberImagePicker(model: SocialModel): ImagePicker = rememberImagePicker { model.sending.draftImage = it }

/** An [ImagePicker] giving what was chosen to [onPicked] (a message's media, [ChatMedia]). */
@Composable
fun rememberImagePicker(onPicked: (ImageDraft) -> Unit): ImagePicker {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    lateinit var picker: ImagePicker
    fun picked(uri: Uri?, audio: Boolean) {
        if (uri == null) return
        picker.note = PREPARING_IMAGE
        scope.launch {
            withContext(Dispatchers.Default) { runCatching { pickMedia(context, uri, audio) } }
                .onSuccess {
                    onPicked(it)
                    picker.note = null
                }
                .onFailure { picker.note = t(R.string.social_image_unusable, "${it.message}") }
            picker.loadFee(context)
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked(it, audio = false) }
    val audioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { picked(it, audio = true) }
    // A sound picked here is told by its type (pickMedia reads the picker's type).
    val filesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked(it, audio = false) }
    picker = remember {
        ImagePicker(
            { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            { audioLauncher.launch("audio/*") },
            // Every file: a provider may type a messenger's .ogg or a Download .mp4 as application/*; the first bytes decide.
            { filesLauncher.launch(arrayOf("*/*")) },
        )
    }
    return picker
}

/**
 * A voice note for the draft (B-223), in the post editor and the reply bar: [record] asks for the microphone the first
 * time, then records; [stop] makes it the draft's sound. [note] says why it failed or that it stopped at its limit.
 */
class VoiceNote(private val context: Context, private val recorder: VoiceRecorder, private val askMicrophone: () -> Unit) {
    var note by mutableStateOf<String?>(null)
    var elapsed by mutableIntStateOf(0)

    val recording: Boolean
        get() = recorder.recording

    val startedAt: Long
        get() = recorder.startedAt

    /** The Stop button's text, with the time recorded. */
    val stopLabel: String
        get() = t(R.string.social_editor_stop, playTime(elapsed))

    fun record() {
        note = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) recorder.start()
        else askMicrophone()
    }

    fun stop() = recorder.stop()

    fun cancel() = recorder.cancel()

    fun start() = recorder.start()
}

/** The draft's [VoiceNote], stopped without a sound when the screen holding it leaves. */
@Composable
fun rememberVoiceNote(model: SocialModel): VoiceNote {
    val context = LocalContext.current
    lateinit var voice: VoiceNote
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voice.start() else voice.note = t(R.string.social_record_refused)
    }
    voice = remember {
        lateinit var made: VoiceNote
        val recorder = VoiceRecorder(context) { result, limit ->
            result.onSuccess {
                // A limit reached is said with the note itself, so it goes when the note goes.
                val said = when (limit) {
                    VoiceLimit.SIZE -> t(R.string.social_record_limit_size, MAX_VOICE_BYTES / 1000)
                    VoiceLimit.TIME -> t(R.string.social_record_limit_time, MAX_VOICE_MS / 60_000)
                    null -> null
                }
                model.sending.draftImage = ImageDraft.asIs(it, VOICE_TYPE).copy(note = said)
                made.note = null
            }.onFailure { made.note = t(R.string.social_record_failed, "${it.message}") }
        }
        made = VoiceNote(context, recorder) { microphone.launch(Manifest.permission.RECORD_AUDIO) }
        made
    }
    DisposableEffect(voice) { onDispose { voice.cancel() } }
    LaunchedEffect(voice.recording) {
        while (voice.recording) {
            voice.elapsed = (SystemClock.elapsedRealtime() - voice.startedAt).toInt()
            delay(500)
        }
    }
    return voice
}

/** The draft's file sent as it is: a moving picture moving, a video or a sound in its player. */
@Composable
private fun DraftFile(image: ImageDraft) {
    when (val kind = kindOfType(image.type)) {
        MediaKind.VIDEO, MediaKind.AUDIO -> {
            val key = remember(image.bytes) { "draft" + image.bytes.contentHashCode().toUInt() }
            rememberMediaFile(key, image.bytes)?.let { MediaPlayerView(it, kind == MediaKind.VIDEO, 300.dp) }
        }
        else -> {
            val key = remember(image.bytes) { "draft" + image.bytes.contentHashCode() }
            AnimatedImage(key, image.bytes, 300.dp) { DraftImage(image.bytes) }
        }
    }
}

/** The image of the draft as it will be posted (decoded from the encoded bytes, so its quality shows). */
@Composable
private fun DraftImage(bytes: ByteArray) {
    val bitmap by produceState<ImageBitmap?>(null, bytes) {
        value = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = t(R.string.social_draft_image_description),
            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Fit,
        )
    }
}
