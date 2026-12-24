@file:OptIn(ExperimentalLayoutApi::class)

package io.github.truongfelix.idenanode

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Making a flip with the node of the app ([FlipMaking.kt]): the words, the four frames (camera, gallery,
 * or the opt-in image search) with the anti-AI frame, the shuffled order, then the submission.
 */
class FlipActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PageTheme {
                Scaffold { padding ->
                    // The list of the epoch's flips; "Make a flip" opens the making steps, which come back to it.
                    var making by rememberSaveable { mutableStateOf(false) }
                    // The draft taken up again from the list ([draftKey]): its making starts at the pictures.
                    var resumed by rememberSaveable { mutableStateOf<String?>(null) }
                    if (making) {
                        FlipScreen(onClose = { making = false }, onSent = { making = false }, modifier = Modifier.padding(padding), resumed = resumed)
                    } else {
                        MyFlipsScreen(onMake = { resumed = it; making = true }, onClose = { finish() }, modifier = Modifier.padding(padding))
                    }
                }
            }
        }
    }
}

/** What identifies [draft]'s pictures ([draftFingerprint]). */
private fun fingerprintOf(draft: FlipDraft) = draftFingerprint(draft.frames, draft.antiAi ?: -1)

/** A frame protected as sent, with the effects and the grain's seed it was made with. */
private class MadeFrame(val bytes: ByteArray, val effects: NoiseEffects, val seed: Long)

/**
 * The frame [bytes] protected as sent ([flipFrameJpeg]): with [effects] when it has some, else the automatic noise's
 * ([NoiseEffects.random]); the grain drawn with [seed] (the noise window's, so that it is the picture it showed), a new
 * one when it has none.
 */
private fun protectedFrame(bytes: ByteArray, effects: NoiseEffects?, seed: Long?): MadeFrame {
    val pixels = framePixels(bytes) ?: error(t(R.string.flip_picture_unreadable))
    val secure = java.security.SecureRandom()
    val e = (effects ?: NoiseEffects.random(kotlin.random.Random(secure.nextLong()))).normalized()
    val s = seed ?: secure.nextLong()
    return MadeFrame(flipFrameJpeg(protectFrame(pixels, WORK_WIDTH, WORK_HEIGHT, e, s)), e, s)
}

/**
 * What the node says of the identity's flips: the counts, the keyword pairs, when flips stop, the epoch
 * and whether the node is synced (flips are sent only then); the node's account ([address]), the flip it sent
 * last while it may not be counted, and when this was asked ([readAt]).
 */
private class FlipNodeState(
    val quota: FlipQuota, val pairs: List<KeywordPair>, val deadline: Instant?, val epoch: Int, val synced: Boolean,
    val address: String, val sent: SentFlip?, val readAt: Long,
) {
    /** What becomes of [flip], by this read ([checkSent]). */
    fun check(flip: SentFlip): SentFlipCheck =
        checkSent(flip, epoch, pairs, if (flip.unsure) readAt else System.currentTimeMillis(), synced, deadline)
}

/** The flip kept as sent by [address], if any; one whose answer was lost with its transaction once the node's pool has it. */
private fun readSent(context: Context, rpc: NodeRpc, address: String): SentFlip? {
    val kept = FlipDraftStore.sent(context)?.takeIf { isKeptFor(it.address, address) } ?: return null
    if (!kept.unsure) return kept
    // The phone's date set back since would hold the next flip for longer than it may.
    val now = System.currentTimeMillis()
    val hash = runCatching { pendingFlip(rpc.pendingTransactions(address), kept) }.getOrNull()
    val known = if (hash != null) kept.copy(txHash = hash, sentAt = now) else kept.copy(sentAt = minOf(kept.sentAt, now))
    // Not over what the send itself kept meanwhile.
    if (known != kept && FlipDraftStore.sent(context) == kept) runCatching { FlipDraftStore.setSent(context, known) }
    return known
}

