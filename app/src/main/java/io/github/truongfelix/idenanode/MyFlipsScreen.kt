package io.github.truongfelix.idenanode

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The flips of the epoch ([MyFlips.kt]): the list the flip screen opens on, a flip shown as in the
 * validation, and deleting a flip.
 */

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/** What the node and this phone say of the identity's flips. */
private class MyFlipsState(
    val address: String,
    val quota: FlipQuota,
    val published: List<String>,
    val made: List<MadeFlip>,
    val epoch: Int,
    val period: String,
    /** The keyword pairs no flip uses, not even one that waits for its block, and what is made for them. */
    val free: List<KeywordPair>,
    val drafts: Map<List<Int>, DraftGlance>,
    val deadline: Instant?,
)

private fun readMyFlips(context: Context): MyFlipsState {
    val node = rpc(context)
    val identity = node.identity()
    val ceremony = node.ceremony()
    val quota = FlipQuota(identity.optString("state"), identity.optInt("requiredFlips"), identity.optInt("availableFlips"), identity.optInt("madeFlips"))
    val published = identityFlips(identity)
    runCatching { MadeFlipStore.find(context, identity, ceremony.epoch) }
    val made = MadeFlipStore.list(context, ceremony.epoch).filter { isKeptFor(it.address, identity.optString("address")) }
    runCatching { FlipDraftStore.forgetCounted(context, published, made) }
    val waiting = myFlipRows(published, made, emptySet(), System.currentTimeMillis()).filter { it.state == MyFlipState.Waiting }.mapNotNull { it.made?.pairId }
    val free = keywordPairs(identity).filter { !it.used && it.id !in waiting }
    return MyFlipsState(
        identity.optString("address"),
        quota,
        published,
        made,
        ceremony.epoch,
        ceremony.period,
        free,
        FlipDraftStore.glances(context, free),
        runCatching { node.flipDeadline() }.getOrNull(),
    )
}

/** A delete the validator confirms, with its fee and the flips made after it. */
private class PendingDelete(val row: MyFlipRow, val fee: BigDecimal)

/**
 * The list of the epoch's flips: how many are made, the drafts and the other free words to go on with, then each flip with
 * its four pictures (story order), its words, its state and Delete; a tap shows the flip as in the validation. "Make a
 * flip" stays at the foot while more can be made. [onMake] gets the draft ([draftKey]) taken up again; null: the words first.
 */
