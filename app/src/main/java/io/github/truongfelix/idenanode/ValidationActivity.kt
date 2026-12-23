package io.github.truongfelix.idenanode

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.ConcurrentHashMap

/**
 * The validation ceremony with the node of the app: the short session, then the long session, with the
 * flips the node assigns to the identity. Answers go to the node, which sends them to the network. The
 * screen stays on while it is open.
 */
class ValidationActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            AppTheme {
                Scaffold { padding ->
                    ValidationScreen(onClose = { finish() }, modifier = Modifier.padding(padding))
                }
            }
        }
    }

    companion object {
        /** Opens the validation: the screen already open comes to the front, for a second one would start without its answers. */
        fun open(context: Context) = context.startActivity(intent(context))

        internal fun intent(context: Context): Intent =
            Intent(context, ValidationActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
    }
}

/** What the screen shows, from the node's ceremony period and the answers already sent. */
private sealed interface CeremonyStep {
    data object Checking : CeremonyStep
    data class Message(val title: String, val text: String) : CeremonyStep
    data class Waiting(val times: CeremonyTimes) : CeremonyStep
    data class ShortSession(val times: CeremonyTimes) : CeremonyStep
    data class LongSession(val times: CeremonyTimes) : CeremonyStep
    data class Done(val times: CeremonyTimes) : CeremonyStep
}

private fun nextStep(context: Context, ceremony: CeremonyState, now: Instant): CeremonyStep {
    val start = parseValidationTime(ceremony.validationTime)
        ?: return CeremonyStep.Message(t(R.string.validation_none_now), t(R.string.validation_no_time))
    val times = CeremonyTimes(start, ceremony.shortSessionSeconds, ceremony.longSessionSeconds)
    val shortSent = NodeSettings.answersSent(context, ceremony.epoch, short = true)
    val longSent = NodeSettings.answersSent(context, ceremony.epoch, short = false)
    return when (ceremony.period) {
        "FlipLottery" -> when {
            now < start -> CeremonyStep.Waiting(times)
            shortSent -> CeremonyStep.LongSession(times)
            else -> CeremonyStep.ShortSession(times)
        }
        "ShortSession" -> if (shortSent) CeremonyStep.LongSession(times) else CeremonyStep.ShortSession(times)
        "LongSession" -> if (longSent) CeremonyStep.Done(times) else CeremonyStep.LongSession(times)
        "AfterLongSession" -> CeremonyStep.Done(times)
        else -> CeremonyStep.Message(t(R.string.validation_none_now), t(R.string.validation_next_time, dateTime(start), timeUntil(now, start)))
    }
}

