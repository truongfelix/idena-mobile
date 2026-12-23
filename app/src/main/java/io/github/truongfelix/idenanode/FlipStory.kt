package io.github.truongfelix.idenanode

import androidx.annotation.StringRes

/*
 * The rules of the making screen that need no screen: which frames new pictures go to, what a picture of the story is
 * for, how far a draft is, and which steps can be opened.
 */

/** The longest note of a story picture ([FlipDraft.notes]). */
const val MAX_STORY_NOTE = 120

/** The steps of making a flip. */
enum class FlipStep(@StringRes val title: Int) {
    Words(R.string.flip_step_words), Frames(R.string.flip_step_pictures), Shuffle(R.string.flip_step_shuffle), Submit(R.string.flip_step_submit),
}

/**
 * Whether a tap opens step [to] from [now]: every step before it; after it, the pictures always, the shuffle once the
 * [draft]'s pictures are there (they are protected on the way), and the submission only from the shuffle with an order
 * that breaks the story. While its pictures are [preparing], none after them: the one on its way must be in the flip.
 */
fun canOpenStep(now: FlipStep, to: FlipStep, draft: FlipDraft, preparing: Boolean = false): Boolean = when {
    to == now -> false
    preparing && to > FlipStep.Frames -> false
    to < now || to == FlipStep.Frames -> true
    to == FlipStep.Shuffle -> draft.complete
    else -> now == FlipStep.Shuffle && draft.complete && draft.shuffled?.let { isValidShuffle(it, draft.antiAi) } == true
}

/** The frames of the story: all four, or three beside the anti-AI one. */
val FlipDraft.storySlots: List<Int>
    get() = (0 until FLIP_FRAMES).filter { isOwn(it) }

/** The frames of the story that have no picture yet, in order. */
val FlipDraft.emptySlots: List<Int>
    get() = storySlots.filter { frames[it] == null }

/**
 * Where [count] pictures chosen at once go: a single one to the frame [selected] (in place of its picture, if any),
 * several to the empty frames of the story, in order. Fewer frames than pictures when they do not all fit.
 */
fun slotsForPictures(draft: FlipDraft, selected: Int, count: Int): List<Int> = when {
    count <= 0 -> emptyList()
    count == 1 && draft.isOwn(selected) -> listOf(selected)
    else -> draft.emptySlots.take(count)
}

/** What the story picture at [slot] is for: how the story begins, what happens (and next, with four), how it ends. */
@StringRes
fun storyPart(draft: FlipDraft, slot: Int): Int {
    val slots = draft.storySlots
    return when (slots.indexOf(slot)) {
        0 -> R.string.flip_plan_begin
        slots.size - 1 -> R.string.flip_plan_end
        1 -> R.string.flip_plan_happens
        else -> R.string.flip_plan_then
    }
}

/**
 * This draft without the picture at [slot]; its note stays. The orders of the frames name places, so the shuffled one
 * stays too.
 */
fun FlipDraft.withoutPicture(slot: Int): FlipDraft = copy(
    frames = frames.toMutableList().also { it[slot] = null },
    originals = originals.toMutableList().also { it[slot] = null },
    edits = edits.toMutableList().also { it[slot] = FrameEdit() },
    noise = noise.toMutableList().also { it[slot] = null },
)

/** This draft with its anti-AI picture to make again when, made from [source], it takes the story pictures. */
fun FlipDraft.refreshed(source: AdversarialSource): FlipDraft = if (antiAiUsesStory(source)) withoutAntiAi() else this

/** This draft with the frame at [slot] moved one place by [by]: the anti-AI mark, the original, edit, noise and note move with it. */
fun FlipDraft.withMoved(slot: Int, by: Int): FlipDraft {
    val to = slot + by
    if (slot !in 0 until FLIP_FRAMES || to !in 0 until FLIP_FRAMES) return this
    fun <T> swapped(list: List<T>) = list.toMutableList().also { it[slot] = list[to]; it[to] = list[slot] }
    return copy(
        frames = swapped(frames),
        originals = swapped(originals),
        edits = swapped(edits),
        noise = swapped(noise),
        notes = swapped(notes),
        adversarial = when (adversarial) {
            slot -> to
            to -> slot
            else -> adversarial
        },
        shuffled = null,
    )
}

/** What a list of keyword pairs shows of a pair's draft: its [frames] (story order), which one is made by the app ([antiAi]) and whether it has notes. */
class DraftGlance(val frames: List<ByteArray?>, val antiAi: Int?, val notes: Boolean) {
    /** The story pictures the draft needs, and those it has. */
    val needed: Int
        get() = if (antiAi == null) FLIP_FRAMES else FLIP_FRAMES - 1
    val made: Int
        get() = frames.indices.count { it != antiAi && frames[it] != null }

    /** Whether something was made for the pair. */
    val started: Boolean
        get() = made > 0 || notes

    /** How far the draft is, in words; null when nothing is made. */
    fun text(): String? = when {
        made >= needed -> t(R.string.flip_draft_ready)
        made > 0 -> t(R.string.flip_draft_pictures, made, needed)
        notes -> t(R.string.flip_draft_notes)
        else -> null
    }
}

/** [DraftGlance] of the draft on the screen. */
fun FlipDraft.glance() = DraftGlance(frames, antiAi, notes.any { it.isNotBlank() })
