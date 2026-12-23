package io.github.truongfelix.idenanode

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The steps of making a flip but for its pictures ([FramesStep]): where one is, the words, the shuffled order and the
 * check before sending.
 */

/**
 * Where one is in the four steps: a check on those done, the number of the others, a name under each (the current one's
 * only with large fonts). A tap opens a step that [canOpen].
 */
@Composable
internal fun StepBar(step: FlipStep, canOpen: (FlipStep) -> Boolean, onOpen: (FlipStep) -> Unit) {
    val large = largeFonts()
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            FlipStep.entries.forEach { s ->
                val done = s < step
                val now = s == step
                val open = canOpen(s)
                val said = t(R.string.flip_step_of, s.ordinal + 1, FlipStep.entries.size, t(s.title))
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = open, role = Role.Button) { onOpen(s) }
                        .semantics(mergeDescendants = true) {
                            selected = now
                            if (done) stateDescription = t(R.string.flip_step_done)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StepLine(shown = s.ordinal > 0, passed = done || now)
                        Box(
                            Modifier.size(28.dp)
                                .background(if (now) colors.primary else if (done) colors.primaryContainer else Color.Transparent, CircleShape)
                                .then(if (now || done) Modifier else Modifier.border(1.dp, colors.outline, CircleShape))
                                .clearAndSetSemantics { contentDescription = said },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (done) Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(18.dp), tint = colors.onPrimaryContainer)
                            else Text("${s.ordinal + 1}", style = MaterialTheme.typography.labelMedium, color = if (now) colors.onPrimary else colors.onSurfaceVariant)
                        }
                        StepLine(shown = s.ordinal < FlipStep.entries.size - 1, passed = done)
                    }
                    if (!large) {
                        Text(
                            t(s.title), Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (now) colors.primary else colors.onSurfaceVariant, fontWeight = if (now) FontWeight.Bold else null,
                        )
                    }
                }
            }
        }
        if (large) Text(t(step.title), Modifier.fillMaxWidth().clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge, color = colors.primary, textAlign = TextAlign.Center)
    }
}

/** Half of the line between two steps. */
@Composable
private fun RowScope.StepLine(shown: Boolean, passed: Boolean) {
    val color = if (!shown) Color.Transparent else if (passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Box(Modifier.weight(1f).padding(horizontal = 4.dp).heightIn(min = 2.dp).background(color))
}

/** A step's [content], which scrolls, over its [actions], which stay at the foot of the screen. */
@Composable
internal fun StepPage(actions: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** The names of [pair]'s words, as the lists show them. */
internal fun pairTitle(words: List<Int>, keywords: List<Keyword>): String = words.mapNotNull { keywords.getOrNull(it)?.name?.uppercase() }.joinToString(" / ")

/** The words of the flip: every free pair with how far its draft is; the one chosen says what its words mean. */
@Composable
internal fun WordsStep(draft: FlipDraft, free: List<KeywordPair>, keywords: List<Keyword>, ready: Boolean, head: @Composable () -> Unit, onChoose: (KeywordPair) -> Unit, onNext: () -> Unit) {
    val context = LocalContext.current
    val saved by produceState(emptyMap<List<Int>, DraftGlance>(), free, draft.words) {
        value = withContext(Dispatchers.IO) { FlipDraftStore.glances(context, free) }
    }
    val current = remember(draft) { draft.glance() }
    StepPage(actions = {
        Button(onClick = onNext, enabled = ready, modifier = Modifier.weight(1f)) { Text(t(if (current.started) R.string.flip_continue else R.string.common_next)) }
    }) {
        head()
        Text(t(R.string.flip_words_intro), style = MaterialTheme.typography.bodyMedium)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            free.forEach { pair ->
                val chosen = pair.words == draft.words
                AppCard(
                    Modifier.fillMaxWidth().then(if (chosen) Modifier.border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), MaterialTheme.shapes.medium) else Modifier),
                ) {
                    Row(
                        Modifier.fillMaxWidth().selectable(chosen, enabled = ready, role = Role.RadioButton) { onChoose(pair) }.heightIn(min = 56.dp)
                            .padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = chosen, onClick = null)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(pairTitle(pair.words, keywords), style = MaterialTheme.typography.titleSmall)
                            if (chosen) pairWords(pair, keywords).filter { it.description.isNotEmpty() }.forEach {
                                QuietText("${it.name.uppercase()} · ${it.description}", style = MaterialTheme.typography.bodySmall)
                            }
                            (if (chosen) current else saved[pair.words])?.let { DraftLine(it) }
                        }
                    }
                }
            }
        }
        QuietText(t(R.string.flip_words_rules), style = MaterialTheme.typography.bodySmall)
    }
}