@Composable
private fun ValidationScreen(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val rpc = remember { NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context)) }
    val keywords = remember { loadKeywords(context) }
    var step by remember { mutableStateOf<CeremonyStep>(CeremonyStep.Checking) }
    var epoch by remember { mutableIntStateOf(-1) }
    /** Why the node did not start, while it does not answer. */
    var startError by remember { mutableStateOf<String?>(null) }
    // Reads the ceremony period now, and again every few seconds.
    var checks by remember { mutableIntStateOf(0) }
    LaunchedEffect(checks) {
        while (true) {
            val ceremony = withContext(Dispatchers.IO) { runCatching { rpc.ceremony() }.getOrNull() }
            val inSession = step is CeremonyStep.ShortSession || step is CeremonyStep.LongSession
            startError = if (ceremony != null) null else withContext(Dispatchers.IO) { NodeSettings.startError(context) }
            if (ceremony != null) {
                epoch = ceremony.epoch
                val next = nextStep(context, ceremony, Instant.now())
                if (next != step) step = next
            } else if (!inSession) {
                // A node busy during a session may miss a call: the session and its answers stay.
                step = CeremonyStep.Message(
                    t(if (startError != null) R.string.status_could_not_start else R.string.validation_node_no_answer),
                    startError ?: t(R.string.validation_node_no_answer_text),
                )
            }
            delay(3_000)
        }
    }
    // The answers kept for this epoch and this account ([SessionKeeper]), read beside the rest: a session never waits for them.
    val identity by produceState<Pair<String, String>?>(null) {
        while (true) {
            withContext(Dispatchers.IO) { runCatching { rpc.identity().let { it.getString("address") to it.getString("state") } }.getOrNull() }?.let { value = it }
            delay(if (value == null) 1_000 else 10_000)
        }
    }
    val account = identity?.first
    val keepers by produceState(emptyList<SessionKeeper>(), epoch, account) {
        value = if (epoch < 0 || account == null) emptyList()
        else withContext(Dispatchers.IO) { runCatching { SessionKeeper.open(context, epoch, account) }.getOrDefault(emptyList()) }
    }
    fun keeper(short: Boolean) = keepers.find { it.key == SessionKey(epoch, short, account.orEmpty().lowercase()) }

    // Said beside the session, never in its way. A node too busy to answer says nothing. One reading alone is not said:
    // a node with few peers may be without one for a moment.
    val warning by produceState<CeremonyWarning?>(null) {
        var last: CeremonyWarning? = null
        while (true) {
            val read = withContext(Dispatchers.IO) { runCatching { rpc.ceremonyWarning() }.getOrNull() }
            value = read.takeIf { it == last || it == CeremonyWarning.WrongClock }
            last = read
            delay(10_000)
        }
    }

    val shortFlips = remember(epoch) { SessionFlips(rpc, short = true, keywords = null) }
    val longFlips = remember(epoch) { SessionFlips(rpc, short = false, keywords = keywords) }

    // The ads read by the main screen, read again while waiting only: in a session the node works for the flips alone.
    val ads = remember { AdsModel.of(context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val waiting = step is CeremonyStep.Waiting || step is CeremonyStep.Done
    LaunchedEffect(waiting) { if (waiting) ads.run(lifecycle) }
    // As the main screen: back here after freeing some storage, say, the node starts.
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { withContext(Dispatchers.IO) { NodeService.startAgain(context) } } }

    var leaving by remember { mutableStateOf(false) }
    BackHandler {
        if (step is CeremonyStep.ShortSession || step is CeremonyStep.LongSession) leaving = true else onClose()
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(t(R.string.validation_leave_title)) },
            text = { Text(t(R.string.validation_leave_text)) },
            confirmButton = { TextButton(onClick = onClose) { Text(t(R.string.ceremony_leave)) } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(t(R.string.ceremony_stay)) } },
        )
    }

    Box(modifier.fillMaxSize().padding(16.dp)) {
        when (val current = step) {
            CeremonyStep.Checking -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is CeremonyStep.Message -> Info(current.title, current.text, warning, onClose)
            is CeremonyStep.Waiting -> Waiting(current.times, shortFlips, ads.ads, warning)
            is CeremonyStep.ShortSession -> RealSession(current.times, epoch, short = true, shortFlips, keeper(true), warning, startError, blankRule(short = true, identity?.second), stateKnown = identity != null) { checks++ }
            is CeremonyStep.LongSession -> RealSession(current.times, epoch, short = false, longFlips, keeper(false), warning, startError, blankRule(short = false, identity?.second), stateKnown = identity != null) { checks++ }
            is CeremonyStep.Done -> Done(current.times, epoch, ads.ads, warning, onClose)
        }
    }
}

@Composable
private fun Info(title: String, text: String, warning: CeremonyWarning?, onClose: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(text)
        WarningText(warning)
        OutlinedButton(onClick = onClose) { Text(t(R.string.common_close)) }
    }
}

/** The [warning] in full, where nothing is timed. */
@Composable
private fun WarningText(warning: CeremonyWarning?) {
    val text = when (warning ?: return) {
        CeremonyWarning.WrongClock -> R.string.node_clock_wrong
        CeremonyWarning.NoPeers -> R.string.validation_no_peers
        CeremonyWarning.Syncing -> R.string.reminder_node_syncing
    }
    Text(t(text), color = MaterialTheme.colorScheme.error)
}

/**
 * After the long answers: the node still sends the short answers (their hash went in the short session)
 * once the long ones are sent. Both in blocks, the app may close; until then the node must run.
 */
