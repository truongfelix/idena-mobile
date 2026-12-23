package io.github.truongfelix.idenanode

import android.content.Context
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * My ads, opened from the Identity page: the ads this identity makes, each with its stage and its one next step
 * (MyAds.kt): a draft goes to review, an approved ad is shown, a shown ad gets more burns. + New opens the form.
 */
class MyAdsActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PageTheme {
                Scaffold { padding ->
                    MyAdsScreen(onClose = { finish() }, modifier = Modifier.padding(padding))
                }
            }
        }
    }
}

internal fun adStore(context: Context) = AdDraftStore(File(context.filesDir, "ads"))

internal fun myAdsNode(context: Context) =
    MyAdsNode(NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))) { cid -> IpfsStore.cached(context, cid) ?: IpfsStore.fetch(context, cid) }

@Composable
fun MyAdsScreen(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The draft open in the form ("" for a new ad), and the voting open on its page.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var votingOf by rememberSaveable { mutableStateOf<String?>(null) }
    var reloads by rememberSaveable { mutableIntStateOf(0) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var read by remember { mutableStateOf<Result<Pair<String, MyAds>>?>(null) }
    var acting by remember { mutableStateOf<Acting?>(null) }
    // The dialog to open once the list is read, as "<action> <ad>": the form's "Send to review", or the one a rotation
    // closed. Never one that began to send.
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    // What is written in the dialog [asked] names.
    val form = rememberSaveable(saver = AdDialogForm.Saver) { AdDialogForm() }
    // The list stays while it is read again. What was sent or written may have changed its steps: each time counts in
    // [changes], and they stay shut until a read begun after the last one succeeds ([asOf]). A pull counts for nothing.
    var changes by remember { mutableIntStateOf(0) }
    var asOf by remember { mutableIntStateOf(-1) }
    var refreshing by remember { mutableStateOf(false) }
    // As last read: a dialog stays open whatever a later read gives.
    var me by remember { mutableStateOf<String?>(null) }
    var balance by remember { mutableStateOf<BigDecimal?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(reloads) {
        val from = changes
        val now = withContext(Dispatchers.IO) {
            runCatching {
                val node = myAdsNode(context)
                val address = node.me()
                address to node.list(adStore(context), address)
            }
        }
        now.onSuccess { (address, ads) ->
            me = address
            balance = ads.balance
            asOf = from
            // What the dialog shows and plans is another account's.
            if (acting?.let { it.address != address } == true) {
                acting = null
                asked = null
                form.clear()
            }
        }
        read = now
        refreshing = false
    }
    val load = { pulled: Boolean -> if (!pulled) changes++; refreshing = pulled; reloads++ }
    // What ended ([Publications], [AdSends]), from here or before the app was stopped, and is not said yet.
    val ended = Publications.endedAds()
    val updating = asOf != changes || ended.isNotEmpty()
    LaunchedEffect(read, updating, asked) {
        val wanted = asked ?: return@LaunchedEffect
        if (updating || acting != null) return@LaunchedEffect
        val (address, mine) = read?.getOrNull() ?: return@LaunchedEffect
        val ads = mine.ads
        val found = ads.firstOrNull { wanted == asking(mainAction(it.stage.kind).second, it) && !it.sending() }
        if (found != null) {
            acting = Acting(mainAction(found.stage.kind).second, found, address)
        } else {
            asked = null
            form.clear()
        }
    }
    LaunchedEffect(Unit) { Publications.resume(context) }
    // Said once, after what the list says already, and the list read again: not under the form or a voting, where nobody sees it.
    val listed = editing == null && votingOf == null
    LaunchedEffect(ended, listed) {
        if (ended.isEmpty() || !listed) return@LaunchedEffect
        message = withLines(message, ended.values.map { it.message })
        ended.keys.forEach(Publications::seen)
        load(false)
    }
    val reload: (String?) -> Unit = { text ->
        acting = null
        asked = null
        form.clear()
        message = withLines(message, listOf(text))
        load(false)
    }

    editing?.let { id ->
        AdEditorScreen(
            id.ifEmpty { null },
            onClose = { text -> editing = null; reload(text) },
            onReview = { draft -> editing = null; reload(null); asked = "${AdAction.SendToReview} $draft" },
            modifier = modifier,
        )
        return
    }
    val contract = votingOf
    val address = me
    if (contract != null && address != null) {
        val back: () -> Unit = { votingOf = null; load(false) }
        BackHandler(onBack = back)
        OracleVotingScreen(contract, address, onClose = back, modifier = modifier)
        return
    }
    BackHandler(onBack = onClose)
    ScreenFrame(
        t(R.string.ads_my_ads), onClose, modifier,
        actions = { TextButton(onClick = { message = null; editing = "" }) { Text(t(R.string.ads_new_button), maxLines = 1) } },
    ) {
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        val current = read
        when {
            current == null -> BusyLine()
            current.isFailure -> {
                ErrorNote(t(R.string.ads_node_no_answer, current.exceptionOrNull()?.message.toString())) { read = null; load(false) }
            }
            else -> {
                val (readFor, ads) = current.getOrThrow()
                Text(if (updating) t(R.string.social_scan_loading) else t(R.string.ads_balance, idna(ads.balance.toPlainString())), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ads.profileError?.let {
                    Text(t(R.string.ads_profile_unreadable, it), color = MaterialTheme.colorScheme.error)
                }
                PullRefresh(refreshing, { message = null; load(true) }, list, Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ads.ads, key = { it.key }) { ad ->
                            AdCard(ad, sending = Publications.of(ad.key)?.takeIf { it.outcome == null }?.status, can = { !updating && (it !in ONE_BY_ONE || !AdSends.running) }) { action ->
                                message = null
                                when (action) {
                                    AdAction.Edit -> editing = ad.draft?.id
                                    AdAction.SeeVoting -> votingOf = ad.contract
                                    AdAction.CopyAsDraft -> scope.launch {
                                        editing = withContext(Dispatchers.IO) { runCatching { copyAsDraft(context, ad) }.getOrNull() }
                                    }
                                    else -> {
                                        form.clear()
                                        acting = Acting(action, ad, readFor)
                                        asked = asking(action, ad).takeIf { action in REOPENED }
                                    }
                                }
                            }
                        }
                        // Nothing is missing from the list only when the profile was read.
                        if (ads.ads.isEmpty() && ads.profileError == null) item { NoAdsCard { message = null; editing = "" } }
                    }
                }
            }
        }
    }

    val open = acting ?: return
    val ad = open.ad
    val close = { acting = null; asked = null; form.clear() }
    when (open.action) {
        AdAction.Preview -> AdPreviewDialog(ad, close)
        AdAction.Delete -> DeleteDialog(ad, onClose = close) { reload(t(R.string.ads_deleted, ad.title)) }
        AdAction.SendToReview -> ReviewDialog(ad, open.address, form, onClose = close)
        AdAction.StartReview -> StartReviewDialog(ad, open.address, onClose = close)
        AdAction.Show -> ShowAdDialog(ad, open.address, balance, form, onClose = close)
        AdAction.BurnMore -> BurnMoreDialog(ad, open.address, balance, form, onClose = close)
        AdAction.RemoveFromProfile -> RemoveFromProfileDialog(ad, open.address, onClose = close)
        else -> close()
    }
}

/** The dialog open on the list: [action] for [ad], planned and sent from [address], the account the list was read for. */
private class Acting(val action: AdAction, val ad: MyAd, val address: String)

/** The dialogs a rotation opens again. */
private val REOPENED = setOf(AdAction.SendToReview, AdAction.Show, AdAction.BurnMore)

private fun asking(action: AdAction, ad: MyAd) = "$action ${ad.key}"

/** What [AdSends] sends: one at a time, whichever ad it is for. */
private val ONE_BY_ONE = setOf(AdAction.StartReview, AdAction.Show, AdAction.BurnMore, AdAction.RemoveFromProfile)

/** A new draft with the texts and pictures of [ad] ("Edit as a new draft"); returns its id. */
private fun copyAsDraft(context: Context, ad: MyAd): String {
    val store = adStore(context)
    val from = ad.draft ?: AdDraft(id = "", title = ad.title, desc = ad.desc)
    val copy = AdDraft(AdDraftStore.newId(), from.title, from.desc, from.url, System.currentTimeMillis())
    val id = ad.draft?.id
    store.save(copy, id?.let { store.thumb(it) } ?: ad.thumb, id?.let { store.media(it) })
    return copy.id
}

/** An ad in the list: thumbnail, title, line, where it is on its way ([AdSteps]) and what that means, its audience once shown; its next step and the ⋮ menu. [sending]: the step of what is being sent for it, which leaves only its preview; [can]: what may start now. */
@Composable
private fun AdCard(ad: MyAd, sending: String?, can: (AdAction) -> Boolean, onAction: (AdAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    AppCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AdImage(ad.thumb, maxSide = 160, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(ad.title.ifBlank { t(R.string.ads_untitled) }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (ad.desc.isNotBlank()) {
                        Text(ad.desc, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            AdSteps(ad.stage.kind)
            Column {
                // A draft is all said by its step's name.
                if (sending != null || ad.stage.kind != AdStageKind.Draft || wideFonts()) Text(
                    sending ?: ad.stage.text, style = MaterialTheme.typography.bodyMedium,
                    color = if (ad.stage.kind == AdStageKind.Rejected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                ad.entry?.let { entry ->
                    entryTarget(entry)?.let { QuietText(t(R.string.ads_audience_line, audienceText(it)), style = MaterialTheme.typography.bodySmall) }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                if (sending != null) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    TextButton(onClick = { onAction(AdAction.Preview) }) { Text(t(R.string.ads_preview)) }
                    return@Row
                }
                val (label, main) = mainAction(ad.stage.kind)
                // The menu keeps its room beside a long label.
                Box(Modifier.weight(1f, fill = false)) { Pill(label, enabled = can(main)) { onAction(main) } }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = t(R.string.common_more), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        menuActions(ad.stage.kind, ad.draft != null, ad.contract.isNotEmpty()).forEach { (text, action) ->
                            DropdownMenuItem(text = { Text(text) }, enabled = can(action), onClick = { menu = false; onAction(action) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteDialog(ad: MyAd, onClose: () -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    AppDialog(
        onDismissRequest = onClose,
        title = { Text(t(R.string.ads_delete_title)) },
        text = { Text(t(R.string.ads_delete_confirm, ad.title.ifBlank { t(R.string.ads_untitled) })) },
        confirmButton = {
            TextButton(onClick = {
                ad.draft?.let { adStore(context).delete(it.id) }
                onDeleted()
            }, colors = dangerText()) { Text(t(R.string.common_delete)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(t(R.string.common_cancel)) } },
    )
}
