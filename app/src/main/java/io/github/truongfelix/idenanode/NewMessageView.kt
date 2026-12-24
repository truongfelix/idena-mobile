package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.math.BigDecimal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * New message, opened from Messages: whom to write to, a new group, the account's message code, and the invitations to Idena
 * ([Invitations.kt] has the rules): send one, those waiting with their status and code, cancel, spoil a public code. Receiving one: [InvitationReceive.kt]; the dialogs:
 * [InvitationDialogs.kt].
 */

/** KillInviteeTx: the inviter takes back an invitee. */
const val KILL_INVITEE_TX = 0xA

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/**
 * The invitations this phone sent (files/invites.json, in the app's private storage: the codes are keys).
 * Those of the current epoch are kept, and the older ones someone took ([parseSentInvites]).
 */
object InviteStore {
    private fun file(context: Context) = File(context.filesDir, "invites.json")

    @Synchronized
    fun load(context: Context, epoch: Int): List<SentInvite> =
        runCatching { parseSentInvites(file(context).readText(), epoch) }.getOrDefault(emptyList())

    /** Adds [invite], dropping the invitations of other epochs; written to a new file, then renamed. */
    @Synchronized
    fun add(context: Context, invite: SentInvite) {
        write(context, withInvite(load(context, invite.epoch), invite))
    }

    /** Puts [change] of each invitation in its place. */
    @Synchronized
    fun update(context: Context, change: (SentInvite) -> SentInvite) {
        val invites = runCatching { parseAllInvites(file(context).readText()) }.getOrDefault(emptyList())
        val next = invites.map(change)
        if (next != invites) write(context, next)
    }

    /** Names the invitations of the transactions [txHashes]; "" takes the name away. */
    fun rename(context: Context, txHashes: Set<String>, name: String) = update(context) { if (it.txHash in txHashes) it.copy(name = name) else it }

    private fun write(context: Context, invites: List<SentInvite>) {
        val target = file(context)
        val temp = File(target.parentFile, "invites.json.new")
        temp.writeText(sentInvitesJson(invites))
        check(temp.renameTo(target)) { "cannot save the invitation" }
    }
}

/** What the section asks the validator to confirm or shows after a send. */
internal sealed interface InviteDialog {
    data object New : InviteDialog
    data class Code(val invite: SentInvite, val saved: Boolean) : InviteDialog
    data class Cancel(val row: InviteRow, val fee: BigDecimal) : InviteDialog
    data object Spoil : InviteDialog
}

/**
 * What is under way with the account's invitations, sent or received, kept while their page is not shown: what is done now
 * ([busy]), the outcome, the dialog (the code of an invitation just sent, which may exist nowhere else), and the code
 * typed to activate.
 */
class InviteActionState {
    var busy by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)

    /** The invitations as last read ([InviteReads]); null before. */
    var rows by mutableStateOf<List<InviteRow>?>(null)

    /** Raised to read them again. */
    var reads by mutableIntStateOf(0)

    /** Whether the New message page is shown: a question is asked there only. */
    internal var pageShown = false
    internal var dialog by mutableStateOf<InviteDialog?>(null)
    var code by mutableStateOf("")
}

/** The invitations of [status]'s identity with what the node says of them; the accounts of those accepted are kept. */
private fun readInvites(context: Context, status: NodeStatus): List<InviteRow> {
    val node = rpc(context)
    // Those said uncertain, once the node has them: used up, they must show.
    runCatching {
        node.foundInvites(status.address) { tx, epoch ->
            if (epoch != status.epoch) return@foundInvites
            InviteStore.add(
                context,
                SentInvite("", tx.receiver, null, tx.hash, epoch, System.currentTimeMillis(), status.address.lowercase(), tx.codeLost),
            )
        }
    }
    val sent = InviteStore.load(context, status.epoch).filter { it.sentBy(status.address) }
    val byTx = status.invitees.associateBy { it.txHash }
    val addresses = (sent.map { it.account ?: byTx[it.txHash]?.address ?: it.receiver } + status.invitees.map { it.address }).distinct()
    val states = addresses.mapNotNull { address -> runCatching { address to node.identityState(address) }.getOrNull() }.toMap()
    val mined = sent.filter { it.epoch == status.epoch && it.txHash !in byTx && runCatching { node.isMined(it.txHash) }.getOrDefault(false) }
        .map { it.txHash }.toSet()
    val rows = inviteRows(sent, status.invitees, states, mined, status.epoch)
    val accounts = rows.mapNotNull { row -> row.sent?.takeIf { it.account == null }?.let { invite -> row.account?.let { invite.txHash to it } } }.toMap()
    if (accounts.isNotEmpty()) runCatching { InviteStore.update(context) { it.copy(account = it.account ?: accounts[it.txHash]) } }
    return rows
}

