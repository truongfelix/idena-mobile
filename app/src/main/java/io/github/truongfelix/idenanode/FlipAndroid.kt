package io.github.truongfelix.idenanode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/*
 * The Android side of making a flip: frames from photos (cut to 4:3), JPEG, the drafts kept in the app's
 * files, and the choice of the opt-in picture search ([PictureSearch]).
 */

/** The size of a frame while the flip is made (4:3, cut down to [FLIP_WIDTH] x [FLIP_HEIGHT] at the end). */
const val WORK_WIDTH = 480
const val WORK_HEIGHT = 360

/** The picture [bytes] cut to 4:3 around its middle and scaled to [width] x [height], as ARGB pixels; null when Android cannot read it. */
fun framePixels(bytes: ByteArray, width: Int = WORK_WIDTH, height: Int = WORK_HEIGHT): IntArray? {
    val source = decodeUpright(bytes, maxOf(width, height)) ?: return null
    val ratio = width.toFloat() / height
    val crop = if (source.width.toFloat() / source.height > ratio) {
        val w = (source.height * ratio).toInt()
        Rect((source.width - w) / 2, 0, (source.width - w) / 2 + w, source.height)
    } else {
        val h = (source.width / ratio).toInt()
        Rect(0, (source.height - h) / 2, source.width, (source.height - h) / 2 + h)
    }
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(out).drawBitmap(source, crop, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
    return IntArray(width * height).also { out.getPixels(it, 0, width, 0, 0, width, height) }
}

/** [pixels] ([width] x [height]) as a bitmap. */
fun pixelBitmap(pixels: IntArray, width: Int, height: Int): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)

/** [pixels] ([width] x [height]) scaled to [toWidth] x [toHeight] and encoded as JPEG at [quality]. */
fun jpeg(pixels: IntArray, width: Int, height: Int, toWidth: Int = width, toHeight: Int = height, quality: Int = 90): ByteArray {
    var bitmap = pixelBitmap(pixels, width, height)
    if (toWidth != width || toHeight != height) bitmap = Bitmap.createScaledBitmap(bitmap, toWidth, toHeight, true)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
    return out.toByteArray()
}

/** A frame of the flip as protected and sent: [FLIP_WIDTH] x [FLIP_HEIGHT], JPEG at [FLIP_JPEG_QUALITY]. */
fun flipFrameJpeg(protectedPixels: IntArray): ByteArray =
    jpeg(protectedPixels, WORK_WIDTH, WORK_HEIGHT, FLIP_WIDTH, FLIP_HEIGHT, FLIP_JPEG_QUALITY)

/**
 * The flip being made for a keyword pair, kept in the app's files ([FlipDrafts]) so that it survives the app: the
 * pair, the frames in story order (JPEG at [WORK_WIDTH] x [WORK_HEIGHT]; the anti-AI one made from [sources]),
 * which frame is the anti-AI one, and the shuffled order. Each own picture keeps its original ([originals], at most
 * [ORIGINAL_MAX_SIDE]) and how it fills its frame ([edits]), so that it can be edited again.
 */