@Composable
private fun Done(times: CeremonyTimes, epoch: Int, ads: List<ChainAd>, warning: CeremonyWarning?, onClose: () -> Unit) {
    val context = LocalContext.current
    var inBlocks by remember { mutableStateOf(false) }
    LaunchedEffect(epoch) {
        while (!inBlocks) {
            inBlocks = withContext(Dispatchers.IO) {
                runCatching { answersInBlocks(rpc(context).ownTransactions(), epoch) }.getOrDefault(false)
            }
            if (!inBlocks) delay(5_000)
        }
    }
    val shortSent = remember(epoch) { NodeSettings.answersSent(context, epoch, short = true) }
    val longSent = remember(epoch) { NodeSettings.answersSent(context, epoch, short = false) }
    val report = sentReport(shortSent, longSent, inBlocks)
    val shortBlankSent = remember(epoch) { NodeSettings.blankSent(context, epoch, short = true) }
    val longBlankSent = remember(epoch) { NodeSettings.blankSent(context, epoch, short = false) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            t(
                when {
                    report != SentReport.All -> R.string.validation_not_all_sent
                    shortBlankSent && longBlankSent -> R.string.validation_blank_sent_title
                    else -> R.string.validation_answers_sent
                },
            ),
            style = MaterialTheme.typography.headlineSmall,
        )
        val sentBefore = remember(epoch) {
            listOf(true, false).any { NodeSettings.answersSentBeforeFile(context, epoch, it).exists() }
        }
        if (sentBefore) Text(t(R.string.validation_sent_before), color = MaterialTheme.colorScheme.error)
        blankSentLines(shortBlankSent, longBlankSent).forEach { Text(t(it), color = MaterialTheme.colorScheme.error) }
        val shortLate = remember(epoch) { NodeSettings.shortSentLateFile(context, epoch).exists() }
        if (shortLate && !inBlocks) Text(t(R.string.validation_short_late), color = MaterialTheme.colorScheme.error)
        if (inBlocks) {
            Text(t(R.string.validation_in_blocks))
        } else if (report != SentReport.All) {
            val lines = remember(epoch, report) {
                notSentLines(report, NodeSettings.leftBlank(context, epoch, short = true), NodeSettings.leftBlank(context, epoch, short = false))
            }
            lines.forEach { Text(t(it), color = MaterialTheme.colorScheme.error) }
            Text(t(R.string.validation_maybe_other_app))
            if (report != SentReport.NoneSent) Text(t(R.string.validation_keep_sync_to_end))
        } else {
            Text(t(R.string.validation_putting_in_blocks))
            CircularProgressIndicator()
        }
        WarningText(warning)
        Text(t(R.string.validation_ends_at, dateTime(times.longEnd)))
        OutlinedButton(onClick = onClose) { Text(t(R.string.common_close)) }
        WaitingAds(ads, Modifier.padding(top = 12.dp))
    }
}

/** Before the short session: when it starts, the time left, the flips loaded so far, and the ads. */
@Composable
private fun Waiting(times: CeremonyTimes, flips: SessionFlips, ads: List<ChainAd>, warning: CeremonyWarning?) {
    val state = flips.watch(active = true)
    val now by produceState(Instant.now()) {
        while (true) {
            delay(250)
            value = Instant.now()
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(t(R.string.validation_title), style = MaterialTheme.typography.headlineSmall)
        Text(t(R.string.validation_short_starts_at, dateTime(times.start), timeUntil(now, times.start)))
        Text(
            countdownClock(now, times.start),
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
        )
        Text(t(R.string.validation_keep_open))
        WarningText(warning)
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.hashes.isNotEmpty()) {
            val regular = state.hashes.filter { !it.extra }
            Text(t(R.string.validation_flips_ready, regular.count { it.hash in state.loaded }, regular.size))
        }
        WaitingAds(ads, Modifier.padding(top = 12.dp))
    }
}

/**
 * A session with the node's flips: the timer ends with the session, the answers go 10 s before, or when
 * the validator taps Submit; a session nobody answered is left unsent under [BlankRule.Hold]. [onSent] runs once the
 * node has them. [keeper] keeps the answers through a closed app; null until it is read.
 */