/** How far a draft is, in words and with its small pictures; nothing for one with nothing made. */
@Composable
internal fun DraftLine(glance: DraftGlance) {
    val text = glance.text() ?: return
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    if (glance.made > 0) {
        Row(Modifier.widthIn(max = 280.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) { glance.frames.forEach { FrameImage(it, Modifier.weight(1f)) } }
    }
}

/** Moves a picture one place: an arrow, read aloud as [description]. */
@Composable
internal fun MoveButton(icon: ImageVector, description: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.primary) }
}

/**
 * The protected frames in story order and in the shuffled order (B-205): it starts as the story; ▲ ▼ move a picture
 * of the shuffled order one place, Shuffle mixes all four, Reset goes back to the story. A tap opens a frame full size.
 */
@Composable
internal fun ShuffleStep(
    draft: FlipDraft,
    frames: List<ByteArray>,
    update: (FlipDraft) -> Unit,
    noiseBusy: Boolean,
    noiseError: Pair<Int, String>?,
    onNoise: (Int, NoiseEffects, Long) -> Unit,
    onNoiseClosed: () -> Unit,
    onNext: () -> Unit,
) {
    val shuffled = draft.shuffled ?: return
    var viewing by remember { mutableStateOf<ByteArray?>(null) }
    // The story picture whose noise is shown (B-215).
    var noiseOf by remember { mutableStateOf<Int?>(null) }
    val valid = isValidShuffle(shuffled, draft.antiAi)
    StepPage(actions = {
        OutlinedButton(onClick = { update(draft.copy(shuffled = randomShuffle(draft.antiAi))) }, modifier = Modifier.weight(1f)) { Text(t(R.string.flip_shuffle)) }
        Button(onClick = onNext, enabled = valid, modifier = Modifier.weight(1f)) { Text(t(R.string.common_next)) }
    }) {
        LearnMore(t(R.string.flip_shuffle_help), t(R.string.flip_shuffle_help_more))
        // The space of the arrows' column at the right, so that each title stands over its pictures.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t(R.string.flip_the_story), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(t(R.string.flip_shuffled_story), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Box(Modifier.size(width = 48.dp, height = 1.dp))
        }
        // Said above the pictures: it is why Next waits.
        if (!valid) Text(t(R.string.flip_shuffle_more), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        (0 until FLIP_FRAMES).forEach { i ->
            Column { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FrameImage(
                    frames.getOrNull(i),
                    Modifier.weight(1f).clickable { frames.getOrNull(i)?.let { viewing = it } },
                    label = if (i == draft.antiAi) t(R.string.flip_anti_ai) else null,
                )
                FrameImage(
                    frames.getOrNull(shuffled[i]),
                    Modifier.weight(1f).clickable { frames.getOrNull(shuffled[i])?.let { viewing = it } },
                    label = if (shuffled[i] == draft.antiAi) t(R.string.flip_anti_ai) else null,
                )
                Column {
                    MoveButton(Icons.Filled.KeyboardArrowUp, t(R.string.common_move_back, i + 1), i > 0) { update(draft.copy(shuffled = movedInOrder(shuffled, i, -1))) }
                    MoveButton(Icons.Filled.KeyboardArrowDown, t(R.string.common_move_on, i + 1), i < FLIP_FRAMES - 1) { update(draft.copy(shuffled = movedInOrder(shuffled, i, 1))) }
                }
            }
            // On a line of its own, so that both columns stay level (owner 2026-11-10).
            LinkButton(t(R.string.flip_noise_open, i + 1)) { noiseOf = i } }
        }
        LinkButton(t(R.string.flip_shuffle_reset), enabled = shuffled != STORY_ORDER) { update(draft.copy(shuffled = STORY_ORDER)) }
    }
    viewing?.let { FrameViewer(it) { viewing = null } }
    noiseOf?.let { slot ->
        NoiseEditor(
            slot + 1,
            draft.frames.getOrNull(slot),
            frames.getOrNull(slot),
            draft.noiseOf(slot) ?: NoiseEffects(),
            draft.noiseSeedOf(slot),
            noiseBusy,
            noiseError?.takeIf { it.first == slot }?.second,
            onChange = { effects, seed -> onNoise(slot, effects, seed) },
            onClose = {
                noiseOf = null
                onNoiseClosed()
            },
        )
    }
}