data class FlipDraft(
    val pairId: Int,
    /** The pair's two words: the draft belongs to them. */
    val words: List<Int>,
    val frames: List<ByteArray?> = List(FLIP_FRAMES) { null },
    val adversarial: Int = randomAdversarialSlot(),
    /** The pictures the anti-AI frame is made from (JPEG, work size), at most 8. */
    val sources: List<ByteArray> = emptyList(),
    val shuffled: List<Int>? = null,
    /** The picture each frame was made from (JPEG); null where there is none, or for a draft of 0.3.0 and earlier. */
    val originals: List<ByteArray?> = List(FLIP_FRAMES) { null },
    val edits: List<FrameEdit> = List(FLIP_FRAMES) { FrameEdit() },
    /** The anti-AI frame's place holds an own picture instead (B-163): the flip has four own pictures. */
    val ownPicture: Boolean = false,
    /**
     * The noise effects each frame was protected with (B-215), with the [frameTag] of the frame they were for: they
     * count only while the slot holds that frame (two slots with the same picture keep their own).
     */
    val noise: List<SlotNoise?> = List(FLIP_FRAMES) { null },
    /** What the user wrote to plan each story picture, at most [MAX_STORY_NOTE] characters; kept in the draft only, never sent. */
    val notes: List<String> = List(FLIP_FRAMES) { "" },
) {
    /** What frame [slot] was protected with, or null when it has none (a new or changed picture). */
    fun slotNoise(slot: Int): SlotNoise? {
        val frame = frames.getOrNull(slot) ?: return null
        return noise.getOrNull(slot)?.takeIf { it.frame == frameTag(frame) }
    }

    /** The noise effects frame [slot] was protected with ([slotNoise]). */
    fun noiseOf(slot: Int): NoiseEffects? = slotNoise(slot)?.effects

    /** The seed frame [slot]'s grain was drawn with ([slotNoise]). */
    fun noiseSeedOf(slot: Int): Long? = slotNoise(slot)?.seed

    /** This draft with frame [slot] protected with [effects], its grain drawn with [seed]. */
    fun withNoise(slot: Int, effects: NoiseEffects, seed: Long): FlipDraft {
        val frame = frames.getOrNull(slot) ?: return this
        return copy(noise = noise.toMutableList().also { it[slot] = SlotNoise(frameTag(frame), effects.normalized(), seed) })
    }

    /** Whether every story frame is chosen and the anti-AI frame is made. */
    val complete: Boolean
        get() = frames.all { it != null }

    /** The anti-AI frame's place, or null when the flip has four own pictures. */
    val antiAi: Int?
        get() = if (ownPicture) null else adversarial

    /** Whether [slot] holds an own picture (one the user chose), not the anti-AI picture. */
    fun isOwn(slot: Int): Boolean = slot != antiAi

    /** The pictures of the story, the anti-AI frame left out. */
    val storyFrames: List<ByteArray>
        get() = frames.filterIndexed { i, f -> isOwn(i) && f != null }.map { it!! }

    /** Whether the anti-AI picture made from [source] takes story pictures: it is made again when one changes. */
    fun antiAiUsesStory(source: AdversarialSource): Boolean = source != AdversarialSource.Search || sources.size < FLIP_FRAMES

    /** This draft with no anti-AI picture yet (made again from its pictures); unchanged with four own pictures. */
    fun withoutAntiAi(): FlipDraft = if (ownPicture) this else copy(frames = frames.toMutableList().also { it[adversarial] = null })

    /** This draft with [frame] at [slot], made from [original] with [edit]. */
    fun withPicture(slot: Int, frame: ByteArray, original: ByteArray, edit: FrameEdit): FlipDraft = copy(
        frames = frames.toMutableList().also { it[slot] = frame },
        originals = originals.toMutableList().also { it[slot] = original },
        edits = edits.toMutableList().also { it[slot] = edit },
    )
}

/**
 * The noise effects a slot's frame was protected with, the seed of its grain (the noise window starts from it, so the
 * grain stays put while only a value changes), and that frame's [frameTag].
 */
data class SlotNoise(val frame: String, val effects: NoiseEffects, val seed: Long?)

/** The longer side of a picture kept as a frame's original. */
const val ORIGINAL_MAX_SIDE = 1280

/** The flips being made ([FlipDrafts], one per keyword pair), the flip sent last, and the image search choice. */
object FlipDraftStore {
    private fun drafts(context: Context) = FlipDrafts(File(context.filesDir, "flips"))

    // The order of the writes of each pair's draft ([DraftWriteOrder]); a write and a clear never run at the same time.
    private val orders = HashMap<String, DraftWriteOrder>()

    fun order(words: List<Int>): DraftWriteOrder = synchronized(orders) { orders.getOrPut(draftKey(words)) { DraftWriteOrder() } }

    /** Saves [draft] when [ticket] is still the newest write of its pair (see [DraftWriteOrder]). */
    fun save(context: Context, draft: FlipDraft, ticket: DraftWriteOrder.Ticket) = synchronized(this) {
        if (order(draft.words).claim(ticket)) drafts(context).save(draft)
    }

    /** See [FlipDrafts.open]. */
    fun open(context: Context, free: List<KeywordPair>, sent: List<Int>?, account: String, epoch: Int): FlipDraft? =
        synchronized(this) { drafts(context).open(free, sent, account, epoch) }

    /** See [FlipDrafts.switchTo]. */
    fun switchTo(context: Context, pair: KeywordPair): FlipDraft = synchronized(this) { drafts(context).switchTo(pair) }