@Composable
private fun RealSession(
    times: CeremonyTimes,
    epoch: Int,
    short: Boolean,
    flips: SessionFlips,
    keeper: SessionKeeper?,
    warning: CeremonyWarning?,
    startError: String?,
    blankRule: BlankRule,
    stateKnown: Boolean,
    onSent: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = flips.watch(active = true, extrasFrom = if (short) times.extraFlipsFrom else null)
    var sending by remember { mutableStateOf(false) }
    var sendError by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<SubmittedAnswer>?>(null) }
    // The short answers were refused as sent before: said once at the start of the long session.
    val sentBeforeNotice = remember {
        !short && NodeSettings.answersSentBeforeFile(context, epoch, short = true).exists() &&
            !NodeSettings.sentBeforeNoticeSeenFile(context, epoch).exists()
    }
    // The long session opens although this phone sent no short answers: said for the whole session.
    val noShortSent = remember { !short && !NodeSettings.answersSent(context, epoch, short = true) }
    val shortLeftBlank = remember { noShortSent && NodeSettings.leftBlank(context, epoch, short = true) }
    val shortLate = remember { !short && NodeSettings.shortSentLateFile(context, epoch).exists() }
    val sessionStart = if (short) times.start else times.shortEnd
    val sessionEnd = if (short) times.shortEnd else times.longEnd
    val endsAt = remember(sessionEnd) { elapsedAt(sessionEnd) }
    val submitAt = remember(sessionEnd) { elapsedAt(if (short) times.shortSubmit else times.longSubmit) }
    val totalMs = Duration.between(sessionStart, sessionEnd).toMillis()

    /** Sends the answers, again every 2 s while the node refuses them and the session lasts. */
    fun send(answers: List<SubmittedAnswer>) {
        if (sending) return
        pending = answers
        sending = true
        sendError = null
        scope.launch {
            var firstTry = true
            while (true) {
                val error = withContext(Dispatchers.IO) {
                    runCatching { rpc(context).submitAnswers(short, answers) }.exceptionOrNull()?.message
                }
                if (error == null || isAlreadySent(error) || isSentBefore(error)) {
                    val late = short && takenLate(error, Instant.now(), sessionEnd)
                    if (late) withContext(Dispatchers.IO) { runCatching { NodeSettings.shortSentLateFile(context, epoch).createNewFile() } }
                    withContext(Dispatchers.IO) { NodeSettings.markAnswersSent(context, epoch, short, before = isSentBefore(error), blank = blankWasSent(answers, error, firstTry)) }
                    onSent()
                    return@launch
                }
                firstTry = false
                sendError = error
                if (Instant.now() >= sessionEnd) break
                delay(2_000)
            }
            sending = false
        }
    }

    val shown = if (short) shortSessionFlips(state.hashes, state.replaced) else state.hashes.map { it.hash }
    val title = if (short) t(R.string.validation_short_session) else t(R.string.validation_long_session)
    when {
        sending || pending != null && sendError == null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(t(R.string.validation_sending))
            sendError?.let { Text(t(R.string.validation_send_retrying, it), color = MaterialTheme.colorScheme.error) }
            CircularProgressIndicator()
        }
        sendError != null -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(t(R.string.validation_send_failed, sendError.orEmpty()), color = MaterialTheme.colorScheme.error)
            Button(onClick = { pending?.let { send(it) } }) { Text(t(R.string.common_try_again)) }
        }
        shown.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(startError ?: state.error ?: t(R.string.validation_loading_flips))
        }
        else -> Session(
            title = title,
            flips = shown.map { state.flip(it) },
            endsAt = endsAt,
            totalMs = totalMs,
            submitAt = submitAt,
            withKeywords = !short,
            notice = when {
                sentBeforeNotice -> t(R.string.validation_sent_before)
                shortLeftBlank -> t(R.string.validation_blank_short_notice)
                noShortSent -> t(R.string.validation_no_short_notice)
                shortLate -> t(R.string.validation_short_late)
                else -> null
            },
            // Seen once the line is on screen with the flips: this screen's scope outlives the line.
            onNoticeShown = { if (sentBeforeNotice) scope.launch(Dispatchers.IO) { runCatching { NodeSettings.sentBeforeNoticeSeenFile(context, epoch).createNewFile() } } },
            warning = if (startError != null) t(R.string.status_could_not_start) else when (warning) {
                null -> null
                CeremonyWarning.WrongClock -> t(R.string.validation_wrong_clock)
                CeremonyWarning.NoPeers -> t(R.string.status_no_peers)
                CeremonyWarning.Syncing -> t(R.string.status_syncing)
            },
            blankRule = blankRule,
            undecided = !stateKnown || keeper == null,
            onHeldBack = { blank -> scope.launch(Dispatchers.IO) { NodeSettings.markLeftBlank(context, epoch, short, blank) } },
            keeper = keeper,
            sessionHashes = state.hashes.map { it.hash }.toSet(),
        ) { answers ->
            send(if (short) shortSessionAnswers(state.hashes.map { it.hash }, answers) else longSessionAnswers(shown, answers))
        }
    }
}

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/**
 * The flips of one session as the node delivers them: the node lists the flips, marks each one ready
 * once it can decrypt it, then gives its images and, in the long session, its keywords.
 */