private fun readFlipState(context: Context): FlipNodeState {
    val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))
    val readAt = System.currentTimeMillis()
    val address = rpc.call("dna_getCoinbaseAddr") as String
    // The pool before the pairs used: a flip that leaves it meanwhile, in a block, is then among those.
    val sent = readSent(context, rpc, address)
    val identity = rpc.identity()
    val epoch = rpc.ceremony().epoch
    // Before its draft goes: the pictures of a flip whose answer was lost are then in the list of flips.
    runCatching { MadeFlipStore.find(context, identity, epoch) }
    val quota = FlipQuota(
        identity.optString("state"),
        identity.optInt("requiredFlips"),
        identity.optInt("availableFlips"),
        identity.optInt("madeFlips"),
    )
    return FlipNodeState(
        quota,
        keywordPairs(identity),
        runCatching { rpc.flipDeadline() }.getOrNull(),
        epoch,
        runCatching { rpc.synced() }.getOrDefault(false),
        address,
        sent,
        readAt,
    )
}

/** The words of the flip [sent] this epoch: its draft's. */
private fun sentWords(sent: SentFlip, node: FlipNodeState): List<Int>? =
    node.pairs.firstOrNull { sent.epoch == node.epoch && it.id == sent.pairId }?.words

/**
 * The making steps. [resumed]: the draft ([draftKey]) taken up again from the list, which made its pair the one worked on
 * last: it opens at its pictures.
 */