/** Something that may be wrong with a picture: a sign, and what it is. */
@Composable
internal fun IssueLine(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Warning, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

/** What validators report a flip for. */
private val REPORT_REASONS = listOf(
    R.string.flip_reason_keywords, R.string.flip_reason_order, R.string.flip_reason_text, R.string.flip_reason_enumerated, R.string.flip_reason_unrelated,
    R.string.flip_reason_waking_up, R.string.flip_reason_thumbs, R.string.flip_reason_inserted, R.string.flip_reason_inappropriate,
)

/** The last look at the flip: its two stories, what the phone finds in its pictures ([issues]), the reasons for a report, then Submit. */
@Composable
internal fun SubmitStep(
    draft: FlipDraft,
    words: List<Keyword>,
    frames: List<ByteArray>,
    issues: List<FlipIssue>,
    deadline: Instant?,
    enabled: Boolean,
    onPictures: () -> Unit,
    onSubmit: () -> Unit,
) {
    var viewing by remember { mutableStateOf<ByteArray?>(null) }
    viewing?.let { FrameViewer(it) { viewing = null } }
    val row = @Composable { title: String, order: List<Int> ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                order.forEach { i ->
                    val frame = frames.getOrNull(i)
                    FrameImage(
                        frame,
                        Modifier.weight(1f).clickable(onClickLabel = t(R.string.flip_full_size)) { viewing = frame }
                            .semantics { role = Role.Button; contentDescription = if (i == draft.antiAi) t(R.string.flip_anti_ai) else t(R.string.flip_editor_title, i + 1) },
                        label = if (i == draft.antiAi) t(R.string.flip_anti_ai) else "${i + 1}",
                    )
                }
            }
        }
    }
    StepPage(actions = { Button(onClick = onSubmit, enabled = enabled, modifier = Modifier.weight(1f)) { Text(t(R.string.flip_submit_flip)) } }) {
        Text(words.joinToString(" / ") { it.name.uppercase() }, style = MaterialTheme.typography.titleMedium)
        row(t(R.string.flip_the_story), STORY_ORDER)
        row(t(R.string.flip_shuffled_story), draft.shuffled ?: STORY_ORDER)
        if (issues.isNotEmpty()) PageCard {
            SectionTitle(t(R.string.flip_check_title))
            issues.forEach { IssueLine(it.text()) }
            QuietText(t(R.string.flip_check_fix), style = MaterialTheme.typography.bodySmall)
            LinkButton(t(R.string.flip_check_change), onClick = onPictures)
        }
        PageCard {
            SectionTitle(t(R.string.flip_check_self))
            QuietText(t(R.string.flip_check_self_text), style = MaterialTheme.typography.bodySmall)
            REPORT_REASONS.forEach {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium)
                    Text(t(it), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        PageCard {
            Text(t(R.string.flip_submit_info), style = MaterialTheme.typography.bodyMedium)
            QuietText(t(R.string.flip_keep_running), style = MaterialTheme.typography.bodySmall)
            deadline?.let { QuietText(t(R.string.flip_accepted_until, dateFormat.format(it)), style = MaterialTheme.typography.bodySmall) }
        }
    }
}