    /** See [FlipDrafts.setLast]: the flip screen opens on the pair [words] next. */
    fun setLast(context: Context, words: List<Int>) = synchronized(this) { drafts(context).setLast(words) }

    /** See [FlipDrafts.glance]; the pairs without a draft are left out. */
    fun glances(context: Context, pairs: List<KeywordPair>): Map<List<Int>, DraftGlance> =
        synchronized(this) { drafts(context).let { d -> pairs.mapNotNull { pair -> d.glance(pair)?.let { pair.words to it } }.toMap() } }

    /** The draft [ask] is for, or null when it has none. */
    fun load(context: Context, ask: PictureAsk): FlipDraft? = synchronized(this) { drafts(context).load(KeywordPair(ask.pairId, ask.words, false)) }

    /** See [changeDraft]. */
    fun change(context: Context, ask: PictureAsk, since: DraftWriteOrder.Ticket, by: (FlipDraft) -> FlipDraft): Boolean =
        synchronized(this) { changeDraft(drafts(context), order(ask.words), KeywordPair(ask.pairId, ask.words, false), since, by) }

    /** Forgets the draft of the pair [words], and every write of it still on its way. */
    fun clear(context: Context, words: List<Int>) = synchronized(this) {
        order(words).clear()
        drafts(context).clear(words)
    }

    private fun sentFile(context: Context) = File(context.filesDir, "flips/sent.json")

    /** The flip sent last from this phone, by any account, while it may not be in a block yet ([SentFlip]). */
    fun sent(context: Context): SentFlip? = runCatching { SentFlip.fromJson(JSONObject(sentFile(context).readText())) }.getOrNull()

    fun setSent(context: Context, sent: SentFlip?) {
        val file = sentFile(context)
        if (sent == null) file.delete() else { file.parentFile?.mkdirs(); file.writeText(sent.toJson().toString()) }
    }

    /** Forgets the flip sent last and its draft once it is among the [published] flips: in a block, it needs no second try. */
    fun forgetCounted(context: Context, published: List<String>, made: List<MadeFlip>) {
        val sent = sent(context)?.takeIf { it.hash in published } ?: return
        made.find { it.cid == sent.hash }?.let { clear(context, it.words) }
        setSent(context, null)
    }

    /** What the anti-AI picture is made from (B-200); [AdversarialSource.Both] until chosen. */
    fun adversarialSource(context: Context): AdversarialSource =
        AdversarialSource.of(runCatching { File(context.filesDir, "flips/adversarial_source").readText().trim() }.getOrNull())

    fun setAdversarialSource(context: Context, source: AdversarialSource) {
        val file = File(context.filesDir, "flips/adversarial_source")
        file.parentFile?.mkdirs()
        file.writeText(source.key)
    }

    private const val SEARCH_ON = "picture_search_on"

    // 0.1.74 and earlier: the search asked DuckDuckGo only (dropped since); that agreement does not cover today's sources.
    private const val DUCK_SEARCH_ON = "search_on"

    /** Whether the user agreed to the picture search ([PictureSource]: its sources); off until then. */
    fun searchOn(context: Context): Boolean = File(context.filesDir, "flips/$SEARCH_ON").exists()

    fun setSearchOn(context: Context, on: Boolean) {
        val file = File(context.filesDir, "flips/$SEARCH_ON")
        file.parentFile?.mkdirs()
        File(context.filesDir, "flips/$DUCK_SEARCH_ON").delete()
        if (on) file.createNewFile() else file.delete()
    }
}

/** The flips this phone sent, in the app's files ([MadeFlips]). */
object MadeFlipStore {
    private fun flips(context: Context) = MadeFlips(File(context.filesDir, "flips"))

    /** See [MadeFlips.ask]. */
    @Synchronized
    fun ask(context: Context, flip: MadeFlip, frames: List<ByteArray>) = flips(context).ask(flip, frames)

    /** See [MadeFlips.forgetAsked]. */
    @Synchronized
    fun forgetAsked(context: Context, flip: MadeFlip) = flips(context).forgetAsked(flip)

    /** See [MadeFlips.sent]. */
    @Synchronized
    fun sent(context: Context, flip: MadeFlip, cid: String, txHash: String, sentAt: Long) = flips(context).sent(flip, cid, txHash, sentAt)