@Composable
internal fun FlipScreen(onClose: () -> Unit, onSent: () -> Unit, modifier: Modifier = Modifier, resumed: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keywords = remember { loadKeywords(context) }
    var node by remember { mutableStateOf<Result<FlipNodeState>?>(null) }
    var reads by remember { mutableIntStateOf(0) }
    // The draft of the keyword pair shown, opened once the node gave the pairs ([FlipDrafts]).
    var draft by remember { mutableStateOf<FlipDraft?>(null) }
    // The step, and the pair ([draftKey]) it was opened for: the app may be stopped while the camera or the gallery is open.
    var step by rememberSaveable { mutableStateOf(if (resumed == null) FlipStep.Words else FlipStep.Frames) }
    var stepFor by rememberSaveable { mutableStateOf(resumed) }
    var switching by remember { mutableStateOf(false) }
    // The protected frames (story order) for the shuffle and the submission, made when leaving the pictures,
    // and the fingerprint of the pictures they were made from: they are sent only for those pictures.
    var protected by remember { mutableStateOf<List<ByteArray>?>(null) }
    var protectedFor by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    // A picture's noise being made again (B-215): its window stays open until it is done; and why it failed.
    var noiseBusy by remember { mutableStateOf(false) }
    var noiseError by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    // The account's flip sent last while the node does not count it yet ([SentFlip]); one send at a time.
    var sent by remember { mutableStateOf<SentFlip?>(null) }
    var sending by remember { mutableStateOf(false) }
    // Why the node did not answer the last time, the state read before being kept on the screen: nothing is sent on it.
    var silent by remember { mutableStateOf<String?>(null) }
    // The answers of the node to [reads], good or not: what waits for the next one counts from here.
    var answers by remember { mutableIntStateOf(0) }

    /** Leaves the draft shown, its flip being sent: it stays until the flip is in a block. */
    fun leaveDraft() {
        draft = null
        protected = null
        protectedFor = null
        step = FlipStep.Words
    }

    fun show(read: Result<FlipNodeState>) {
        read.onSuccess {
            val mine = sent?.takeIf { flip -> isKeptFor(flip.address, it.address) }
            // Found in the node's pool: its draft waits, as after an answer; or in a block: left before another pair's draft
            // takes its place, which would show on the pictures step, empty.
            val found = mine?.unsure == true && (it.sent?.unsure == false || it.check(mine) == SentFlipCheck.Counted)
            if (found && !sending && draft?.pairId == mine?.pairId) leaveDraft()
            // One sent while this was read is known here first.
            sent = if (it.sent == null || mine?.unsure == false) mine else it.sent
        }
        silent = read.exceptionOrNull()?.message.toString().takeIf { read.isFailure }
        if (read.isSuccess || node?.isSuccess != true) node = read
        answers++
    }
    LaunchedEffect(reads) { show(withContext(Dispatchers.IO) { runCatching { readFlipState(context) } }) }

    fun update(next: FlipDraft) {
        draft = next
        FlipWork.save(context, next)
    }

    /** Changes the draft of [words] as it is now, if it is still the one shown (a picture may be ready late); whether it is. */
    fun change(words: List<Int>, by: (FlipDraft) -> FlipDraft): Boolean {
        val now = draft?.takeIf { it.words == words } ?: return false
        val next = by(now)
        if (next != now) update(next)
        return true
    }

    DisposableEffect(Unit) {
        val shown = ::change
        FlipWork.screen = shown
        onDispose { if (FlipWork.screen === shown) FlipWork.screen = null }
    }

    // The camera and the gallery, here and not in the pictures' step: their answer may come before the draft is opened
    // again, the app having been stopped behind them. It goes to the draft they were opened for.
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    fun picturesFor(photo: (PictureAsk) -> File? = { null }, sources: (PictureAsk) -> List<() -> ByteArray>) {
        PictureAsk.of(asked)?.let { FlipWork.add(context, it, sources(it), photo(it)) }
        asked = null
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        fun photo(ask: PictureAsk) = FlipWork.cameraFile(context, ask.words)
        if (taken) picturesFor(::photo) { ask -> listOf { photo(ask).readBytes() } }
        else {
            PictureAsk.of(asked)?.let { photo(it).delete() }
            asked = null
        }
    }
    val onePicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) picturesFor { listOf { readImage(context, uri) } } else asked = null
    }
    val fits = (draft?.emptySlots?.size ?: 0).coerceAtLeast(2)
    val severalPictures = rememberLauncherForActivityResult(remember(fits) { PickPictures(fits) }) { uris ->
        // An older gallery may give more than asked.
        if (uris.isNotEmpty()) picturesFor { uris.map { uri -> { readImage(context, uri) } } } else asked = null
    }

    fun choosePictures(slot: Int, from: PictureFrom) {
        val now = draft ?: return
        // In its file from now on: the answer may find it there only.
        FlipWork.save(context, now)
        asked = PictureAsk(now.pairId, now.words, slot).saved()
        val images = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        when (from) {
            PictureFrom.Gallery -> onePicture.launch(images)
            PictureFrom.GallerySeveral -> severalPictures.launch(images)
            PictureFrom.Camera -> {
                val file = FlipWork.cameraFile(context, now.words)
                file.parentFile?.mkdirs()
                // A photo of before is never taken for the new one; flip.jpg is the one file of 0.4.4 and earlier.
                file.delete()
                File(file.parentFile, "flip.jpg").delete()
                camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
            }
        }
    }

    fun open(next: FlipStep) {
        stepFor = draft?.let { draftKey(it.words) }
        message = null
        step = next
    }

    /** Protects the pictures of the draft as they are now, then opens [next] (the shuffle, or the submission with a valid order). */
    fun protect(next: FlipStep) {
        val current = draft?.takeIf { it.complete && !FlipWork.preparing(it.words) } ?: return
        if (working != null) return
        working = t(R.string.flip_protecting)
        message = null
        val fingerprint = fingerprintOf(current)
        noiseError = null
        scope.launch {
            protectedFor = null
            // Each picture with the noise it had (B-215), else the automatic noise, whose effects are kept.
            val made = withContext(Dispatchers.Default) {
                runCatching {
                    current.frames.mapIndexed { i, bytes -> protectedFrame(bytes!!, current.noiseOf(i), current.noiseSeedOf(i)) }
                }.onFailure { message = t(R.string.flip_prepare_failed, it.message.toString()) }.getOrNull()
            }
            working = null
            // Kept only for the pictures it was made from: one still being prepared at the tap may have
            // changed the draft since (its picture is then protected at the next Next).
            val now = draft
            if (made == null) {
                step = FlipStep.Frames
            } else if (now == null || fingerprintOf(now) != fingerprint) {
                message = t(R.string.flip_pictures_changed)
                step = FlipStep.Frames
            } else {
                protected = made.map { it.bytes }
                protectedFor = fingerprint
                var kept = made.foldIndexed(now) { i, d, m -> d.withNoise(i, m.effects, m.seed) }
                // The shuffle starts from the story order, as on the desktop (B-205).
                if (kept.shuffled == null || kept.shuffled!!.sorted() != STORY_ORDER) kept = kept.copy(shuffled = STORY_ORDER)
                if (kept != now) update(kept)
                open(if (next == FlipStep.Submit && isValidShuffle(kept.shuffled!!, kept.antiAi)) FlipStep.Submit else FlipStep.Shuffle)
            }
        }
    }

    // Until the node counts the flip sent, it is asked every 10 s ([checkSent]): a flip from another epoch,
    // or not counted after a long time, is forgotten (and may be made again).
    LaunchedEffect(sent, node, sending, silent) {
        val waiting = sent ?: return@LaunchedEffect
        // A state the node did not confirm says nothing of the flip.
        if (silent != null) return@LaunchedEffect
        val read = node?.getOrNull() ?: return@LaunchedEffect
        // Its answer is on its way.
        if (sending) return@LaunchedEffect
        val check = read.check(waiting)
        if (check != SentFlipCheck.Wait) {
            withContext(Dispatchers.IO) {
                // In a block: its draft is done with. Not counted in time: the draft is there to send it again.
                if (check == SentFlipCheck.Counted) sentWords(waiting, read)?.let { runCatching { FlipDraftStore.clear(context, it) } }
                FlipDraftStore.setSent(context, null)
            }
            sent = null
            if (check == SentFlipCheck.Counted && waiting.unsure && draft?.pairId == waiting.pairId) leaveDraft()
            if (check == SentFlipCheck.TimedOut) {
                message = t(R.string.flip_not_counted, dateFormat.format(Instant.ofEpochMilli(waiting.sentAt)))
            }
            return@LaunchedEffect
        }
        // Its answer was lost: the node is read again until it says what became of the flip, or the time is over.
        while (waiting.unsure) {
            kotlinx.coroutines.delay(5_000)
            val next = withContext(Dispatchers.IO) { runCatching { readFlipState(context) } }
            if (next.isSuccess) {
                show(next)
                return@LaunchedEffect
            }
        }
        val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))
        while (true) {
            kotlinx.coroutines.delay(10_000)
            // Once in a block the node counts it: the identity is read again, which runs this check again.
            val mined = withContext(Dispatchers.IO) { runCatching { rpc.isMined(waiting.txHash) }.getOrDefault(false) }
            if (mined || System.currentTimeMillis() - waiting.sentAt > SENT_FLIP_TIMEOUT_MS) {
                reads++
                return@LaunchedEffect
            }
        }
    }

    BackHandler {
        if (step == FlipStep.Words) onClose() else open(FlipStep.entries[step.ordinal - 1])
    }

    ScreenFrame(t(R.string.flip_make_title), onClose, modifier, closes = true) {
        val state = node
        when {
            state == null -> { BusyLine(); return@ScreenFrame }
            state.isFailure -> {
                ErrorNote(t(R.string.flip_node_no_answer, state.exceptionOrNull()?.message.toString())) { reads++ }
                return@ScreenFrame
            }
        }
        val read = state!!.getOrThrow()
        // The flip sent counts at once, before the node counts it (see [SentFlip]), until it is given up.
        val waitingSent = sent?.takeIf { read.check(it) == SentFlipCheck.Wait }
        val (quota, pairs) = countSent(read.quota, read.pairs, waitingSent, read.epoch)
        val nodeState = FlipNodeState(quota, pairs, read.deadline, read.epoch, read.synced, read.address, read.sent, read.readAt)
        silent?.let { why ->
            ErrorNote(t(R.string.flip_node_no_answer, why)) { reads++ }
            LaunchedEffect(answers) {
                kotlinx.coroutines.delay(10_000)
                reads++
            }
        }
        if (!quota.canMake) QuotaLine(nodeState)
        waitingSent?.takeUnless { sending }?.let {
            if (it.unsure) Text(t(R.string.wallet_send_unsure) + " " + t(R.string.wallet_send_held_minutes), color = MaterialTheme.colorScheme.error)
            else Text(t(R.string.flip_last_waits, it.hash.ifEmpty { it.txHash }.take(12)), style = MaterialTheme.typography.bodySmall)
        }
        if (!nodeState.quota.canMake) {
            Text(
                if (nodeState.quota.available == 0) t(R.string.flip_none_to_make)
                else t(R.string.flip_all_made),
                style = MaterialTheme.typography.bodyLarge,
            )
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            return@ScreenFrame
        }
        val free = nodeState.pairs.filter { !it.used }
        // Opened when there is none yet, or when its pair was used meanwhile (by a flip sent elsewhere): the draft of
        // the pair worked on last, else of the first free pair. A draft's pictures stay with its pair.
        val current = draft?.takeIf { d -> free.any { it.words == d.words } }
        if (current == null) {
            LaunchedEffect(free) {
                val opened = FlipWork.read { runCatching { FlipDraftStore.open(context, free, sent?.let { sentWords(it, read) }, read.address, read.epoch) } }.getOrThrow()
                // Another pair than the one the step was opened for: its words first.
                if (opened == null || stepFor != draftKey(opened.words)) step = FlipStep.Words
                draft = opened
            }
            if (free.isEmpty()) Text(t(R.string.flip_no_free_pair)) else BusyLine()
            return@ScreenFrame
        }
        val pair = free.first { it.words == current.words }
        val words = pairWords(pair, keywords)
        // Asked here once, for the pictures' step and the check before sending.
        val issues = rememberFlipIssues(current)
        val preparing = FlipWork.preparing(current.words)
        // Pictures that went to another draft than the one shown, or nowhere, are said.
        FlipWork.done?.let { done ->
            LaunchedEffect(done, current.words) {
                if (done.gone) message = t(R.string.flip_pictures_no_draft)
                else if (done.words != current.words) message = t(R.string.flip_pictures_elsewhere, pairTitle(done.words, keywords))
                FlipWork.done = null
            }
        }
        StepBar(step, canOpen = { canOpenStep(step, it, current, preparing) }) { if (it == FlipStep.Shuffle && it > step) protect(it) else open(it) }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (!nodeState.synced && step == FlipStep.Submit && silent == null) {
            Text(t(R.string.flip_not_synced), color = MaterialTheme.colorScheme.error)
            // Reads the node again until it is synced.
            LaunchedEffect(answers) {
                kotlinx.coroutines.delay(10_000)
                reads++
            }
        }
        Box(Modifier.weight(1f)) {
            when (step) {
                FlipStep.Words -> WordsStep(current, free, keywords, ready = !switching, head = { QuotaLine(nodeState) }, onChoose = { next ->
                    // One at a time: the draft shown is then always the one of the pair worked on last.
                    if (!switching && next.words != current.words) {
                        switching = true
                        scope.launch {
                            FlipWork.read { runCatching { FlipDraftStore.switchTo(context, next) } }.onSuccess { draft = it }
                            switching = false
                        }
                    }
                }, onNext = { open(FlipStep.Frames) })
                // What the step keeps (the frame chosen, the window of the notes) is of this draft only.
                FlipStep.Frames -> key(draftKey(current.words)) {
                    FramesStep(current, words, issues, preparing, change = { by -> change(current.words, by) }, onChoose = ::choosePictures, onNext = { protect(FlipStep.Shuffle) })
                }
                FlipStep.Shuffle, FlipStep.Submit -> {
                    // Not protected yet, the app having been stopped at this step: protected again, with the noise kept in the
                    // draft. Pictures changed since they were protected: back to the pictures.
                    if (protected == null || protectedFor != fingerprintOf(current)) {
                        val target = step
                        LaunchedEffect(Unit) { if (working == null) { if (protected == null && current.complete && !preparing) protect(target) else step = FlipStep.Frames } }
                        return@Box
                    }
                    if (step == FlipStep.Shuffle) {
                        ShuffleStep(current, protected.orEmpty(), ::update, noiseBusy, noiseError, onNoise = { slot, effects, seed ->
                            val bytes = current.frames[slot] ?: return@ShuffleStep
                            if (noiseBusy) return@ShuffleStep
                            noiseBusy = true
                            noiseError = null
                            scope.launch {
                                val made = withContext(Dispatchers.Default) { runCatching { protectedFrame(bytes, effects, seed) } }
                                made.onSuccess { m ->
                                    // Kept only while the pictures are still those protected.
                                    val now = draft ?: return@onSuccess
                                    if (now.frames[slot]?.contentEquals(bytes) == true && protectedFor == fingerprintOf(now)) {
                                        protected = protected?.toMutableList()?.also { it[slot] = m.bytes }
                                        update(now.withNoise(slot, m.effects, m.seed))
                                    }
                                }.onFailure { noiseError = slot to t(R.string.flip_prepare_failed, it.message.toString()) }
                                noiseBusy = false
                            }
                        }, onNoiseClosed = { noiseError = null }, onNext = { open(FlipStep.Submit) })
                        return@Box
                    }
                    SubmitStep(current, words, protected.orEmpty(), issues, nodeState.deadline, enabled = !sending && sent == null && nodeState.synced && silent == null && !preparing, onPictures = { open(FlipStep.Frames) }) {
                    val frames = protected ?: return@SubmitStep
                    val shuffled = current.shuffled?.takeIf { isValidShuffle(it, current.antiAi) } ?: return@SubmitStep
                    // One send at a time, and none while the last one is not counted.
                    if (sending || sent != null || silent != null || FlipWork.preparing(current.words) || !nodeState.synced || !nodeState.quota.canMake || pairs.none { it.id == current.pairId && !it.used }) return@SubmitStep
                    sending = true
                    working = t(R.string.flip_sending)
                    message = null
                    val asked = SentFlip("", "", current.pairId, System.currentTimeMillis(), nodeState.epoch, nodeState.address)
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                val hex = encodeFlip(frames, shuffled, kotlin.random.Random(java.security.SecureRandom().nextLong()))
                                check(hex.size <= MAX_FLIP_HEX) { t(R.string.flip_too_large) }
                                // Kept before the request, and with its answer here: the flip counts even if the screen closes or the app stops.
                                runCatching { FlipDraftStore.setSent(context, asked) }
                                // The copy the list of flips shows (the node cannot show it), its hash to come; the flip is sent anyway.
                                val made = MadeFlip("", "", current.pairId, pair.words, shuffled, nodeState.epoch, asked.sentAt, nodeState.address)
                                runCatching { MadeFlipStore.ask(context, made, frames) }.onFailure { runCatching { MadeFlipStore.forgetAsked(context, made) } }
                                val sentFlip = try {
                                    NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context)).submitFlip(hex, asked)
                                } catch (e: Exception) {
                                    if (e !is SendUnsure) {
                                        FlipDraftStore.setSent(context, null)
                                        MadeFlipStore.forgetAsked(context, made)
                                    }
                                    throw e
                                }
                                runCatching { FlipDraftStore.setSent(context, sentFlip) }
                                runCatching { MadeFlipStore.sent(context, made, sentFlip.hash, sentFlip.txHash, sentFlip.sentAt) }
                                sentFlip
                            }
                        }
                        working = null
                        result.onSuccess { flip ->
                            // Its draft stays until it is in a block; its words are not offered meanwhile ([countSent]).
                            sent = flip
                            leaveDraft()
                            message = t(R.string.flip_submitted, flip.hash.take(12))
                            onSent()
                            reads++
                        }.onFailure {
                            // Maybe sent: said above, with the wait ([SentFlip.unsure]).
                            if (it is SendUnsure) sent = asked
                            else {
                                sent = null
                                message = flipFailureText(it)
                            }
                        }
                        sending = false
                    }
                    }
                }
            }
        }
    }

    working?.let {
        AppDialog(
            onDismissRequest = {},
            title = { Text(it) },
            text = { BusyLine() },
            confirmButton = {},
        )
    }
}