/**
 * Reads the identity's invitations when the app starts and when its invitees change, so that the names given to them show in
 * all of Social ([SocialModel.moveInviteNames]); while the New message page is [watched], again at each block: the receivers' states
 * change with the blocks. Only the identity's own invitations: those of another key imported before stay in the file.
 */
@Composable
fun InviteReads(status: NodeStatus, social: SocialModel, actions: InviteActionState, watched: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(status.address, status.epoch, status.invitees, actions.reads, if (watched) status.currentBlock else null) {
        actions.rows = social.moveInviteNames(withContext(Dispatchers.IO) { readInvites(context, status) })
    }
}

/**
 * The people to write to besides a search's: those of the invitations [rows] who joined, and those of [people] named, followed
 * or accepted; without [me] and the accounts blocked, by [names], those without one last.
 */
fun peopleToWrite(rows: List<InviteRow>, people: Map<String, Person>, me: String, names: Map<String, String>): List<String> =
    (rows.mapNotNull { it.account } + people.values.filter { it.name.isNotEmpty() || it.following || it.message }.map { it.address })
        .distinct().filter { it != me && people[it]?.blocked != true }
        .sortedWith(compareBy<String> { it !in names }.thenBy(String.CASE_INSENSITIVE_ORDER) { names[it]?.removePrefix("@") ?: it })

/**
 * The New message page: the search (a name, an address, a message code), then a new group, "Invite someone" and the account's
 * message code, the invitations waiting with the code to give, and the people to write to; a tap on one opens the
 * conversation. [status]: null before the node is synced, no invitation then. [shown]: no page of the app is over it.
 */
