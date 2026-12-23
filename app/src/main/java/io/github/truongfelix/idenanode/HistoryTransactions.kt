package io.github.truongfelix.idenanode

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How many transactions a page has, and one read while all are loaded. */
private const val PAGE = 30
private const val BIG_PAGE = 100

/** The most a recreated screen reads again at once. */
private const val MOST_AGAIN = 300

/**
 * The transactions of [address] as they are loaded: one read at a time, in [scope]. [count] keeps how many there were
 * for a recreated screen, which reads as many again.
 */
internal class TxLoader(private val context: Context, private val scope: CoroutineScope, private val address: String, private val count: MutableIntState) {
    var pages by mutableStateOf(TxPages())
        private set
    var loading by mutableStateOf(false)
        private set

    /** The newest ones are read again. */
    var refreshing by mutableStateOf(false)
        private set

    /** All the older ones are being loaded, page after page. */
    var loadingAll by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Whether a first page came. */
    var read by mutableStateOf(false)
        private set
    private var job: Job? = null
    val me: String get() = address

    /** The first page, once; as many as there were in a recreated screen. */
    fun first() {
        if (!read) start { page(null, count.intValue.coerceIn(PAGE, MOST_AGAIN)) }
    }

    /** The page after those loaded. */
    fun more() = start { if (read) page(pages.token, PAGE) else page(null, PAGE) }

    fun refresh() = start {
        refreshing = true
        page(null, PAGE)
    }

    /** Loads all the older ones until there are none, the node does not answer, or [stop]. */
    fun all() = start {
        loadingAll = true
        while (loadingAll && pages.token != null && page(pages.token, BIG_PAGE)) Unit
    }

    fun stop() {
        loadingAll = false
        job?.cancel()
    }

    private fun start(what: suspend () -> Unit) {
        if (loading) return
        loading = true
        job = scope.launch {
            try {
                what()
            } finally {
                loading = false
                refreshing = false
                loadingAll = false
            }
        }
    }

    /** Reads the page at [token], the newest without; false when the node did not answer. */
    private suspend fun page(token: String?, size: Int): Boolean {
        val answer = withContext(Dispatchers.IO) { runCatching { readTransactions(context, address, token, size) } }
        val (page, next) = answer.getOrElse {
            error = it.message.toString()
            return false
        }
        pages = if (token == null) pages.newest(page, next) else pages.older(page, next)
        read = true
        error = null
        count.intValue = pages.txs.size
        if (page.any { it.needsReceipt }) scope.launch { receipts(page) }
        return true
    }

    /** Reads the receipts of [txs] still without, and puts them in the list. */
    suspend fun receipts(txs: List<HistoryTx>) {
        val known = withContext(Dispatchers.IO) { txs.filter { it.needsReceipt }.chunked(BIG_PAGE).flatMap { readReceipts(context, it) } }
        pages = pages.copy(txs = withReceipts(pages.txs, known.mapNotNull { tx -> tx.receipt?.let { tx.hash to it } }.toMap()))
    }
}

private fun filterName(filter: TxFilter): String = t(
    when (filter) {
        TxFilter.All -> R.string.wallet_all_transactions
        TxFilter.Received -> R.string.wallet_history_filter_received
        TxFilter.Sent -> R.string.wallet_history_filter_sent
        TxFilter.Identity -> R.string.wallet_history_filter_identity
        TxFilter.Contracts -> R.string.wallet_history_filter_contracts
    },
)

/**
 * The names of the other sides of [txs] and of [open], as the desktop's History (given in Social, else claimed): read
 * again as pages come, but not at each page while all are loaded.
 */
@Composable
internal fun rememberTxNames(txs: TxLoader?, open: HistoryTx?): Map<String, String> {
    val last = remember { arrayOf(emptyList<String>()) }
    if (txs?.loadingAll != true) last[0] = (txs?.pages?.txs.orEmpty() + listOfNotNull(open)).flatMap { listOfNotNull(it.from, it.to) }.distinct()
    return rememberKeptNames(last[0])
}