internal val dateFormat = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault())

/** "1 of 3 made · send before 9 Oct, 15:00", and what missing flips cost. */
@Composable
private fun QuotaLine(state: FlipNodeState) {
    val q = state.quota
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val made = if (q.available > q.required) t(R.string.flip_quota_up_to, q.made, q.required, q.available) else t(R.string.flip_quota, q.made, q.required)
        QuietText(made + (state.deadline?.let { t(R.string.flip_quota_deadline, dateFormat.format(it)) } ?: ""), style = MaterialTheme.typography.bodySmall)
        if (q.missing > 0) {
            Text(
                tp(R.plurals.flip_missing_warning, q.missing, q.missing, q.missingOutcomeLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** A picture's bytes decoded for the screen. */
@Composable
private fun rememberBitmap(bytes: ByteArray?): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(null, bytes) {
        value = if (bytes == null) null else withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
    }
    return bitmap
}

@Composable
internal fun FrameImage(bytes: ByteArray?, modifier: Modifier, selected: Boolean = false, label: String? = null) {
    val bitmap = rememberBitmap(bytes)
    Box(
        modifier
            .aspectRatio(4f / 3f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(
                if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                RoundedCornerShape(8.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        label?.let {
            Text(
                it,
                Modifier.align(Alignment.BottomStart).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)).padding(horizontal = 4.dp),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}