@Composable
fun NewMessageView(
    status: NodeStatus?,
    social: SocialModel,
    actions: InviteActionState,
    scope: CoroutineScope,
    shown: Boolean,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lock = rememberPhoneLock()
    val people = social.people
    // The person or the invitation to rename.
    var renaming by remember { mutableStateOf<Pair<Person, InviteRow?>?>(null) }
    var ownCode by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    // A question left with the tab is not asked again; the code to give stays until it is closed.
    DisposableEffect(actions, shown) {
        actions.pageShown = shown
        onDispose {
            actions.pageShown = false
            if (actions.dialog !is InviteDialog.Code) actions.dialog = null
        }
    }

    fun rename(person: Person, row: InviteRow?, name: String) {
        val account = if (row == null) person.address else row.account ?: row.address.takeIf { people[it]?.name?.isNotEmpty() == true }
        val invite = row?.sent?.txHash
        if (account != null) social.setPerson(social.person(account).copy(name = name))
        if (invite == null) return
        // An account's name is Social's alone.
        val kept = if (account != null) "" else name
        actions.rows = actions.rows?.map { if (it.sent?.txHash == invite) it.copy(sent = it.sent.copy(name = kept)) else it }
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { InviteStore.rename(context, setOf(invite), kept) } }
            // A read begun before has the old name.
            actions.reads++
        }
    }

    fun send(name: String, to: String?) {
        if (status == null) return
        actions.dialog = null
        actions.busy = t(R.string.wallet_invite_sending)
        actions.message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val tx = rpc(context).sendInvite(to)
                    val invite = SentInvite(
                        cleanName(name), tx.receiver, tx.code, tx.hash, status.epoch, System.currentTimeMillis(), status.address.lowercase(), tx.codeLost,
                    )
                    // The code exists nowhere else: kept before it is shown, and shown even if it could not be kept.
                    invite to runCatching { InviteStore.add(context, invite) }.isSuccess
                }
            }
            actions.busy = null
            result.onSuccess { (invite, saved) ->
                if (invite.code != null) actions.dialog = InviteDialog.Code(invite, saved)
                else actions.message = if (invite.codeLost) t(R.string.wallet_invite_code_lost) else t(R.string.wallet_invite_sent_to, shortAddress(invite.receiver))
                actions.reads++
                onChanged()
            }.onFailure { e -> actions.message = inviteFailureText(e, withCode = to == null) }
        }
    }

    fun askCancel(row: InviteRow) {
        if (status == null) return
        actions.message = null
        actions.busy = t(R.string.wallet_invite_asking_fee)
        scope.launch {
            val fee = withContext(Dispatchers.IO) {
                runCatching { rpc(context).estimateTx(KILL_INVITEE_TX, status.address, row.address, BigDecimal.ZERO) }
            }
            actions.busy = null
            fee.onSuccess { if (actions.pageShown) actions.dialog = InviteDialog.Cancel(row, it) }.onFailure { e -> actions.message = sendFailureText(e) { t(R.string.wallet_invite_cancel_refused, it) } }
        }
    }

    fun cancel(row: InviteRow) {
        if (status == null) return
        actions.dialog = null
        actions.busy = t(R.string.wallet_invite_cancelling)
        scope.launch {
            val hash = withContext(Dispatchers.IO) {
                runCatching { rpc(context).sendTx(KILL_INVITEE_TX, status.address, row.address, BigDecimal.ZERO) }
            }.getOrElse {
                actions.busy = null
                actions.message = sendFailureText(it) { reason -> t(R.string.wallet_node_refused, reason) }
                return@launch
            }
            actions.busy = t(R.string.wallet_invite_cancelled_waiting)
            val mined = waitUntilMined(context, hash)
            actions.busy = null
            actions.message = if (mined) t(R.string.wallet_invite_cancelled) else t(R.string.wallet_invite_not_cancelled, NOT_SENT)
            actions.reads++
            onChanged()
        }
    }

    fun spoil(code: String) {
        actions.dialog = null
        actions.busy = t(R.string.wallet_invite_spoiling)
        actions.message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { rpc(context).spoilInvite(code) } }
            actions.busy = null
            actions.message = result.fold(
                { t(R.string.wallet_invite_spoiled, it.take(10)) },
                { e -> sendFailureText(e) { t(R.string.wallet_node_refused, it) } },
            )
        }
    }

    // Nothing is sent while the node syncs.
    val canSend = actions.busy == null && status != null && !status.syncing
    val rows = actions.rows.orEmpty()
    val byAccount = rows.filter { it.account != null }.associateBy { it.account }
    val names = social.names
    val me = social.myAddress.orEmpty()
    fun canCancel(row: InviteRow) = canSend && !row.past && canCancelInvite(row.state, status?.period.orEmpty())

    /** Why no invitation can be sent now; null when one can. */
    fun inviteWait(): String? = when {
        status == null || status.syncing -> t(R.string.contact_after_sync)
        canSendInvite(status.invites, status.period) -> null
        status.invites == 0 -> t(R.string.wallet_invite_none_to_send)
        else -> t(R.string.wallet_invite_outside)
    }

    val searching = query.isNotBlank()
    // A name typed is also looked up in the profiles contract, and a message code pasted gives its account.
    val coded = rememberMessageCodeAddress(social, query)
    val holder = rememberNameHolder(query)
    val shownPeople = if (searching) chatCandidates(query, people, social.conversations, me, names, coded ?: holder) else peopleToWrite(rows, people, me, names)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RoundSearchField(query, { query = it }, t(R.string.chat_new_search))
        LazyColumn(Modifier.weight(1f), social.pageState(SocialPage.NewMessage).list, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (!searching) {
                item(key = "head") {
                    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PageLinks(
                            listOf(
                                { PageLink(AppIcons.People, t(R.string.group_new)) { social.open(SocialPage.GroupEdit()) } },
                                {
                                    PageLink(AppIcons.Invite, t(R.string.wallet_invite_someone), status?.let { tp(R.plurals.wallet_invite_left, it.invites, it.invites) }) {
                                        if (actions.busy == null) {
                                            actions.message = inviteWait()
                                            if (actions.message == null) actions.dialog = InviteDialog.New
                                        }
                                    }
                                },
                                { PageLink(AppIcons.Link, t(R.string.msgcode_mine)) { ownCode = true } },
                            ),
                        )
                        actions.busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        actions.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                val waiting = rows.filter { it.account == null }
                if (waiting.isNotEmpty()) {
                    item(key = "invitations") { SectionTitle(t(R.string.chat_new_invitations), Modifier.padding(top = 8.dp)) }
                    items(waiting, key = { "invite:" + (it.sent?.txHash ?: it.address) }) { row ->
                        InvitationRow(
                            row, contactName(row, people, names), canCancel = canCancel(row), onCancel = { askCancel(row) },
                            onRename = { renaming = Person(row.address, givenName(row, people)) to row },
                        )
                        HorizontalDivider()
                    }
                }
                item(key = "people") { SectionTitle(t(R.string.chat_new_people), Modifier.padding(top = 16.dp)) }
            }
            if (shownPeople.isEmpty()) item(key = "none") { EmptyNote(t(if (searching) R.string.socialb_no_one_by_name else R.string.contact_none)) }
            items(shownPeople, key = { "person:$it" }) { address ->
                val row = byAccount[address]
                ContactRow(
                    address, names[address], row?.let(::inviteStatus).orEmpty(),
                    onOpen = { social.openChat(listOf(address)) },
                    onProfile = { social.openProfile(address) },
                    onRename = { renaming = social.person(address) to row },
                    onCancel = row?.takeIf(::canCancel)?.let { { askCancel(it) } },
                )
            }
            if (!searching && status != null) item(key = "spoil") {
                HorizontalDivider(Modifier.padding(top = 8.dp))
                LinkButton(t(R.string.wallet_invite_spoil_title), enabled = canSend) { actions.message = null; actions.dialog = InviteDialog.Spoil }
            }
        }
    }
    if (!shown) return

    if (ownCode) OwnMessageCodeDialog(onDismiss = { ownCode = false })
    renaming?.let { (person, row) ->
        NameDialog(person, onDismiss = { renaming = null }) { name ->
            renaming = null
            rename(person, row, name)
        }
    }
    if (status == null) return
    when (val current = actions.dialog) {
        InviteDialog.New -> NewInviteDialog(status, people, onDismiss = { actions.dialog = null }, onSend = ::send)
        is InviteDialog.Code -> CodeDialog(current.invite, current.saved) { actions.dialog = null }
        is InviteDialog.Cancel -> AppDialog(
            onDismissRequest = { actions.dialog = null },
            title = { Text(t(R.string.wallet_invite_cancel_title)) },
            text = {
                Text(
                    t(
                        if (current.row.state == "Candidate") R.string.wallet_invite_cancel_text_candidate else R.string.wallet_invite_cancel_text,
                        contactName(current.row, people, social.names),
                        idna(current.fee.toPlainString()),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { lock.ask(walletLock(KILL_INVITEE_TX)) { if (actions.dialog === current) cancel(current.row) } }, colors = dangerText()) { Text(t(R.string.wallet_invite_cancel_it)) }
            },
            dismissButton = { TextButton(onClick = { actions.dialog = null }) { Text(t(R.string.wallet_invite_keep_it)) } },
        )
        InviteDialog.Spoil -> SpoilDialog(onDismiss = { actions.dialog = null }, onSpoil = ::spoil)
        null -> {}
    }
}