    /** See [MadeFlips.find]. */
    @Synchronized
    fun find(context: Context, identity: JSONObject, epoch: Int) = flips(context).find(identity, epoch)

    /** See [MadeFlips.list]. */
    @Synchronized
    fun list(context: Context, epoch: Int): List<MadeFlip> = flips(context).list(epoch)

    /** See [MadeFlips.frames]. */
    fun frames(context: Context, cid: String): List<ByteArray>? = flips(context).frames(cid)

    /** See [MadeFlips.remove]. */
    @Synchronized
    fun remove(context: Context, cid: String) = flips(context).remove(cid)
}

/**
 * The flips this phone sent ([MadeFlip]), one folder each under "made" in [dir]: meta.json and the four protected frames
 * in story order. Only the current epoch's are kept. Each one sent waits in "asked" until its hash is known: the node's
 * answer gives it, or the identity's flips when that answer was lost.
 */
class MadeFlips(private val dir: File) {
    private val root = File(dir, "made")
    private val asked = File(dir, "asked")

    /** Where a try waits: another one, of the same words too, leaves it there. */
    private fun folderOf(flip: MadeFlip) = File(asked, "${flip.pairId}-${flip.sentAt}")

    /** Keeps [flip], about to be sent (its hash is not known yet), with its [frames]. */
    fun ask(flip: MadeFlip, frames: List<ByteArray>) {
        val temp = File(dir, "asked.new").also { it.deleteRecursively(); it.mkdirs() }
        frames.forEachIndexed { i, bytes -> File(temp, "frame$i.jpg").writeBytes(bytes) }
        File(temp, META).writeText(flip.toJson().toString())
        asked.mkdirs()
        check(temp.renameTo(folderOf(flip))) { "cannot keep the flip" }
    }

    /** The [flip] asked did not go. */
    fun forgetAsked(flip: MadeFlip) {
        folderOf(flip).deleteRecursively()
    }

    /** The flip [asked] is [cid], sent as [txHash] at [sentAt]: among the flips made from now on. */
    fun sent(asked: MadeFlip, cid: String, txHash: String, sentAt: Long) {
        val from = folderOf(asked)
        val flip = metaOf(from)?.copy(cid = cid, txHash = txHash, sentAt = sentAt) ?: return
        root.mkdirs()
        val target = File(root, cid)
        // Written before the move: a folder of "made" always says its hash.
        writeWhole(File(from, META)) { it.writeText(flip.toJson().toString()) }
        target.deleteRecursively()
        check(from.renameTo(target)) { "cannot keep the flip" }
    }

    /** The flips asked, their answers lost, that are among those of the [identity] (dna_identity) in [epoch]: made, under their hashes. */
    fun find(identity: JSONObject, epoch: Int) {
        // The last try first: the same words are sent again only once the try before did not count.
        for (flip in asked.listFiles().orEmpty().mapNotNull(::metaOf).sortedByDescending { it.sentAt }) {
            if (flip.epoch != epoch) {
                forgetAsked(flip)
                continue
            }
            if (!isKeptFor(flip.address, identity.optString("address"))) continue
            val cid = flipOfPair(identity, flip.pairId) ?: continue
            // Kept already: this one was an earlier try.
            if (File(root, cid).exists()) forgetAsked(flip) else sent(flip, cid, flip.txHash, flip.sentAt)
        }
    }

    /** The flips of [epoch]; the folders of other epochs are deleted. */
    fun list(epoch: Int): List<MadeFlip> = root.listFiles { f -> f.isDirectory }.orEmpty().mapNotNull { folder ->
        val flip = metaOf(folder)?.takeIf { it.epoch == epoch }
        if (flip == null) folder.deleteRecursively()
        flip
    }

    /** The frames of flip [cid] in story order, or null when they are not all there. */
    fun frames(cid: String): List<ByteArray>? = runCatching {
        (0 until FLIP_FRAMES).map { File(root, "$cid/frame$it.jpg").readBytes() }
    }.getOrNull()

    fun remove(cid: String) {
        File(root, cid).deleteRecursively()
    }

    private fun metaOf(folder: File): MadeFlip? = runCatching { MadeFlip.fromJson(JSONObject(File(folder, META).readText())) }.getOrNull()

    private companion object {
        const val META = "meta.json"
    }
}