private class SessionFlips(private val rpc: NodeRpc, val short: Boolean, private val keywords: List<Keyword>?) {
    private val flips = ConcurrentHashMap<String, Flip>()
    private val words = ConcurrentHashMap<String, List<Keyword>>()

    /** The last list from the node: a screen that opens later starts from it. */
    @Volatile
    private var lastHashes: List<FlipHash> = emptyList()

    /** The regular flips replaced by extra flips ([replaceWithExtras]), kept for the session. */
    @Volatile
    private var replaced: Map<String, String> = emptyMap()

    class State(
        val hashes: List<FlipHash>,
        val loaded: Set<String>,
        val replaced: Map<String, String>,
        val error: String?,
        private val of: (String) -> Flip,
    ) {
        fun flip(hash: String): Flip = of(hash)
    }

    private fun state(hashes: List<FlipHash>, error: String?) = State(hashes, flips.keys.toSet(), replaced, error) { hash ->
        val flip = flips[hash]
        val flipWords = words[hash]
        when {
            flip == null -> Flip.loading(hash)
            flipWords == null -> flip
            else -> Flip(flip.hash, flip.images, flip.leftOrder, flip.rightOrder, flipWords)
        }
    }

    /**
     * Asks the node for the flips again and loads those that became ready; from [extrasFrom], extra flips
     * replace the flips that did not load. Blocks: not on the main thread.
     */
    fun refresh(extrasFrom: Instant?): State {
        val hashes = try {
            rpc.flipHashes(short)
        } catch (e: Exception) {
            // Keeps the flips already listed: a session on screen must not lose them to a missed call.
            return state(lastHashes, e.message ?: t(R.string.validation_no_flip_list))
        }
        lastHashes = hashes
        val all = keywords
        for (hash in hashes.filter { it.ready }.map { it.hash }) {
            if (!flips.containsKey(hash)) runCatching { rpc.flip(hash) }.onSuccess { flips[hash] = it }
            if (all != null && flips.containsKey(hash) && !words.containsKey(hash)) {
                runCatching { rpc.flipKeywords(hash, all) }.onSuccess { if (it.isNotEmpty()) words[hash] = it }
            }
        }
        if (extrasFrom != null && Instant.now() >= extrasFrom) replaced = replaceWithExtras(hashes, flips.keys, replaced)
        return state(hashes, null)
    }

    /** Keeps the state current while [active]: every 2 s while flips are missing, else every 10 s. */
    @Composable
    fun watch(active: Boolean, extrasFrom: Instant? = null): State {
        var state by remember { mutableStateOf(state(lastHashes, null)) }
        LaunchedEffect(this, active, extrasFrom) {
            while (active) {
                state = withContext(Dispatchers.IO) { refresh(extrasFrom) }
                val complete = state.hashes.isNotEmpty() && state.hashes.all {
                    it.hash in state.loaded && (keywords == null || words.containsKey(it.hash))
                }
                delay(if (complete) 10_000 else 2_000)
            }
        }
        return state
    }
}

/**
 * The node's keyword list (keywords/keywords.json of idena-go) in the app's language (`keywords-fr.json` in French, the
 * same indexes, B-26): flip_words gives indexes into it.
 */
internal fun loadKeywords(context: Context): List<Keyword> = readKeywords(context, t(R.string.keywords_file))

/** [keyword] of the English list in the app's language: the practice flips name theirs in English. */
internal fun keywordTranslator(context: Context): (Keyword) -> Keyword {
    val english = readKeywords(context, ENGLISH_KEYWORDS)
    val shown = loadKeywords(context)
    val byEnglish = english.indices.associate { (english[it].name to english[it].description) to shown[it] }
    return { byEnglish[it.name to it.description] ?: it }
}

private const val ENGLISH_KEYWORDS = "keywords.json"

private fun readKeywords(context: Context, file: String): List<Keyword> {
    val array = JSONArray(context.assets.open(file).bufferedReader().use { it.readText() })
    return (0 until array.length()).map {
        val item = array.getJSONObject(it)
        Keyword(item.getString("name"), item.optString("desc"))
    }
}

/** [instant] as [SystemClock.elapsedRealtime] time, for the session timer. */
private fun elapsedAt(instant: Instant): Long =
    SystemClock.elapsedRealtime() + Duration.between(Instant.now(), instant).toMillis()

private fun dateTime(instant: Instant): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(instant)