/** The transactions of the account by month: a [filter], the file to save them in, and [onOpen] for one's details. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransactionsTab(
    txs: TxLoader,
    names: Map<String, String>,
    file: TxFile,
    filter: TxFilter,
    onFilter: (TxFilter) -> Unit,
    list: LazyListState,
    onOpen: (HistoryTx) -> Unit,
    modifier: Modifier,
) {
    LaunchedEffect(txs) { txs.first() }
    val me = txs.me
    var menu by remember { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    val all = txs.pages.txs
    val shown = remember(all, filter) { all.filter { it.matches(filter, me) } }
    val months = remember(shown) { byMonth(shown, ZoneId.systemDefault()) }

    HistoryList(list, txs.refreshing, txs::refresh, modifier) {
        if (all.isNotEmpty()) item("tools") {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Box {
                    MenuButton(filterName(filter)) { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        TxFilter.entries.forEach {
                            DropdownMenuItem(
                                leadingIcon = { RadioButton(selected = it == filter, onClick = null) },
                                text = { Text(filterName(it)) },
                                onClick = { menu = false; onFilter(it) },
                            )
                        }
                    }
                }
                LinkButton(t(R.string.wallet_history_save)) { saving = true }
            }
        }
        if (filter != TxFilter.All && txs.pages.token != null && all.isNotEmpty()) item("filtered") {
            Note(tp(if (shown.isEmpty()) R.plurals.wallet_history_none_of_loaded else R.plurals.wallet_history_of_loaded, all.size, shown.size, all.size))
        }
        txs.error?.let {
            // With transactions shown, "Show more" asks again.
            item("error") { ErrorNote(t(R.string.wallet_node_no_answer, it), onRetry = txs::more.takeIf { all.isEmpty() && !txs.loading }) }
        }
        when {
            txs.read && all.isEmpty() -> item("empty") { EmptyNote(t(R.string.wallet_history_no_transactions)) }
            shown.isEmpty() && all.isNotEmpty() && txs.pages.token == null -> item("empty") { EmptyNote(t(R.string.wallet_history_none_of_kind)) }
        }
        months.forEach { (month, rows) ->
            item(month.toString()) {
                Text(monthName(month), Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            }
            items(rows, key = { it.hash }) { tx -> TxRow(tx, me, names) { onOpen(tx) } }
        }
        when {
            txs.loading && !txs.refreshing -> item("busy") { BusyLine() }
            txs.pages.token != null -> item("more") { OutlinedButton(onClick = txs::more) { Text(t(R.string.wallet_history_show_more)) } }
            shown.isNotEmpty() -> item("end") { Note(t(R.string.wallet_history_all_shown)) }
        }
    }
    if (saving) SaveDialog(txs, file) { saving = false; file.forget() }
}

/** "December 2026", as a title. */
private fun monthName(month: YearMonth): String =
    DateTimeFormatter.ofPattern("LLLL yyyy").format(month).replaceFirstChar { it.titlecase(Locale.getDefault()) }

/** The day and the time without the year, which the month's title has, in the language's order. */
private fun rowDate(timestamp: Long): String =
    DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), "dMMMjmm")).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(timestamp))

/**
 * What it changed, one line each, with the sign: the balance, or the stake, which is then named. Adding to one's own
 * stake changes both. Empty when it moved nothing or does not tell how much; [exact] with all the decimals.
 */
fun HistoryTx.amountLines(me: String, exact: Boolean = false): List<String> {
    val much = if (exact) exactIdna(amount) else listAmount(amount)
    return when (move(me)) {
        TxMove.None, TxMove.Untold -> emptyList()
        TxMove.OwnStake -> listOf(t(R.string.wallet_balance_line, "-$much"), t(R.string.wallet_history_stake_line, "+$much"))
        TxMove.StakeReceived -> listOf(t(R.string.wallet_history_stake_line, "+$much"))
        else -> listOf(sign(me) + much)
    }
}

/** The [amountLines] of a transaction in a list: those that name the stake go [under] its kind, being long, the others at the right. */
@Composable
internal fun TxAmounts(tx: HistoryTx, me: String, under: Boolean) {
    val move = tx.move(me)
    if (under == (move == TxMove.OwnStake || move == TxMove.StakeReceived)) {
        tx.amountLines(me).forEach { Text(it, style = MaterialTheme.typography.titleSmall) }
    }
}

