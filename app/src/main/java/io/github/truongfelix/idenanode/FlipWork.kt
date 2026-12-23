package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the camera or the gallery was opened for: the keyword pair and the frame. Kept with the screen's state, since the
 * app may be stopped meanwhile: the pictures go to this pair's draft, whatever pair is shown when they come.
 */
data class PictureAsk(val pairId: Int, val words: List<Int>, val slot: Int) {
    fun saved(): String = "$pairId;$slot;${draftKey(words)}"

    companion object {
        fun of(saved: String?): PictureAsk? = runCatching {
            val (pair, slot, words) = saved!!.split(";")
            PictureAsk(pair.toInt(), words.split("-").map { it.toInt() }, slot.toInt().also { require(it in 0 until FLIP_FRAMES) })
        }.getOrNull()
    }
}

/** Pictures put in their frames: the draft they were for, and how many were; [gone] when its draft was no longer there. */
class PicturesDone(val words: List<Int>, val placed: Int, val gone: Boolean)

/**
 * The work on the drafts that outlives the making screen: the writes, one after the other, and the pictures being read and
 * cut, each put in the draft of its own pair as soon as it is ready: in the one on the screen when that is its pair's
 * ([screen]), else in the file. A draft cleared meanwhile (its flip is in a block) is never written again. Its state is
 * read and changed on the main thread only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object FlipWork {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** How long a chosen picture may take to come. */
    private const val READ_LIMIT_MS = 60_000L

    /** The drafts' files: one write or read at a time, in the order asked. */
    private val files = Dispatchers.IO.limitedParallelism(1)

    /** The making screen: changes the draft it shows when it is the one of these words, and says whether it was. */
    var screen: ((List<Int>, (FlipDraft) -> FlipDraft) -> Boolean)? = null

    // The pairs ([draftKey]) with pictures being prepared, and what to say of the last ones of each.
    private val busy = mutableStateMapOf<String, Boolean>()
    private val said = mutableStateMapOf<String, String>()

    /** The last pictures done, until the screen has said where they went. */
    var done by mutableStateOf<PicturesDone?>(null)

    // The changes made to a file while its draft was not on the screen: a draft read meanwhile is read again.
    private var late = 0

    fun preparing(words: List<Int>): Boolean = draftKey(words) in busy

    /** Whether any draft has pictures on their way. */
    val anyPreparing: Boolean
        get() = busy.isNotEmpty()

    fun note(words: List<Int>): String? = said[draftKey(words)]

    fun forgetNote(words: List<Int>) {
        said.remove(draftKey(words))
    }

    /** Saves [draft], after the writes asked before. */
    fun save(context: Context, draft: FlipDraft) {
        val app = context.applicationContext
        val ticket = FlipDraftStore.order(draft.words).next()
        scope.launch(files) { runCatching { FlipDraftStore.save(app, draft, ticket) } }
    }

    /** What [read] gives of the drafts' files, once the writes asked before are done, with every picture put in them until it is given. */
    suspend fun <T> read(read: () -> T): T {
        while (true) {
            val before = late
            val got = withContext(files) { read() }
            if (before == late) return got
        }
    }

    /** Where the camera puts the photo for the draft of [words]: one file each, as pictures of two drafts may be on their way. */
    fun cameraFile(context: Context, words: List<Int>) = File(context.cacheDir, "camera/flip-${draftKey(words)}.jpg")

    /**
     * New pictures ([sources] give their files) for the frame asked ([slotsForPictures]). What can be read is kept in
     * every case; what could not, or had no frame, is said ([note]). [photo]: the camera's file, deleted once copied.
     */
    fun add(context: Context, ask: PictureAsk, sources: List<() -> ByteArray>, photo: File? = null) = prepare(context, ask) { app, since, source ->
        val dir = File(app.cacheDir, "flip-pictures").also { it.mkdirs() }
        // What an app stopped before had left.
        if (busy.size == 1) dir.listFiles()?.forEach { it.delete() }
        // Copied at once: the right to read a gallery's picture ends with the activity.
        val copies = sources.map { read -> copied(dir, read) }
        if (copies.all { it.isSuccess }) photo?.delete()
        try {
            val base = shown(ask.words) ?: withContext(files) { FlipDraftStore.load(app, ask) }
            val slots = base?.let { slotsForPictures(it, ask.slot, sources.size) }.orEmpty()
            var gone = base == null
            var failure: Throwable? = null
            var failed = 0
            var placed = 0
            for ((copy, slot) in copies.zip(slots)) {
                val made = withContext(Dispatchers.IO) { copy.mapCatching { file -> originalJpeg(file.readBytes()).let { it to editedFrame(it, FrameEdit()) } } }
                made.onSuccess { (original, frame) ->
                    if (land(app, ask, since) { it.withPicture(slot, frame, original, FrameEdit()).refreshed(source) }) placed++ else gone = true
                }.onFailure { failed++; failure = it }
            }
            val left = sources.size - slots.size
            if (!gone) listOfNotNull(
                if (failed == 1 && sources.size == 1) failure?.message ?: t(R.string.flip_android_cannot_read)
                else if (failed > 0) tp(R.plurals.flip_some_unreadable, failed, failed) else null,
                if (left > 0) tp(R.plurals.flip_pictures_left_out, left, left) else null,
            ).joinToString(" ").ifEmpty { null }?.let { said[draftKey(ask.words)] = it }
            if (placed > 0 || gone) done = PicturesDone(ask.words, placed, gone)
        } finally {
            copies.forEach { it.getOrNull()?.delete() }
        }
    }

    /**
     * What [read] gives, in a file of [dir]. A picture that is still in a cloud may never come, and its read cannot be
     * stopped: after [READ_LIMIT_MS] it is left to itself, so that the draft is not held for good.
     */
    private suspend fun copied(dir: File, read: () -> ByteArray): Result<File> {
        val copy = scope.async(Dispatchers.IO) { runCatching { File.createTempFile("picture", null, dir).also { it.writeBytes(read()) } } }
        return withTimeoutOrNull(READ_LIMIT_MS) { copy.await() } ?: Result.failure(IOException(t(R.string.flip_picture_not_coming)))
    }

    /** The picture [original] of the frame asked, placed in it with [edit]. */
    fun place(context: Context, ask: PictureAsk, original: ByteArray, edit: FrameEdit) = prepare(context, ask) { app, since, source ->
        withContext(Dispatchers.Default) { runCatching { editedFrame(original, edit) } }
            .onSuccess { frame -> land(app, ask, since) { it.withPicture(ask.slot, frame, original, edit).refreshed(source) } }
            .onFailure { said[draftKey(ask.words)] = it.message ?: t(R.string.flip_android_cannot_read) }
    }

    /** One work at a time for each draft; [work] gets a ticket of its writes from when it started ([land]). */
    private fun prepare(context: Context, ask: PictureAsk, work: suspend (Context, DraftWriteOrder.Ticket, AdversarialSource) -> Unit) {
        val key = draftKey(ask.words)
        if (key in busy) return
        busy[key] = true
        said.remove(key)
        val app = context.applicationContext
        val since = FlipDraftStore.order(ask.words).next()
        scope.launch {
            try {
                work(app, since, withContext(Dispatchers.IO) { FlipDraftStore.adversarialSource(app) })
            } catch (e: Exception) {
                said[key] = e.message ?: t(R.string.flip_android_cannot_read)
            } finally {
                busy.remove(key)
            }
        }
    }

    private fun shown(words: List<Int>): FlipDraft? {
        var found: FlipDraft? = null
        screen?.invoke(words) { found = it; it }
        return found
    }

    /** Changes the draft asked for [by], on the screen or in its file; false when it was cleared since [since], or is gone. */
    private suspend fun land(app: Context, ask: PictureAsk, since: DraftWriteOrder.Ticket, by: (FlipDraft) -> FlipDraft): Boolean {
        if (FlipDraftStore.order(ask.words).next().generation != since.generation) return false
        if (screen?.invoke(ask.words, by) == true) return true
        late++
        return withContext(files) { runCatching { FlipDraftStore.change(app, ask, since, by) }.getOrDefault(false) }
    }
}