/** How a contact shows: the private name ([givenName]), else the name its account claimed ([names]), else "Invitation". */
private fun contactName(row: InviteRow, people: Map<String, Person>, names: Map<String, String>): String =
    givenName(row, people).ifEmpty { row.account?.let { names[it] } ?: t(R.string.wallet_invite_invitation) }

/** A person to write to: a tap opens the conversation; the menu has the rest. [note]: where their invitation is. */
@Composable
private fun ContactRow(address: String, name: String?, note: String, onOpen: () -> Unit, onProfile: () -> Unit, onRename: () -> Unit, onCancel: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PersonAvatar(address, 44.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            if (name != null) Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            QuietText(shortAddress(address), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            if (note.isNotEmpty()) QuietText(note, style = MaterialTheme.typography.bodySmall)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = t(R.string.common_more), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(t(R.string.profile_title)) }, onClick = { menu = false; onProfile() })
                DropdownMenuItem(text = { Text(t(R.string.socialb_rename_short)) }, onClick = { menu = false; onRename() })
                if (onCancel != null) DropdownMenuItem(
                    text = { Text(t(R.string.wallet_invite_cancel_title), color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onCancel() },
                )
            }
        }
    }
}

/** An invitation nobody took yet: for whom, where it is, the code to give, and what can be done. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InvitationRow(row: InviteRow, name: String, canCancel: Boolean, onCancel: () -> Unit, onRename: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var showQr by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val code = row.sent?.code?.takeIf { row.state == "Invite" || row.pending }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            PersonAvatar(row.address, 40.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (code != null) Text(t(R.string.wallet_invite_code_short, code.take(4), code.takeLast(4)), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                else Text(shortAddress(row.address), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                val status = inviteStatus(row)
                if (status.isNotEmpty()) QuietText(if (row.sent == null) t(R.string.wallet_invite_from_other_app, status) else status, style = MaterialTheme.typography.bodySmall)
            }
        }
        FlowRow {
            if (code != null) {
                TextButton(onClick = { clipboard.setText(AnnotatedString(code)); copied = true }) { Text(t(if (copied) R.string.wallet_copied else R.string.wallet_copy)) }
                TextButton(onClick = { showQr = true }) { Text("QR") }
            }
            TextButton(onClick = onRename) { Text(t(R.string.socialb_rename_short)) }
            if (canCancel) TextButton(onClick = onCancel, colors = dangerText()) { Text(t(R.string.wallet_invite_cancel_title)) }
        }
    }
    if (showQr && code != null) {
        AppDialog(
            onDismissRequest = { showQr = false },
            title = { Text(t(R.string.wallet_invite_code)) },
            text = { CodeView(code) },
            confirmButton = { TextButton(onClick = { showQr = false }) { Text(t(R.string.common_close)) } },
        )
    }
}
