package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
 * Contacts, a tab of Social: the people invited to Idena ([Invitations.kt] has the rules). Send an invitation, those sent with
 * their status and code, the person's profile, messages and private name, cancel, spoil a public code. Receiving one: [InvitationReceive.kt]; the dialogs:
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

    /** Whether Contacts is shown: a question is asked there only. */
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
 * all of Social ([SocialModel.moveInviteNames]); while Contacts is [watched], again at each block: the receivers' states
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
 * The Contacts tab: invites left, "Invite someone", then the people invited: this epoch's (from this phone, then from another
 * app) with their status and the code to give (copy or QR), and those who joined before; and "Spoil a public code".
 * [shown]: no page of the app is over it.
 */
@Composable
fun ContactsView(
    status: NodeStatus,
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
    var renaming by remember { mutableStateOf<InviteRow?>(null) }
    // A question left with the tab is not asked again; the code to give stays until it is closed.
    DisposableEffect(actions, shown) {
        actions.pageShown = shown
        onDispose {
            actions.pageShown = false
            if (actions.dialog !is InviteDialog.Code) actions.dialog = null
        }
    }

    fun rename(row: InviteRow, name: String) {
        val account = row.account ?: row.address.takeIf { people[it]?.name?.isNotEmpty() == true }
        val invite = row.sent?.txHash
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
    val canSend = actions.busy == null && !status.syncing
    val rows = actions.rows
    LazyColumn(modifier, social.contactsState, contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tp(R.plurals.wallet_invite_left, status.invites, status.invites), style = MaterialTheme.typography.titleMedium)
                when {
                    canSendInvite(status.invites, status.period) -> {
                        Button(onClick = { actions.message = null; actions.dialog = InviteDialog.New }, enabled = canSend) { Text(t(R.string.wallet_invite_someone)) }
                        if (status.syncing) QuietText(t(R.string.contact_after_sync), style = MaterialTheme.typography.bodySmall)
                    }
                    status.invites == 0 -> QuietText(t(R.string.wallet_invite_none_to_send), style = MaterialTheme.typography.bodySmall)
                    else -> QuietText(t(R.string.wallet_invite_outside), style = MaterialTheme.typography.bodySmall)
                }
                actions.busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                actions.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (rows == null) item { BusyLine() } else if (rows.isEmpty()) item { EmptyNote(t(R.string.contact_none)) }
        items(rows.orEmpty(), key = { it.sent?.txHash ?: it.address }) { row ->
            HorizontalDivider()
            ContactRow(
                row, contactName(row, people, social.names),
                canCancel = canSend && !row.past && canCancelInvite(row.state, status.period),
                onCancel = { askCancel(row) },
                onProfile = social::openProfile,
                onRename = { renaming = row },
            )
        }
        item {
            HorizontalDivider()
            LinkButton(t(R.string.wallet_invite_spoil_title), enabled = canSend) { actions.message = null; actions.dialog = InviteDialog.Spoil }
        }
    }
    if (!shown) return

    renaming?.let { row ->
        NameDialog(Person(row.address, givenName(row, people)), onDismiss = { renaming = null }) { name ->
            renaming = null
            rename(row, name)
        }
    }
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

/** One contact: who, where the invitation is, and what can be done; a tap opens the profile of one who joined. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContactRow(row: InviteRow, name: String, canCancel: Boolean, onCancel: () -> Unit, onProfile: (String) -> Unit, onRename: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val chat = LocalOpenChat.current
    var showQr by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val code = row.sent?.code?.takeIf { row.state == "Invite" || row.pending }
    val account = row.account
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().then(if (account != null) Modifier.clickable { onProfile(account) } else Modifier).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
            if (account != null) {
                TextButton(onClick = { onProfile(account) }) { Text(t(R.string.profile_title)) }
                if (chat != null) TextButton(onClick = { chat.open(account) }) { Text(t(R.string.socialb_message_button)) }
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
