package io.github.truongfelix.idenanode

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The History screen, opened from the Identity (its ceremonies), Wallet (its transactions) and Node (its mining) pages: the ceremonies (with each recorded validation report), the
 * transactions and the mining rewards of the account, all from the app's own node.
 */
class HistoryActivity : AppActivity() {
    companion object {
        private const val EXTRA_TAB = "tab"

        /** Opens the History on [tab]. */
        fun open(context: Context, tab: HistoryTab) =
            context.startActivity(Intent(context, HistoryActivity::class.java).putExtra(EXTRA_TAB, tab.name))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val first = HistoryTab.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_TAB) } ?: HistoryTab.Ceremonies
        setContent {
            PageTheme {
                Scaffold { padding ->
                    HistoryScreen(first, onClose = { finish() }, modifier = Modifier.padding(padding))
                }
            }
        }
    }
}

/** The History's lists. */
enum class HistoryTab(@StringRes val title: Int) {
    Ceremonies(R.string.wallet_history_tab_ceremonies),
    Transactions(R.string.wallet_history_tab_transactions),
    Mining(R.string.wallet_history_tab_mining),
}

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

private fun readHistory(context: Context): IdentityHistory =
    parseIdentityHistory(rpc(context).call("dna_identityHistory", readTimeoutMs = 30_000) as JSONObject)

/** [count] transactions of [address], the newest first, from [token] on; and the next page's token. */
internal fun readTransactions(context: Context, address: String, token: String?, count: Int = 30): Pair<List<HistoryTx>, String?> {
    val args = JSONObject().put("address", address).put("count", count)
    if (token != null) args.put("token", token)
    return parseTransactions(rpc(context).call("bcn_transactions", JSONArray().put(args), readTimeoutMs = 30_000) as? JSONObject)
}

/** The receipts read while the app runs, by hash: a transaction in a block keeps its receipt. */
private val receiptsRead = ConcurrentHashMap<String, ContractReceipt>()

/** [txs] with the receipts of the contract transactions among them: those not read yet in one request, a failure leaving them without. */
internal fun readReceipts(context: Context, txs: List<HistoryTx>): List<HistoryTx> {
    val missing = txs.filter { it.needsReceipt && !receiptsRead.containsKey(it.hash) }.map { it.hash }
    runCatching { rpc(context).batchSettled("bcn_txReceipt", missing.map { JSONArray().put(it) }) }.getOrNull()?.forEachIndexed { i, read ->
        parseContractReceipt(read.getOrNull() as? JSONObject)?.let { receiptsRead[missing[i]] = it }
    }
    return withReceipts(txs, receiptsRead)
}

/** A date without the time. */
internal val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

/** An amount with at most 4 decimals, without the unit (the label names it). */
internal fun amount(value: BigDecimal): String = value.setScale(4, RoundingMode.DOWN).stripTrailingZeros().toPlainString()

/** The transaction open over the lists, kept through a recreated screen. */
private val openSaver = Saver<OpenTx?, String>(save = { it?.let(::openTxToText) ?: "" }, restore = { openTxFromText(it) })

@Composable
fun HistoryScreen(first: HistoryTab, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(first) }
    var history by remember { mutableStateOf<IdentityHistory?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    // The user asked for the read under way: only then the list shows that it is read again.
    var asked by remember { mutableStateOf(false) }
    var wait by remember { mutableLongStateOf(FIRST_WAIT) }
    var reads by remember { mutableIntStateOf(0) }
    // The reads that ended, well or not: one can end before the next frame (the node off), [reading] unseen.
    var answers by remember { mutableIntStateOf(0) }
    LaunchedEffect(reads) {
        reading = true
        // What was read before stays when the node does not answer.
        withContext(Dispatchers.IO) { runCatching { readHistory(context) } }
            .onSuccess {
                wait = nextWait(wait, found = it != history)
                history = it
                error = null
            }
            .onFailure {
                wait = nextWait(wait, found = false)
                error = it.message.toString()
            }
        reading = false
        asked = false
        answers++
    }
    // Read again while the node is still finding its ceremonies and the screen is in sight, also when an answer brought
    // nothing new, but then more and more seldom: each read is much work for the node.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(answers, reading) {
        if (!reading && history?.ceremoniesComplete == false) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay(wait)
                reads++
            }
        }
    }
    // The transactions, the filter and the places in the lists stay when another tab or a transaction is shown.
    val address = history?.address
    val scope = rememberCoroutineScope()
    val loaded = rememberSaveable { mutableIntStateOf(0) }
    val txs = remember(address) { address?.let { TxLoader(context, scope, it, loaded) } }
    val ceremoniesList = rememberLazyListState()
    val txList = rememberLazyListState()
    val miningList = rememberLazyListState()
    var open by rememberSaveable(stateSaver = openSaver) { mutableStateOf(null) }
    // Another account since: its transaction is not this one's.
    val shown = open?.takeIf { address == null || it.account.equals(address, ignoreCase = true) }?.tx
    var filter by rememberSaveable { mutableStateOf(TxFilter.All) }
    var openEpoch by rememberSaveable { mutableStateOf<Int?>(null) }
    var pickedEpoch by rememberSaveable { mutableStateOf<Int?>(null) }
    val names = rememberTxNames(txs, shown)
    val file = rememberTxFile(txs)

    if (shown != null && address != null) {
        BackHandler { open = null }
        // The one of the list may have its receipt by now.
        TxDetails(txs?.pages?.txs?.firstOrNull { it.hash == shown.hash } ?: shown, address, names, onClose = { open = null }, modifier)
        return
    }
    BackHandler(onBack = onClose)
    ScreenFrame(t(R.string.wallet_history_title), onClose, modifier) {
        HistoryTabs(tab) { tab = it }
        val known = history
        error?.let { ErrorNote(t(R.string.wallet_node_no_answer, it)) { asked = true; reads++ } }
        if (known == null || txs == null) {
            if (error == null) BusyLine()
            return@ScreenFrame
        }
        val again = { asked = true; reads++; Unit }
        when (tab) {
            HistoryTab.Ceremonies -> HistoryList(ceremoniesList, asked, again, Modifier.weight(1f)) {
                ceremonies(known, openEpoch) { openEpoch = if (openEpoch == it) null else it }
            }
            HistoryTab.Transactions -> TransactionsTab(txs, names, file, filter, { filter = it }, txList, onOpen = { open = OpenTx(known.address, it) }, Modifier.weight(1f))
            HistoryTab.Mining -> HistoryList(miningList, asked, again, Modifier.weight(1f)) { mining(known, pickedEpoch) { pickedEpoch = it } }
        }
    }
}

/** The lists to choose from, all in sight: side by side where they fit, else on two lines. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryTabs(tab: HistoryTab, onPick: (HistoryTab) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        HistoryTab.entries.forEach {
            FilterChip(
                selected = tab == it,
                onClick = { onPick(it) },
                label = { Text(t(it.title), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
            )
        }
    }
}

/** A list of the History, read again when it is pulled down (a screen reader has it as an action of the list). */
@Composable
internal fun HistoryList(list: LazyListState, refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) {
    val action = t(R.string.wallet_history_refresh)
    PullRefresh(refreshing, onRefresh, list, modifier) {
        LazyColumn(
            Modifier.fillMaxSize().semantics { customActions = listOf(CustomAccessibilityAction(action) { onRefresh(); true }) },
            state = list,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
            content = content,
        )
    }
}

/** A note of a list. */
@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) = QuietText(text, modifier, MaterialTheme.typography.bodySmall)
