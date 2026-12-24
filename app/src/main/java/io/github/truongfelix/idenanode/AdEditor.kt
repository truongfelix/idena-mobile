package io.github.truongfelix.idenanode

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How long after the last change the form saves itself. */
private const val SAVE_AFTER_MS = 700L

/** A draft's id, texts and date across a rotation; its pictures are in the draft's files. */
private val DraftSaver = Saver<AdDraft?, ArrayList<String>>(
    save = { draft -> draft?.let { arrayListOf(it.id, it.title, it.desc, it.url, it.created.toString()) } ?: arrayListOf() },
    restore = { s -> if (s.size < 5) null else AdDraft(s[0], s[1], s[2], s[3], s[4].toLongOrNull() ?: 0) },
)

/**
 * The New ad form (or a draft's, [draftId]): how the ad shows, its title, description, link and one picture, from
 * which the app makes the thumbnail too ("Other thumbnail" picks another), then what is missing before the review.
 *
 * It saves itself as a draft on the phone, a moment after each change and when it is left ([onClose], with what is said
 * of it), so that nothing written is lost; a new ad left empty is not kept. [onReview] leaves it to send the draft of
 * this id to review.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdEditorScreen(draftId: String?, onClose: (String?) -> Unit, onReview: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { adStore(context) }
    val id = rememberSaveable { draftId ?: AdDraftStore.newId() }
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf<AdDraft?>(null) }
    var changed by rememberSaveable { mutableStateOf(false) }
    // The picture being prepared, kept until it is in the draft's files; [thumbOnly]: it is the thumbnail's.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var thumbOnly by rememberSaveable { mutableStateOf(false) }
    var thumb by remember { mutableStateOf<ByteArray?>(null) }
    var media by remember { mutableStateOf<ByteArray?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var previewing by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    // The picture chosen last could not be read or saved ([note] says why).
    var pictureFailed by remember { mutableStateOf(false) }
    // Why the draft could not be saved when it was left: asked before the changes are lost.
    var unsaved by remember { mutableStateOf<String?>(null) }
    val writes = remember { Mutex() }
    // The texts in the draft's file; null while it has none.
    var written by remember { mutableStateOf<AdDraft?>(null) }

    LaunchedEffect(id) {
        val saved = withContext(Dispatchers.IO) { runCatching { Triple(store.load(id), store.thumb(id), store.media(id)) }.getOrNull() }
        // Gone to review: it can no longer be changed.
        if (saved != null && saved.first.contract.isNotEmpty()) {
            onClose(null)
            return@LaunchedEffect
        }
        written = saved?.first
        if (draft == null) draft = saved?.first ?: AdDraft(id, created = System.currentTimeMillis())
        thumb = saved?.second
        media = saved?.third
        loaded = true
    }

    /** Writes the form as it is now, with pictures just chosen; one write at a time, each with the latest texts. */
    suspend fun save(newThumb: ByteArray? = null, newMedia: ByteArray? = null): Result<Unit> = writes.withLock {
        val now = draft ?: return@withLock Result.success(Unit)
        val pictures = newThumb != null || newMedia != null
        withContext(Dispatchers.IO) {
            runCatching {
                when {
                    // A new ad emptied again leaves nothing.
                    draftId == null && !pictures && isBlankAd(now, thumb != null || media != null) -> if (written != null) store.delete(id)
                    pictures || now != written -> store.edit(now.copy(title = now.title.trim(), desc = now.desc.trim()), newThumb, newMedia)
                }
            }
        }.onSuccess { written = if (draftId == null && !pictures && isBlankAd(now, thumb != null || media != null)) null else now }
    }

    fun leave(then: () -> Unit) {
        if (leaving) return
        if (!loaded) return onClose(null)
        leaving = true
        scope.launch {
            // A picture just chosen is saved too; the form stays with what went wrong with it.
            if (picked != null) {
                snapshotFlow { picked }.first { it == null }
                if (pictureFailed) {
                    leaving = false
                    return@launch
                }
            }
            save().onSuccess { then() }.onFailure { unsaved = it.message.toString() }
            leaving = false
        }
    }
    val close = {
        leave {
            val title = draft?.title.orEmpty().trim().ifEmpty { t(R.string.ads_untitled) }
            onClose(if (changed && written != null) t(R.string.ads_draft_saved, title) else null)
        }
    }

    LaunchedEffect(draft, loaded) {
        if (!loaded || !changed) return@LaunchedEffect
        delay(SAVE_AFTER_MS)
        save().onFailure { note = t(R.string.ads_not_saved, it.message.toString()) }
    }
    LaunchedEffect(picked, loaded) {
        val uri = picked?.let(Uri::parse) ?: return@LaunchedEffect
        if (!loaded) return@LaunchedEffect
        note = null
        pictureFailed = false
        withContext(Dispatchers.Default) { runCatching { if (thumbOnly) null to adThumb(context, uri) else adPictures(context, uri) } }
            .onSuccess { (big, small) ->
                changed = true
                save(small, big).onSuccess {
                    if (big != null) media = big
                    thumb = small
                }.onFailure {
                    pictureFailed = true
                    note = t(R.string.ads_not_saved, it.message.toString())
                }
            }
            .onFailure {
                pictureFailed = true
                note = t(R.string.ads_not_read, it.message.toString())
            }
        picked = null
    }
    val pictures = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { thumbOnly = false; picked = uri.toString() }
    }
    val otherThumb = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { thumbOnly = true; picked = uri.toString() }
    }
    BackHandler(onBack = close)

    val current = draft.takeIf { loaded }
    val content = current?.let { AdContent(it.title.trim(), it.desc.trim(), it.url.trim(), thumb, media) }
    ScreenFrame(
        if (draftId == null) t(R.string.ads_new_ad) else t(R.string.ads_edit_ad), close, modifier, scroll = rememberScrollState(),
        actions = { TextButton(onClick = { previewing = true }, enabled = current != null) { Text(t(R.string.ads_preview), maxLines = 1) } },
    ) {
        if (current == null || content == null) {
            BusyLine()
            return@ScreenFrame
        }
        val edit: (AdDraft) -> Unit = { changed = true; draft = it }
        val problems = adFieldProblems(current, hasPicture = thumb != null && media != null)
        QuietText(t(R.string.ads_preview_as_shown), style = MaterialTheme.typography.bodySmall)
        AdLinePreview(content)
        CountedField(t(R.string.ads_field_title), current.title, AD_TITLE_MAX) { edit(current.copy(title = it)) }
        CountedField(t(R.string.ads_field_description), current.desc, AD_DESC_MAX, singleLine = false) { edit(current.copy(desc = it)) }
        LinkField(current.url, problems[AdField.Link]) { edit(current.copy(url = it)) }
        SectionTitle(t(R.string.ads_picture))
        if (media != null || thumb != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AdImage(media, maxSide = AD_MEDIA_SIZE, Modifier.size(96.dp).clip(MaterialTheme.shapes.small), ContentScale.Fit)
                AdImage(thumb, maxSide = 160, Modifier.size(40.dp).clip(MaterialTheme.shapes.small))
                QuietText(t(R.string.ads_picture_made), Modifier.weight(1f), MaterialTheme.typography.bodySmall)
            }
        } else {
            QuietText(t(R.string.ads_picture_help), style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (media == null) t(R.string.ads_choose_picture) else t(R.string.ads_other_picture), enabled = picked == null, icon = AppIcons.Picture) {
                pictures.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            if (media != null) {
                Pill(t(R.string.ads_other_thumbnail), enabled = picked == null) { otherThumb.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            }
        }
        if (picked != null) BusyLine(t(R.string.ads_preparing_picture))
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        MissingCard(problems.values.toList())
        Button(onClick = { leave { onReview(id) } }, enabled = problems.isEmpty() && picked == null && !leaving, modifier = Modifier.fillMaxWidth()) {
            Text(t(R.string.ads_action_send_to_review))
        }
        OutlinedButton(onClick = close, enabled = !leaving, modifier = Modifier.fillMaxWidth()) { Text(t(R.string.ads_save_and_close)) }
        QuietText(t(R.string.ads_draft_stays), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
    }
    if (previewing && content != null) AdContentPreview(content) { previewing = false }
    unsaved?.let { reason ->
        AppDialog(
            onDismissRequest = { unsaved = null },
            title = { Text(t(R.string.ads_leave_title)) },
            text = { Text(t(R.string.ads_leave_unsaved, reason)) },
            confirmButton = { TextButton(onClick = { onClose(null) }, colors = dangerText()) { Text(t(R.string.ads_leave)) } },
            dismissButton = { TextButton(onClick = { unsaved = null }) { Text(t(R.string.ads_keep_editing)) } },
        )
    }
}

/** What is still to do before the ad can go to review ([problems]), or that it is ready. */
@Composable
private fun MissingCard(problems: List<String>) = PageCard {
    if (problems.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(t(R.string.ads_ready_for_review), style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        Text(t(R.string.ads_missing), style = MaterialTheme.typography.titleSmall)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { problems.forEach { QuietText("• $it") } }
    }
}

/** A text field with how much of [max] is used under it; the field takes no more. A longer text (a copied ad's) says so. */
@Composable
private fun CountedField(label: String, value: String, max: Int, singleLine: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(max)) },
        label = { Text(label) },
        supportingText = { Text(t(R.string.ads_characters, value.length, max)) },
        isError = value.length > max,
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else 3,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The link's field: what is wrong with it ([problem]) shows once the field was left, with the address completed when that is enough. */
@Composable
private fun LinkField(value: String, problem: String?, onChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val wrong = problem.takeIf { value.isNotBlank() && !focused }
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.trim()) },
        label = { Text(t(R.string.ads_field_link)) },
        placeholder = { Text("https://") },
        supportingText = if (wrong != null) ({ Text(wrong) }) else if (isDesktopLink(value)) ({ Text(t(R.string.ads_desktop_link)) }) else null,
        isError = wrong != null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
    )
    if (wrong != null) completedLink(value)?.let { fixed -> LinkButton(t(R.string.ads_use_link, fixed)) { onChange(fixed) } }
}
