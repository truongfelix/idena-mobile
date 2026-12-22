package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal

/*
 * The invitations to send, on their page behind Identity ([Invitations.kt] has the rules): send, the invitations sent with their
 * status and code, cancel, spoil a public code. Receiving one: [InvitationReceive.kt]; the dialogs:
 * [InvitationDialogs.kt].
 */

/** KillInviteeTx: the inviter takes back an invitee. */
const val KILL_INVITEE_TX = 0xA

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/**
 * The invitations this phone sent (files/invites.json, in the app's private storage: the codes are keys).
 * Only those of the current epoch are kept.
 */
object InviteStore {
    private fun file(context: Context) = File(context.filesDir, "invites.json")

    @Synchronized
    fun load(context: Context, epoch: Int): List<SentInvite> =
        runCatching { parseSentInvites(file(context).readText(), epoch) }.getOrDefault(emptyList())

    /** Adds [invite], dropping the invitations of other epochs; written to a new file, then renamed. */
    @Synchronized
    fun add(context: Context, invite: SentInvite) {
        val invites = withInvite(load(context, invite.epoch), invite)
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
    /** Whether the Invitations page is shown: a question is asked there only. */
    internal var pageShown = false
    internal var dialog by mutableStateOf<InviteDialog?>(null)
    var code by mutableStateOf("")
}

/**
 * The Invitations page: invites left, "Invite someone", the invitations sent this epoch (from this phone,
 * then from another app) with their status, the code to give (copy or QR) and Cancel, and "Spoil a public
 * code".
 */
@Composable
fun InvitationsSection(status: NodeStatus, people: Map<String, Person>, actions: InviteActionState, scope: CoroutineScope, onChanged: () -> Unit) {
    val context = LocalContext.current
    val lock = rememberPhoneLock()
    var rows by remember { mutableStateOf<List<InviteRow>>(emptyList()) }
    var reads by remember { mutableIntStateOf(0) }
    // A question left with the page is not asked again; the code to give stays until it is closed.
    DisposableEffect(actions) {
        actions.pageShown = true
        onDispose {
            actions.pageShown = false
            if (actions.dialog !is InviteDialog.Code) actions.dialog = null
        }
    }
    // Read again at each block: the receivers' states change with the blocks. Only the identity's own
    // invitations: those of another key imported before stay in the file.
    LaunchedEffect(status.address, status.epoch, status.invitees, status.currentBlock, reads) {
        rows = withContext(Dispatchers.IO) {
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
            val addresses = (sent.map { byTx[it.txHash]?.address ?: it.receiver } + status.invitees.map { it.address }).distinct()
            val states = addresses.mapNotNull { address -> runCatching { address to node.identityState(address) }.getOrNull() }.toMap()
            val mined = sent.filter { it.txHash !in byTx && runCatching { node.isMined(it.txHash) }.getOrDefault(false) }
                .map { it.txHash }.toSet()
            inviteRows(sent, status.invitees, states, mined)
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
                reads++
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
            reads++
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

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(tp(R.plurals.wallet_invite_left, status.invites, status.invites), style = MaterialTheme.typography.titleMedium)
        when {
            canSendInvite(status.invites, status.period) ->
                Button(onClick = { actions.message = null; actions.dialog = InviteDialog.New }, enabled = actions.busy == null) { Text(t(R.string.wallet_invite_someone)) }
            status.invites == 0 -> Text(
                t(R.string.wallet_invite_none_to_send),
                style = MaterialTheme.typography.bodySmall,
            )
            else -> Text(t(R.string.wallet_invite_outside), style = MaterialTheme.typography.bodySmall)
        }
        actions.busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        actions.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        rows.forEach { row ->
            key(row.sent?.txHash ?: row.address) {
                HorizontalDivider()
                InviteRowView(row, people, canCancel = actions.busy == null && canCancelInvite(row.state, status.period), onCancel = { askCancel(row) })
            }
        }
        TextButton(onClick = { actions.message = null; actions.dialog = InviteDialog.Spoil }, enabled = actions.busy == null) { Text(t(R.string.wallet_invite_spoil_title)) }
    }

    when (val current = actions.dialog) {
        InviteDialog.New -> NewInviteDialog(status, people, onDismiss = { actions.dialog = null }, onSend = ::send)
        is InviteDialog.Code -> CodeDialog(current.invite, current.saved) { actions.dialog = null }
        is InviteDialog.Cancel -> AlertDialog(
            onDismissRequest = { actions.dialog = null },
            title = { Text(t(R.string.wallet_invite_cancel_title)) },
            text = {
                Text(
                    t(
                        if (current.row.state == "Candidate") R.string.wallet_invite_cancel_text_candidate else R.string.wallet_invite_cancel_text,
                        inviteName(current.row, people),
                        idna(current.fee.toPlainString()),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { lock.ask(walletLock(KILL_INVITEE_TX)) { if (actions.dialog === current) cancel(current.row) } }) { Text(t(R.string.wallet_invite_cancel_it)) }
            },
            dismissButton = { TextButton(onClick = { actions.dialog = null }) { Text(t(R.string.wallet_invite_keep_it)) } },
        )
        InviteDialog.Spoil -> SpoilDialog(onDismiss = { actions.dialog = null }, onSpoil = ::spoil)
        null -> {}
    }
}

/** The name of an invitation: its private label, a contact's name, or "Invitation". */
private fun inviteName(row: InviteRow, people: Map<String, Person>): String =
    row.sent?.name?.takeIf { it.isNotEmpty() } ?: people[row.address]?.name?.takeIf { it.isNotEmpty() } ?: t(R.string.wallet_invite_invitation)

@Composable
private fun InviteRowView(row: InviteRow, people: Map<String, Person>, canCancel: Boolean, onCancel: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var showQr by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val code = row.sent?.code?.takeIf { row.state == "Invite" || row.pending }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(inviteName(row, people), fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (canCancel) TextButton(onClick = onCancel) { Text(t(R.string.common_cancel)) }
        }
        if (code != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t(R.string.wallet_invite_code_short, code.take(4), code.takeLast(4)), fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                TextButton(onClick = { clipboard.setText(AnnotatedString(code)); copied = true }) { Text(t(if (copied) R.string.wallet_copied else R.string.wallet_copy)) }
                TextButton(onClick = { showQr = true }) { Text("QR") }
            }
        } else {
            Text(shortAddress(row.address), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            if (row.sent == null) t(R.string.wallet_invite_from_other_app, inviteStatus(row)) else inviteStatus(row),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (showQr && code != null) {
        AlertDialog(
            onDismissRequest = { showQr = false },
            title = { Text(t(R.string.wallet_invite_code)) },
            text = { CodeView(code) },
            confirmButton = { TextButton(onClick = { showQr = false }) { Text(t(R.string.common_close)) } },
        )
    }
}
