package io.github.truongfelix.idenanode

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The pictures of the flip being made: the story as a board of four frames, the notes that plan it, and what can be done
 * with the frame chosen (camera, gallery, edit, remove, move, the opt-in search, the anti-AI picture).
 */

/** The gallery for up to [max] pictures (two at least), in the order they are tapped where Android can (it ignores the extra else). */
private class PickPictures(max: Int) : ActivityResultContracts.PickMultipleVisualMedia(max) {
    override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent =
        super.createIntent(context, input).putExtra("android.provider.extra.PICK_IMAGES_IN_ORDER", true)
}

/** What the phone finds in the own pictures of [draft] ([flipIssues]), measured again when one changes. */
@Composable
internal fun rememberFlipIssues(draft: FlipDraft): List<FlipIssue> {
    val issues by produceState(emptyList<FlipIssue>(), draft.frames, draft.originals, draft.edits, draft.antiAi) {
        // Advice: a picture that cannot be measured says nothing.
        value = withContext(Dispatchers.Default) { runCatching { measuredIssues(draft) }.getOrDefault(emptyList()) }
    }
    return issues
}

private fun measuredIssues(draft: FlipDraft): List<FlipIssue> {
    val looks = draft.frames.mapIndexed { i, frame ->
        if (frame == null || !draft.isOwn(i)) null else framePixels(frame)?.let { pictureLook(it, WORK_WIDTH, WORK_HEIGHT) }
    }
    val small = draft.originals.mapIndexed { i, original ->
        original != null && BitmapFactory.Options().apply { inJustDecodeBounds = true }.let {
            BitmapFactory.decodeByteArray(original, 0, original.size, it)
            isTooSmall(it.outWidth, it.outHeight, draft.edits[i])
        }
    }
    return flipIssues(looks, small)
}

/** The anti-AI frame of [draft] from its search pictures, its story pictures or both, by [source] ([adversarialSources]). */
private fun makeAdversarial(draft: FlipDraft, source: AdversarialSource): ByteArray? {
    val random = kotlin.random.Random(java.security.SecureRandom().nextLong())
    val pool = adversarialSources(draft.sources, draft.storyFrames, source, random)
    if (pool.isEmpty()) return null
    val chosen = List(FLIP_FRAMES) { pool[it % pool.size] }
    val pixels = chosen.map { framePixels(it) ?: return null }
    // A picture used twice is mirrored the second time, so that the four differ.
    val four = pixels.mapIndexed { i, p -> if (i >= pool.size) mirrored(p, WORK_WIDTH) else p }
    return jpeg(adversarialFrame(four, WORK_WIDTH, WORK_HEIGHT, random), WORK_WIDTH, WORK_HEIGHT)
}