/** Where its coins went, or whom it is about; null when it concerns the account alone. */
private fun HistoryTx.sides(me: String, names: Map<String, String>): String? {
    val other = counterParty(me)?.let { displayName(it, names) }
    return when (move(me)) {
        TxMove.OwnStake -> t(R.string.wallet_history_to_own_stake)
        TxMove.Itself -> t(R.string.wallet_history_to_yourself)
        TxMove.StakeReceived -> t(R.string.wallet_history_stake_from, other.orEmpty())
        else -> when {
            other == null || counterParty(me).equals(me, ignoreCase = true) -> null
            sentBy(me) && type == "replenishStake" -> t(R.string.wallet_history_stake_to, other)
            sentBy(me) -> t(R.string.wallet_history_to, other)
            else -> t(R.string.wallet_history_from, other)
        }
    }
}

/** One transaction of the list: whom it is with, what it is, the day, and the amount with its sign. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TxRow(tx: HistoryTx, me: String, names: Map<String, String>, onClick: () -> Unit) {
    AppCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            TxPicture(tx, me)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                // The amount at the right, or under the kind where they do not fit side by side.
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(txTypeName(tx.type, tx.payload), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleSmall)
                    TxAmounts(tx, me, under = false)
                }
                TxAmounts(tx, me, under = true)
                if (tx.refused) Text(t(R.string.wallet_history_refused_short), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                tx.sides(me, names)?.let { Note(it) }
                Note(rowDate(tx.timestamp))
            }
        }
    }
}

/** The other side's avatar, or what the transaction is about when there is none. */
@Composable
private fun TxPicture(tx: HistoryTx, me: String) {
    val other = tx.counterParty(me)?.takeUnless { it.equals(me, ignoreCase = true) }
    if (other != null) return Avatar(other, 40.dp)
    val icon: ImageVector = when (tx.type) {
        "submitFlip", "deleteFlip" -> AppIcons.Flips
        "online" -> AppIcons.Node
        "send", "burn", "replenishStake" -> AppIcons.Wallet
        "deployContract", "callContract", "terminateContract" -> AppIcons.Votes
        else -> AppIcons.Identity
    }
    Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** All a transaction says: the exact amount and fee, the full date, both addresses and the hash, to copy. */
@Composable
internal fun TxDetails(tx: HistoryTx, me: String, names: Map<String, String>, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val move = tx.move(me)
    val small = MaterialTheme.typography.bodyMedium
    ScreenFrame(t(R.string.wallet_history_details), onClose, modifier, scroll = rememberScrollState()) {
        PageCard {
            SectionTitle(txTypeName(tx.type, tx.payload))
            tx.amountLines(me, exact = true).forEach { Text(it, style = MaterialTheme.typography.headlineSmall) }
            tx.sides(me, names)?.let { QuietText(it) }
            if (tx.refused) {
                Text(t(R.string.wallet_history_refused_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                Text(
                    if (tx.amount.signum() > 0) t(R.string.wallet_history_refused_amount, exactIdna(tx.amount)) else t(R.string.wallet_history_refused_no_amount),
                    style = small,
                )
                tx.receipt?.error?.ifEmpty { null }?.let { Text(t(R.string.wallet_history_refused_why, it), style = small) }
            }
            if (move == TxMove.Untold) Note(t(if (tx.type == "activation") R.string.wallet_history_untold_invitation else R.string.wallet_history_untold_stake))
            if (tx.needsReceipt) Note(t(R.string.wallet_history_no_receipt))
        }
        PageCard {
            if (tx.sentBy(me)) {
                DetailLine(t(R.string.wallet_history_fee_name), exactIdna(tx.totalFee))
                tx.receipt?.takeIf { it.gasCost.signum() > 0 }?.let { DetailLine(t(R.string.wallet_history_gas), exactIdna(it.gasCost)) }
            } else {
                DetailLine(t(R.string.wallet_history_fee_of_sender), exactIdna(tx.totalFee))
            }
            if (tx.tips.signum() > 0) DetailLine(t(R.string.wallet_history_tip), exactIdna(tx.tips))
            DetailLine(t(R.string.wallet_history_date), fullDate(tx.timestamp))
            DetailLine(t(R.string.wallet_history_epoch_name), tx.epoch.toString())
            tx.receipt?.method?.ifEmpty { null }?.let { DetailLine(t(R.string.wallet_history_method), it) }
        }
        tx.comment()?.let {
            PageCard {
                Text(t(R.string.wallet_history_comment), style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(if (it.length > MOST_COMMENT) it.shortened(MOST_COMMENT) + "…" else it, style = small) }
                if (it.length > MOST_COMMENT) Note(t(R.string.wallet_history_comment_cut))
            }
        }
        PageCard {
            AddressPart(t(R.string.wallet_history_from_name), tx.from, me, names)
            tx.to?.let { AddressPart(t(if (tx.type in CONTRACT_TYPES) R.string.wallet_history_contract else R.string.wallet_history_to_name), it, me, names) }
        }
        PageCard {
            Text(t(R.string.wallet_history_hash), style = MaterialTheme.typography.titleSmall)
            HashLine(tx.hash)
        }
    }
}

/** As [PageLine], but a value too long to stand beside its [name] goes under it: an amount is not cut in two. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailLine(name: String, value: String) {
    FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
        QuietText(name, Modifier.padding(end = 12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The day in full and the time to the second. */
private fun fullDate(timestamp: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(timestamp))

/** One side of a transaction: its [role], who it is, and its full address to copy. */
@Composable
private fun AddressPart(role: String, address: String, me: String, names: Map<String, String>) {
    val name = names[address.lowercase()] ?: shortAddress(address)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(address, 40.dp)
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Note(role)
            Text(if (address.equals(me, ignoreCase = true)) t(R.string.socialb_title_you, name) else name, style = MaterialTheme.typography.titleSmall)
        }
    }
    AddressLine(address)
}

/** As [AddressLine], for a transaction's hash. */
@Composable
private fun HashLine(hash: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(hash) { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(hash, Modifier.weight(1f).padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, color = color)
        IconButton(onClick = {
            clipboard.setText(AnnotatedString(hash))
            copied = true
        }) {
            Icon(if (copied) Icons.Filled.Check else CopyIcon, contentDescription = t(if (copied) R.string.wallet_copied else R.string.wallet_history_copy_hash), tint = color)
        }
    }
}

/** Writes [text] to the document the user chose ([onOpen]: its former content is gone); stops between two parts when cancelled. */
private suspend fun writeText(context: Context, uri: Uri, text: String, onOpen: () -> Unit) = withContext(Dispatchers.IO) {
    val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException(t(R.string.socialb_file_not_written))
    onOpen()
    out.use { file ->
        text.chunked(64 * 1024).forEach {
            ensureActive()
            file.write(it.toByteArray(Charsets.UTF_8))
        }
    }
}

/** Deletes the document at [uri]; false when it could not be. */
private fun delete(context: Context, uri: Uri): Boolean = runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)