@Composable
fun MyFlipsScreen(onMake: (String?) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keywords = remember { loadKeywords(context) }
    var state by remember { mutableStateOf<Result<MyFlipsState>?>(null) }
    var reads by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf(setOf<String>()) }
    var pending by remember { mutableStateOf<PendingDelete?>(null) }
    var shown by remember { mutableStateOf<Flip?>(null) }
    // The picture of the flip shown, full screen (B-164).
    var zoomed by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var otherWords by rememberSaveable { mutableStateOf(false) }
    // Pictures may still be on their way to a draft: the list is read again once they are there.
    LaunchedEffect(reads, FlipWork.anyPreparing) {
        // After the writes of a draft just left.
        FlipWork.read { }
        val next = withContext(Dispatchers.IO) { runCatching { readMyFlips(context) } }
        if (next.isSuccess || state?.isSuccess != true || reads > 0) state = next
    }
    BackHandler(onBack = onClose)

    val read = state?.getOrNull()
    val rows = read?.let { myFlipRows(it.published, it.made, deleting, System.currentTimeMillis()) }.orEmpty()
    // Read again and again while a flip waits for its block or its delete; a missed answer keeps the list.
    val waits = rows.any { it.state != MyFlipState.Published }
    LaunchedEffect(waits) {
        while (waits) {
            delay(10_000)
            val next = withContext(Dispatchers.IO) { runCatching { readMyFlips(context) } }
            if (next.isSuccess) state = next
        }
    }

    /** Opens the making on [pair]: at its pictures when some are made, else at its words. */
    fun make(pair: KeywordPair, started: Boolean) {
        scope.launch {
            FlipWork.read { runCatching { FlipDraftStore.setLast(context, pair.words) } }
            onMake(if (started) draftKey(pair.words) else null)
        }
    }

    fun askDelete(row: MyFlipRow) {
        val current = read ?: return
        message = null
        busy = t(R.string.flip_asking_fee)
        scope.launch {
            val fee = withContext(Dispatchers.IO) { runCatching { rpc(context).estimateDeleteFlip(current.address, row.cid) } }
            busy = null
            fee.onSuccess { pending = PendingDelete(row, it) }.onFailure { e -> message = sendFailureText(e) { t(R.string.flip_delete_refuses, it) } }
        }
    }

    fun delete(row: MyFlipRow) {
        pending = null
        busy = t(R.string.flip_deleting)
        scope.launch {
            val hash = withContext(Dispatchers.IO) { runCatching { rpc(context).deleteFlip(row.cid) } }.getOrElse {
                busy = null
                message = sendFailureText(it) { reason -> t(R.string.flip_delete_refused, reason) }
                return@launch
            }
            busy = null
            deleting = deleting + row.cid
            val mined = waitUntilMined(context, hash)
            if (mined) withContext(Dispatchers.IO) { MadeFlipStore.remove(context, row.cid) }
            deleting = deleting - row.cid
            message = if (mined) t(R.string.flip_deleted) else t(R.string.flip_not_deleted, NOT_SENT)
            reads++
        }
    }

    ScreenFrame(t(R.string.flip_my_flips), onClose, modifier) {
        val current = state
        when {
            current == null -> { BusyLine(); return@ScreenFrame }
            current.isFailure -> {
                ErrorNote(t(R.string.flip_node_no_answer, current.exceptionOrNull()?.message.toString())) { reads++ }
                return@ScreenFrame
            }
        }
        val node = read!!
        val waiting = rows.count { it.state == MyFlipState.Waiting }
        val q = node.quota
        val canMake = node.period == "None" && q.copy(made = q.made + waiting).canMake
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PageCard {
                Text(
                    if (q.available > q.required) t(R.string.flip_made_up_to, q.made + waiting, q.required, q.available) else t(R.string.flip_made, q.made + waiting, q.required),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (q.required > 0) LinearProgressIndicator(
                    progress = { ((q.made + waiting).toFloat() / q.required).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics {}, drawStopIndicator = {},
                )
                if (canMake) node.deadline?.let { QuietText(t(R.string.flip_send_before, dateFormat.format(it)), style = MaterialTheme.typography.bodySmall) }
                if (q.missing - waiting > 0) {
                    Text(
                        t(R.string.flip_without_more, q.missing - waiting, q.missingOutcomeLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (node.period != "None") Text(t(R.string.flip_outside_validation), style = MaterialTheme.typography.bodySmall)
            }
            busy?.let { BusyLine(it) }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            if (canMake) {
                val (started, others) = node.free.partition { node.drafts[it.words]?.started == true }
                if (started.isNotEmpty()) {
                    SectionTitle(t(R.string.flip_drafts))
                    started.forEach { pair ->
                        AppCard(Modifier.fillMaxWidth(), onClick = { make(pair, started = true) }.takeIf { busy == null }) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(pairTitle(pair.words, keywords), style = MaterialTheme.typography.titleSmall)
                                    node.drafts[pair.words]?.let { DraftLine(it) }
                                }
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = t(R.string.flip_continue), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (others.isNotEmpty()) {
                    FoldButton(t(if (started.isEmpty()) R.string.flip_free_words else R.string.flip_other_words, others.size), otherWords) { otherWords = !otherWords }
                    if (otherWords) PageLinks(others.map { pair -> { PageLink(AppIcons.Words, pairTitle(pair.words, keywords)) { if (busy == null) make(pair, started = false) } } })
                }
            }
            if (rows.isNotEmpty()) SectionTitle(t(R.string.flip_made_list))
            if (rows.isEmpty()) EmptyNote(t(R.string.flip_none_made))
            rows.forEach { row ->
                key(row.cid) {
                    FlipRowView(
                        row,
                        keywords,
                        canDelete = busy == null && canDeleteFlip(row, node.period),
                        onOpen = {
                            val made = row.made ?: return@FlipRowView
                            scope.launch {
                                val frames = withContext(Dispatchers.IO) { MadeFlipStore.frames(context, row.cid) }
                                if (frames != null) shown = made.asFlip(frames, keywords)
                            }
                        },
                        onDelete = { askDelete(row) },
                    )
                }
            }
        }
        if (canMake) Button(onClick = { onMake(null) }, enabled = busy == null, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text(t(R.string.flip_make_title)) }
    }

    pending?.let { delete ->
        val q = read?.quota
        val after = q?.let { it.made - 1 }
        AppDialog(
            onDismissRequest = { pending = null },
            title = { Text(t(R.string.flip_delete_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(t(R.string.flip_delete_text, idna(delete.fee.toPlainString())))
                    if (q != null && after != null && after < q.required) {
                        Text(
                            t(R.string.flip_delete_then, after, q.required, q.missingOutcomeLabel),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { delete(delete.row) }, colors = dangerText()) { Text(t(R.string.common_delete)) } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(t(R.string.flip_keep_it)) } },
        )
    }

    shown?.let { flip ->
        AppDialog(
            onDismissRequest = { shown = null },
            title = { Text(flip.keywords.joinToString(" / ") { it.name.uppercase() }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(t(R.string.flip_as_validators_see), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().height(440.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Story(flip, flip.leftOrder, selected = false, modifier = Modifier.weight(1f), name = storyName(Choice.Left), onImageClick = { zoomed = it }, onClick = null)
                        Story(flip, flip.rightOrder, selected = false, modifier = Modifier.weight(1f), name = storyName(Choice.Right), onImageClick = { zoomed = it }, onClick = null)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { shown = null }) { Text(t(R.string.common_close)) } },
        )
        zoomed?.let { ZoomedImage(flip, it) { zoomed = null } }
    }
}

/** A flip of the list: its four pictures (or none, made in another app), its words, its state and Delete. */
@Composable
private fun FlipRowView(row: MyFlipRow, keywords: List<Keyword>, canDelete: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val made = row.made
    val frames by produceState<List<ByteArray>?>(null, row.cid) {
        value = if (made == null) null else withContext(Dispatchers.IO) { MadeFlipStore.frames(context, row.cid) }
    }
    AppCard(Modifier.fillMaxWidth(), onClick = onOpen.takeIf { frames != null }) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        frames?.let { list ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                list.forEach { FrameImage(it, Modifier.weight(1f)) }
            }
        }
        if (made != null) {
            Text(made.words.mapNotNull { keywords.getOrNull(it)?.name?.uppercase() }.joinToString(" / "), style = MaterialTheme.typography.titleSmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val text = when (row.state) {
                MyFlipState.Waiting -> t(R.string.flip_waiting_block)
                MyFlipState.Deleting -> t(R.string.flip_deleting_waiting)
                MyFlipState.Published ->
                    if (made == null) t(R.string.flip_made_elsewhere) else t(R.string.flip_published_at, dateFormat.format(Instant.ofEpochMilli(made.sentAt)))
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (canDelete) TextButton(onClick = onDelete, colors = dangerText()) { Text(t(R.string.common_delete)) }
        }
    } }
}