/** What was removed from a frame, for Undo. */
private class RemovedPicture(val slot: Int, val from: FlipDraft)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FramesStep(draft: FlipDraft, words: List<Keyword>, issues: List<FlipIssue>, change: ((FlipDraft) -> FlipDraft) -> Unit, onNext: () -> Unit) {
    val context = LocalContext.current
    // The draft shown when a picture is chosen: the camera and the gallery answer later.
    val latest by rememberUpdatedState(draft)
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableIntStateOf(draft.emptySlots.firstOrNull() ?: draft.storySlots.first()) }
    var note by remember { mutableStateOf<String?>(null) }
    // Pictures being read and cut: nothing else changes the frames meanwhile.
    var preparing by remember { mutableStateOf(false) }
    var removed by remember { mutableStateOf<RemovedPicture?>(null) }
    var planning by rememberSaveable { mutableStateOf(false) }
    var searchOn by remember { mutableStateOf(FlipDraftStore.searchOn(context)) }
    var askSearch by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf(FlipDraftStore.adversarialSource(context)) }
    var askOwn by remember { mutableStateOf(false) }
    var askBack by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var viewing by remember { mutableStateOf<ByteArray?>(null) }
    // The tries to make the anti-AI picture: "Make a new one" starts another after a failure too.
    var tries by remember { mutableIntStateOf(0) }

    /** [next] with its anti-AI picture to make again when it takes the story pictures. */
    fun refreshed(next: FlipDraft) = if (next.antiAiUsesStory(source)) next.withoutAntiAi() else next

    /**
     * New pictures ([read] gives their files) in the frames [slots], one each: what could be read is kept in every case,
     * the other frames stay as they are. The next empty frame is then selected. [left]: pictures that had no frame.
     */
    fun addPictures(read: List<() -> ByteArray>, slots: List<Int>, left: Int = 0) {
        if (preparing || slots.isEmpty()) return
        preparing = true
        removed = null
        note = null
        scope.launch {
            val made = read.zip(slots).map { (bytes, slot) ->
                slot to withContext(Dispatchers.IO) { runCatching { originalJpeg(bytes()).let { it to editedFrame(it, FrameEdit()) } } }
            }
            val good = made.mapNotNull { (slot, result) -> result.getOrNull()?.let { slot to it } }
            if (good.isNotEmpty()) change { now ->
                val next = good.fold(now) { d, (slot, picture) -> d.withPicture(slot, picture.second, picture.first, FrameEdit()) }
                (next.emptySlots.firstOrNull() ?: good.last().first).let { selected = it }
                refreshed(next)
            }
            val failed = made.size - good.size
            note = listOfNotNull(
                if (failed == 1 && made.size == 1) made[0].second.exceptionOrNull()?.message ?: t(R.string.flip_android_cannot_read)
                else if (failed > 0) tp(R.plurals.flip_some_unreadable, failed, failed) else null,
                if (left > 0) tp(R.plurals.flip_pictures_left_out, left, left) else null,
            ).joinToString(" ").ifEmpty { null }
            preparing = false
        }
    }

    /** The picture at [slot] placed in its frame with [edit]. */
    fun place(slot: Int, original: ByteArray, edit: FrameEdit) {
        if (preparing) return
        preparing = true
        note = null
        scope.launch {
            withContext(Dispatchers.Default) { runCatching { editedFrame(original, edit) } }
                .onSuccess { frame -> change { refreshed(it.withPicture(slot, frame, original, edit)) } }
                .onFailure { note = it.message }
            preparing = false
        }
    }

    fun remove(slot: Int) {
        removed = RemovedPicture(slot, draft)
        note = null
        change { refreshed(it.withoutPicture(slot)) }
        selected = slot
    }

    fun undo(what: RemovedPicture) {
        removed = null
        val frame = what.from.frames[what.slot] ?: return
        change { now ->
            if (now.frames[what.slot] != null || !now.isOwn(what.slot)) now
            else refreshed(now.copy(
                frames = now.frames.toMutableList().also { it[what.slot] = frame },
                originals = now.originals.toMutableList().also { it[what.slot] = what.from.originals[what.slot] },
                edits = now.edits.toMutableList().also { it[what.slot] = what.from.edits[what.slot] },
                noise = now.noise.toMutableList().also { it[what.slot] = what.from.noise[what.slot] },
            ))
        }
    }

    fun move(slot: Int, by: Int) {
        removed = null
        change { it.withMoved(slot, by) }
        selected = slot + by
    }

    val cameraFile = remember { File(context.cacheDir, "camera/flip.jpg") }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) addPictures(listOf { cameraFile.readBytes() }, slotsForPictures(latest, selected, 1))
    }
    val onePicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) addPictures(listOf { readImage(context, uri) }, slotsForPictures(latest, selected, 1))
    }
    val empty = draft.emptySlots.size
    val severalPictures = rememberLauncherForActivityResult(remember(empty) { PickPictures(empty.coerceAtLeast(2)) }) { uris ->
        val slots = slotsForPictures(latest, selected, uris.size)
        // An older gallery may give more than asked.
        addPictures(uris.map { uri -> { readImage(context, uri) } }, slots, left = uris.size - slots.size)
    }
    // Several at once while several frames are empty; in place of a picture, one.
    val several = draft.frames[selected] == null && empty > 1
    fun openGallery() {
        val images = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        if (several) severalPictures.launch(images) else onePicture.launch(images)
    }

    // The anti-AI frame is made once the pictures it takes are there.
    LaunchedEffect(draft.frames, draft.sources, draft.adversarial, draft.ownPicture, source, tries) {
        val slot = draft.antiAi ?: return@LaunchedEffect
        if (draft.frames[slot] == null && (draft.emptySlots.isEmpty() || !draft.antiAiUsesStory(source))) {
            val made = withContext(Dispatchers.Default) { runCatching { makeAdversarial(draft, source) }.getOrNull() }
            if (made == null) note = t(R.string.flip_anti_ai_failed)
            else change { now ->
                if (now.antiAi == slot && now.frames[slot] == null) now.copy(frames = now.frames.toMutableList().also { it[slot] = made }) else now
            }
        }
    }

    /** The anti-AI picture again in its place: the own picture there is dropped. */
    fun backToAntiAi() = change { now ->
        val slot = now.adversarial
        now.withoutPicture(slot).copy(ownPicture = false, shuffled = null)
    }

    StepPage(actions = {
        Button(onClick = onNext, enabled = draft.complete && !preparing, modifier = Modifier.weight(1f)) {
            Text(
                when {
                    draft.complete -> t(R.string.flip_next_protect)
                    empty > 0 -> tp(R.plurals.flip_pictures_missing, empty, empty)
                    else -> t(R.string.flip_making_anti_ai)
                },
                textAlign = TextAlign.Center,
            )
        }
    }) {
        TextWithAction(action = { LinkButton(t(R.string.flip_plan)) { planning = true } }) {
            Text(words.joinToString(" / ") { it.name.uppercase() }, style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (0 until FLIP_FRAMES).chunked(2).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    line.forEach { slot ->
                        StoryTile(draft, slot, slot == selected, issues.filter { slot in it.slots }, Modifier.weight(1f)) {
                            // A tap selects a frame; the frame selected opens: the gallery when it is empty, else its picture.
                            val frame = draft.frames[slot]
                            when {
                                slot != selected -> selected = slot
                                preparing -> Unit
                                frame == null -> if (draft.isOwn(slot)) openGallery()
                                draft.isOwn(slot) -> editing = slot
                                else -> viewing = frame
                            }
                        }
                    }
                }
            }
        }
        if (preparing) BusyLine(t(R.string.flip_preparing_picture))
        note?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        removed?.let { what ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                QuietText(t(R.string.flip_picture_removed, what.slot + 1), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                TextButton(onClick = { undo(what) }, enabled = !preparing) { Text(t(R.string.flip_undo)) }
            }
        }
        PageCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(if (selected == draft.antiAi) t(R.string.flip_anti_ai_picture) else t(R.string.flip_editor_title, selected + 1), Modifier.weight(1f))
                MoveButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, t(R.string.common_move_back, selected + 1), selected > 0 && !preparing) { move(selected, -1) }
                MoveButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, t(R.string.common_move_on, selected + 1), selected < FLIP_FRAMES - 1 && !preparing) { move(selected, 1) }
            }
            if (selected == draft.antiAi) {
                Text(t(R.string.flip_adversarial_info), style = MaterialTheme.typography.bodySmall)
                Text(t(R.string.flip_made_from), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        AdversarialSource.Both to R.string.flip_source_both,
                        AdversarialSource.Story to R.string.flip_source_story,
                        AdversarialSource.Search to R.string.flip_source_search,
                    ).forEach { (choice, label) ->
                        FilterChip(selected = source == choice, onClick = {
                            if (source != choice) {
                                source = choice
                                FlipDraftStore.setAdversarialSource(context, choice)
                                change { it.withoutAntiAi() }
                            }
                        }, label = { Text(t(label)) })
                    }
                }
                if (source != AdversarialSource.Story) {
                    QuietText(
                        if (draft.sources.isEmpty()) t(R.string.flip_no_search_pictures) else t(R.string.flip_search_pictures_ready, draft.sources.size),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (empty == 0 || !draft.antiAiUsesStory(source)) {
                        OutlinedButton(onClick = { note = null; tries++; change { it.withoutAntiAi() } }, enabled = !preparing) { Text(t(R.string.flip_new_anti_ai)) }
                    }
                    draft.frames[selected]?.let { frame -> OutlinedButton(onClick = { viewing = frame }) { Text(t(R.string.flip_full_size)) } }
                    LinkButton(t(R.string.flip_use_own_picture), enabled = !preparing) { askOwn = true }
                }
            } else {
                issues.filter { selected in it.slots }.forEach { IssueLine(it.text()) }
                val filled = draft.frames[selected] != null
                draft.notes[selected].takeIf { it.isNotBlank() && filled }?.let { QuietText(it) }
                if (filled) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { editing = selected }, enabled = !preparing) { Text(t(R.string.flip_edit_picture)) }
                        OutlinedButton(onClick = { remove(selected) }, enabled = !preparing, colors = dangerOutlined()) { Text(t(R.string.common_remove)) }
                    }
                    Text(t(R.string.flip_replace_with), style = MaterialTheme.typography.titleSmall)
                } else if (several) {
                    QuietText(tp(R.plurals.flip_gallery_several, empty, empty), style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { openGallery() }, enabled = !preparing) { Text(t(R.string.flip_gallery)) }
                    OutlinedButton(onClick = {
                        cameraFile.parentFile?.mkdirs()
                        camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", cameraFile))
                    }, enabled = !preparing) { Text(t(R.string.flip_camera)) }
                }
                if (draft.ownPicture && selected == draft.adversarial) {
                    LinkButton(t(R.string.flip_back_to_anti_ai), enabled = !preparing) { if (draft.frames[selected] == null) backToAntiAi() else askBack = true }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SectionTitle(t(R.string.flip_image_search))
                QuietText(t(R.string.flip_image_search_sources), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = searchOn, onCheckedChange = { on ->
                if (on) askSearch = true else { searchOn = false; FlipDraftStore.setSearchOn(context, false) }
            }, Modifier.semantics { contentDescription = t(R.string.flip_image_search) })
        }
        if (searchOn) {
            SearchPanel(words, canUseForAntiAi = !draft.ownPicture && source != AdversarialSource.Story, onPick = { bytes ->
                if (draft.isOwn(selected)) addPictures(listOf { bytes }, listOf(selected))
            }, onSources = { sources ->
                change { it.copy(sources = sources.take(8)).withoutAntiAi() }
            })
        }
    }

    if (planning) StoryPlan(draft) { notes ->
        planning = false
        change { it.copy(notes = notes) }
    }
    if (askSearch) {
        AppDialog(
            onDismissRequest = { askSearch = false },
            title = { Text(t(R.string.flip_search_ask_title)) },
            text = {
                LearnMore(t(R.string.flip_search_ask_text), t(R.string.flip_search_ask_text_more), style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                TextButton(onClick = { askSearch = false; searchOn = true; FlipDraftStore.setSearchOn(context, true) }) { Text(t(R.string.flip_turn_on)) }
            },
            dismissButton = { TextButton(onClick = { askSearch = false }) { Text(t(R.string.common_cancel)) } },
        )
    }
    if (askOwn) {
        // The desktop's "Unlock image": the anti-AI picture stays the advice.
        AppDialog(
            onDismissRequest = { askOwn = false },
            title = { Text(t(R.string.flip_own_ask_title)) },
            text = { Text(t(R.string.flip_own_ask_text)) },
            confirmButton = {
                TextButton(onClick = {
                    askOwn = false
                    change { now -> now.copy(ownPicture = true, frames = now.frames.toMutableList().also { it[now.adversarial] = null }, shuffled = null) }
                    selected = draft.adversarial
                }) { Text(t(R.string.flip_own_confirm)) }
            },
            dismissButton = { TextButton(onClick = { askOwn = false }) { Text(t(R.string.flip_own_keep_anti_ai)) } },
        )
    }
    if (askBack) {
        AppDialog(
            onDismissRequest = { askBack = false },
            title = { Text(t(R.string.flip_back_ask_title)) },
            text = { Text(t(R.string.flip_back_ask_text)) },
            confirmButton = { TextButton(onClick = { askBack = false; backToAntiAi() }) { Text(t(R.string.flip_back_confirm)) } },
            dismissButton = { TextButton(onClick = { askBack = false }) { Text(t(R.string.flip_back_keep_mine)) } },
        )
    }
    editing?.let { slot ->
        val original = draft.originals[slot] ?: draft.frames[slot] ?: return@let
        FrameEditor(slot + 1, original, draft.edits[slot], onClose = { editing = null }) { edit ->
            editing = null
            // Done without a change keeps the frame, and the anti-AI picture made from it.
            if (edit != draft.edits[slot].normalized() || draft.originals[slot] == null) place(slot, original, edit)
        }
    }
    viewing?.let { FrameViewer(it) { viewing = null } }
}