/** Whether the document at [uri] is known to be empty. */
private fun isEmpty(context: Context, uri: Uri): Boolean =
    runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize == 0L } }.getOrNull() == true

/**
 * The file the transactions are saved in: written whole or not left behind. Kept above the tabs, so that the answer of
 * Android's picker finds it even when the app was stopped behind the picker and the node does not answer yet.
 */
internal class TxFile(private val context: Context, private val scope: CoroutineScope, saved: MutableState<String?>, failed: MutableState<String?>) {
    /** What was saved, once it is. */
    var saved by saved
        private set
    var failed by failed
        private set

    /** The file is being written. */
    var busy by mutableStateOf(false)
        private set
    private var job: Job? = null

    /** The picker was opened by this very screen: its transactions are still those the user saw. */
    private var asked = false

    fun asking() {
        asked = true
        failed = null
    }

    fun stop() = job?.cancel()

    fun forget() {
        saved = null
        failed = null
    }

    /** Android made the document at [uri] for the user (null: nothing chosen). */
    fun chosen(uri: Uri?, txs: TxLoader?) {
        val here = asked
        asked = false
        if (uri == null || busy) return
        busy = true
        job = scope.launch {
            try {
                if (!here || txs == null) {
                    // One the user picked to write over still has its content, and stays. Stop does not leave it half done.
                    val left = withContext(NonCancellable) { withContext(Dispatchers.IO) { !takeBack(false, { isEmpty(context, uri) }, { delete(context, uri) }) } }
                    failed = t(R.string.wallet_history_save_gone) + leftText(left)
                } else {
                    save(uri, txs)
                }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun save(uri: Uri, txs: TxLoader) {
        var list = txs.pages.txs
        val opened = AtomicBoolean()
        val broken = writeOrDelete(delete = { takeBack(opened.get(), { isEmpty(context, uri) }, { delete(context, uri) }) }) {
            // The gas and the verdict of contracts, for those whose receipt did not come yet.
            txs.receipts(list)
            list = txs.pages.txs
            writeText(context, uri, withContext(Dispatchers.Default) { transactionsCsv(list, txs.me) }) { opened.set(true) }
        }
        if (broken == null) {
            val without = list.count { it.needsReceipt }
            saved = tp(R.plurals.wallet_history_saved, list.size, list.size) +
                if (without > 0) " " + tp(R.plurals.wallet_history_saved_without_gas, without, without) else ""
        } else {
            failed = (if (broken.stopped) t(R.string.wallet_history_save_stopped) else t(R.string.wallet_history_save_failed, broken.why)) + leftText(broken.left)
        }
    }

    private fun leftText(left: Boolean) = if (left) " " + t(R.string.wallet_history_save_left) else ""

    /** Opens the picker. */
    var pick: () -> Unit = {}
}

/** The [TxFile] of the screen, for the transactions of [txs]. */
@Composable
internal fun rememberTxFile(txs: TxLoader?): TxFile {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = rememberSaveable { mutableStateOf<String?>(null) }
    val failed = rememberSaveable { mutableStateOf<String?>(null) }
    val file = remember { TxFile(context, scope, saved, failed) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { file.chosen(it, txs) }
    file.pick = {
        file.asking()
        picker.launch("idena-transactions-${LocalDate.now(ZoneOffset.UTC)}.csv")
    }
    return file
}

/**
 * Saves the transactions loaded in a CSV file, where the user chooses: says how far back they go, and loads the older
 * ones first when asked. Both can be stopped; while the file is written only that closes it.
 */
@Composable
private fun SaveDialog(txs: TxLoader, file: TxFile, onClose: () -> Unit) {
    val list = txs.pages.txs
    val close = {
        if (!file.busy) {
            txs.stopIfAll()
            onClose()
        }
    }
    AppDialog(
        onDismissRequest = close,
        title = { Text(t(R.string.wallet_history_save_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val done = file.saved
                if (done != null) {
                    Text(done, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    return@Column
                }
                if (file.busy) {
                    BusyLine(tp(R.plurals.wallet_history_saving, list.size, list.size))
                    return@Column
                }
                file.failed?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
                list.lastOrNull()?.let {
                    Text(tp(R.plurals.wallet_history_save_loaded, list.size, list.size, dayFormat.format(Instant.ofEpochSecond(it.timestamp))))
                }
                when {
                    txs.loadingAll -> {
                        BusyLine(tp(R.plurals.wallet_history_loading_all, list.size, list.size))
                        OutlinedButton(onClick = txs::stop) { Text(t(R.string.wallet_history_stop)) }
                    }
                    txs.pages.token != null -> {
                        txs.error?.let { Text(t(R.string.wallet_node_no_answer, it), color = MaterialTheme.colorScheme.error) }
                        Text(t(R.string.wallet_history_save_older))
                        OutlinedButton(onClick = txs::all, enabled = !txs.loading) { Text(t(R.string.wallet_history_load_all)) }
                    }
                    txs.read -> Text(t(R.string.wallet_history_save_complete))
                }
                Note(t(R.string.wallet_history_save_note))
            }
        },
        dismissButton = if (file.saved == null && !file.busy) ({ TextButton(onClick = close) { Text(t(R.string.common_cancel)) } }) else null,
        confirmButton = {
            when {
                file.saved != null -> TextButton(onClick = close) { Text(t(R.string.common_close)) }
                file.busy -> TextButton(onClick = { file.stop() }) { Text(t(R.string.wallet_history_stop)) }
                else -> TextButton(onClick = file.pick, enabled = list.isNotEmpty() && !txs.loading) { Text(t(R.string.wallet_history_save_choose)) }
            }
        },
    )
}

/** Leaving the dialog stops what it started, not the list's own reads. */
private fun TxLoader.stopIfAll() {
    if (loadingAll) stop()
}