/**
 * The frame [slot] of the board: its picture with its place, or what goes there (the note of the plan, else the part of
 * the story); a sign when something was found in it ([issues]).
 */
@Composable
private fun StoryTile(draft: FlipDraft, slot: Int, selected: Boolean, issues: List<FlipIssue>, modifier: Modifier, onClick: () -> Unit) {
    val own = draft.isOwn(slot)
    val frame = draft.frames[slot]
    val name = if (own) t(R.string.flip_editor_title, slot + 1) else t(R.string.flip_anti_ai_picture)
    val hint = when {
        !own -> t(if (draft.emptySlots.isEmpty()) R.string.flip_making_anti_ai else R.string.flip_tile_auto)
        else -> draft.notes[slot].ifBlank { t(storyPart(draft, slot)) }
    }
    val said = (listOf(name) + (if (frame == null) listOf(hint) + (if (own) listOf(t(R.string.flip_tile_empty)) else emptyList()) else issues.map { it.text() })).joinToString(". ")
    Box(
        modifier.clickable(role = Role.Button, onClick = onClick).semantics {
            this.selected = selected
            contentDescription = said
        },
    ) {
        FrameImage(frame, Modifier.fillMaxWidth().clearAndSetSemantics {}, selected = selected, label = if (own) "${slot + 1}" else t(R.string.flip_anti_ai))
        if (frame == null) {
            Column(Modifier.align(Alignment.Center).padding(horizontal = 8.dp).padding(bottom = 16.dp).clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
                if (own) Icon(Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    hint, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center, maxLines = if (largeFonts()) 2 else 3, overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (issues.isNotEmpty()) {
            Box(Modifier.align(Alignment.TopEnd).padding(8.dp).background(MaterialTheme.colorScheme.surface, CircleShape).padding(4.dp)) {
                Icon(Icons.Filled.Warning, contentDescription = null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** The plan of the story: a short note for each of its pictures, kept when the window closes, whichever way. */
@Composable
private fun StoryPlan(draft: FlipDraft, onDone: (List<String>) -> Unit) {
    // An ArrayList at each change: a state that can be saved.
    var notes by rememberSaveable { mutableStateOf<List<String>>(ArrayList(draft.notes)) }
    val slots = draft.storySlots
    AppDialog(
        onDismissRequest = { onDone(notes) },
        title = { Text(t(R.string.flip_plan)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(t(R.string.flip_plan_text), style = MaterialTheme.typography.bodyMedium)
                slots.forEach { slot ->
                    OutlinedTextField(
                        value = notes[slot],
                        onValueChange = { text -> notes = ArrayList(notes).also { it[slot] = text.replace('\n', ' ').take(MAX_STORY_NOTE) } },
                        label = { Text("${slot + 1}. ${t(storyPart(draft, slot))}") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = if (slot == slots.last()) ImeAction.Done else ImeAction.Next),
                    )
                }
                QuietText(t(R.string.flip_plan_local), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onDone(notes) }) { Text(t(R.string.flip_editor_done)) } },
    )
}

/**
 * The search: the words (or a text) to the sources at once ([PictureSearch]), a grid of pictures that grows as
 * each answers; a tap takes one for the selected frame.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchPanel(words: List<Keyword>, canUseForAntiAi: Boolean, onPick: (ByteArray) -> Unit, onSources: (List<ByteArray>) -> Unit) {
    val context = LocalContext.current
    val appVersion = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0" }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(words.firstOrNull()?.name.orEmpty()) }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    var pending by remember { mutableStateOf<Set<PictureSource>>(emptySet()) }
    var failed by remember { mutableStateOf<Map<PictureSource, String>>(emptyMap()) }
    var searched by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val searches = remember { mutableListOf<Job>() }
    val thumbnails = remember { HashMap<String, ByteArray>() }

    fun search(text: String) {
        query = text
        // A new search drops what the last one has not given yet.
        searches.forEach { it.cancel() }
        searches.clear()
        results = emptyList()
        failed = emptyMap()
        pending = PictureSource.entries.toSet()
        searched = true
        status = null
        PictureSource.entries.forEach { source ->
            searches += scope.launch {
                withContext(Dispatchers.IO) { runCatching { PictureSearch.search(source, text, appVersion) } }
                    .onSuccess { found -> results = (results + found).distinct() }
                    .onFailure { failed = failed + (source to pictureSearchError(it)) }
                pending = pending - source
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            words.forEach { w -> Pill(w.name, enabled = true) { search(w.name) } }
            if (words.size == 2) Pill(t(R.string.flip_search_both), enabled = true) { search("${words[0].name} ${words[1].name}") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = query, onValueChange = { query = it.take(100) }, singleLine = true, modifier = Modifier.weight(1f), label = { Text(t(R.string.flip_search_pictures)) })
            Button(onClick = { search(query) }, enabled = query.isNotBlank()) { Text(t(R.string.flip_search)) }
        }
        (if (searched) pictureSearchStatus(pending, failed, results.size) else null)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (results.isNotEmpty()) {
            Text(t(R.string.flip_search_tap), style = MaterialTheme.typography.bodySmall)
            if (canUseForAntiAi) TextButton(onClick = {
                status = t(R.string.flip_getting_anti_ai)
                scope.launch {
                    val picked = withContext(Dispatchers.IO) {
                        results.shuffled().take(12).mapNotNull { url -> thumbnails[url] ?: runCatching { PictureSearch.thumbnail(url, appVersion) }.getOrNull() }.take(8)
                    }
                    status = if (picked.size >= FLIP_FRAMES) null else t(R.string.flip_not_enough_pictures)
                    if (picked.size >= FLIP_FRAMES) onSources(picked)
                }
            }) { Text(t(R.string.flip_use_for_anti_ai)) }
            LazyVerticalGrid(
                GridCells.Fixed(3),
                Modifier.fillMaxWidth().height(360.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(results, key = { it }) { url ->
                    val bytes by produceState(thumbnails[url], url) {
                        if (value == null) value = withContext(Dispatchers.IO) { runCatching { PictureSearch.thumbnail(url, appVersion) }.getOrNull() }?.also { thumbnails[url] = it }
                    }
                    FrameImage(bytes, Modifier.fillMaxWidth().clickable(enabled = bytes != null) { bytes?.let(onPick) })
                }
            }
        }
    }
}
