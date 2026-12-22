package io.github.truongfelix.idenanode

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/** A transfer (with its comment's [payload], if any) or a stake replenishment waiting for the user's confirmation, with the node's fee. */
private data class PendingTx(
    val type: Int, val to: String, val amount: BigDecimal, val title: String, val summary: String,
    val payload: String? = null, val fee: BigDecimal = BigDecimal.ZERO,
)

private enum class WalletDialog { Send, Receive, Stake }

/** The wallet's transaction under way, kept while its page is not shown: the one waiting for its block, the outcome, and how many are done. */
class WalletActionState {
    var pendingTx by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var done by mutableIntStateOf(0)
}

/** The Wallet page: the balance and what moves it, the stake, and the last transactions; a line instead while the node does not have the account. */
@Composable
fun WalletPage(model: NodeModel, social: SocialModel, keep: PageKeep, setSync: (Boolean) -> Unit) {
    val state = model.state
    val ready = state.status?.takeUnless { it.accountPending }
    if (ready == null) {
        PageCard {
            Text(t(R.string.wallet_balance), style = MaterialTheme.typography.titleMedium)
            Text(t(if (state.hasKey) R.string.wallet_after_sync else R.string.title_no_account), style = MaterialTheme.typography.bodyMedium)
            if (state.hasKey && !state.syncEnabled) Button(onClick = { setSync(true) }) { Text(t(R.string.guide_turn_on)) }
        }
        return
    }
    val wallet = keep.wallet(ready.address)
    key(ready.address) {
        WalletCards(ready, social.people, social.names, keep.network, wallet, keep.scope) { model.refresh() }
        LastTransactions(ready, wallet.done)
    }
}

/**
 * The wallet of the node's identity: Receive (the address and its QR code), Send and Add stake. The node
 * estimates each transaction's fee, the user confirms, the node signs and sends, and [wallet] follows it in
 * [scope] until it is in a block, whatever page is shown then. Sending and staking wait while the node syncs or a
 * validation runs (the node refuses a stake replenishment from the flip lottery on).
 */
@Composable
private fun WalletCards(
    status: NodeStatus,
    people: Map<String, Person>,
    names: Map<String, String>,
    network: NetworkRewards?,
    wallet: WalletActionState,
    scope: CoroutineScope,
    onChanged: suspend () -> Unit,
) {
    val context = LocalContext.current
    val lock = rememberPhoneLock()
    var dialog by remember { mutableStateOf<WalletDialog?>(null) }
    var confirm by remember { mutableStateOf<PendingTx?>(null) }
    val canTransact = status.period == "None" && !status.syncing && wallet.pendingTx == null && !wallet.busy

    fun prepare(tx: PendingTx) {
        wallet.busy = true
        wallet.message = null
        scope.launch {
            val fee = withContext(Dispatchers.IO) { runCatching { rpc(context).estimateTx(tx.type, status.address, tx.to, tx.amount, tx.payload) } }
            wallet.busy = false
            fee.onSuccess { confirm = tx.copy(fee = it) }.onFailure { wallet.message = t(R.string.wallet_node_refused, it.message.toString()) }
        }
    }

    fun send(tx: PendingTx) {
        wallet.busy = true
        scope.launch {
            val hash = withContext(Dispatchers.IO) { runCatching { rpc(context).sendTx(tx.type, status.address, tx.to, tx.amount, tx.payload) } }
                .getOrElse {
                    wallet.busy = false
                    wallet.message = t(R.string.wallet_node_refused, it.message.toString())
                    return@launch
                }
            wallet.busy = false
            wallet.pendingTx = hash
            val mined = waitUntilMined(context, hash)
            wallet.pendingTx = null
            wallet.message = if (mined) t(R.string.wallet_tx_done, tx.title) else t(R.string.wallet_tx_not_sent, tx.title, NOT_SENT)
            wallet.done++
            onChanged()
        }
    }

    val small = MaterialTheme.typography.bodySmall
    val main = MaterialTheme.colorScheme
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(main.primaryContainer, main.onPrimaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t(R.string.wallet_balance), style = MaterialTheme.typography.titleMedium)
            FitText(idna(status.balance), MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Medium))
            WalletActions(
                WalletAction(AppIcons.Send, t(R.string.common_send), canTransact) { dialog = WalletDialog.Send },
                WalletAction(AppIcons.Receive, t(R.string.wallet_receive), true) { dialog = WalletDialog.Receive },
                WalletAction(Icons.Filled.Add, t(R.string.wallet_add_stake), canTransact && canReceiveStake(status.identityState)) { dialog = WalletDialog.Stake },
            )
            wallet.pendingTx?.let { Text(t(R.string.wallet_tx_waiting, it.take(10)), style = small) }
            wallet.message?.let { Text(it, style = small) }
            when {
                status.period != "None" -> Text(t(R.string.wallet_wait_validation), style = small)
                status.syncing -> {
                    Text(t(R.string.wallet_wait_sync), style = small)
                    Text(t(R.string.profile_values_synced_block), style = small)
                }
            }
        }
    }
    PageCard {
        Text(t(R.string.wallet_stake), style = MaterialTheme.typography.titleMedium)
        FitText(idna(status.stake), MaterialTheme.typography.titleLarge)
        val stake = status.stake.toDoubleOrNull() ?: 0.0
        val locked = status.lockedStake.toDoubleOrNull() ?: 0.0
        if (locked > 0) PageLine(t(R.string.wallet_locked), idna(status.lockedStake))
        val miss = stakeProtection(status.identityState, status.age, stake, locked, Outcome.Miss)
        val fail = stakeProtection(status.identityState, status.age, stake, locked, Outcome.Fail)
        if (miss != null && fail != null) {
            PageLine(t(R.string.wallet_protection), t(R.string.wallet_protection_value, percent(miss), percent(fail)))
        }
        network?.let { apy(stake, it) }?.let {
            PageLine(t(R.string.wallet_apy), t(R.string.wallet_apy_value, percent(it.yearly)))
            Text(t(R.string.wallet_apy_note), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    when (dialog) {
        WalletDialog.Receive -> ReceiveDialog(status.address) { dialog = null }
        WalletDialog.Send -> SendDialog(status, people, names, onDismiss = { dialog = null }) { to, name, amount, comment ->
            dialog = null
            val shown = name?.let { "@$it ($to)" } ?: recipientText(to, names)
            var summary = t(R.string.wallet_send_summary, exactIdna(amount), shown)
            val bytes = commentBytes(comment)
            if (bytes != null) summary += "\n\n" + t(R.string.wallet_send_comment_line, comment.trim())
            prepare(PendingTx(SEND_TX, to, amount, t(R.string.common_send), summary, commentPayload(bytes)))
        }
        WalletDialog.Stake -> StakeDialog(status, onDismiss = { dialog = null }) { amount ->
            dialog = null
            prepare(
                PendingTx(
                    REPLENISH_STAKE_TX, status.address, amount, t(R.string.wallet_add_stake),
                    t(R.string.wallet_stake_summary, exactIdna(amount)),
                ),
            )
        }
        null -> {}
    }

    confirm?.let { tx ->
        val fee = tx.fee.setScale(4, RoundingMode.UP).stripTrailingZeros().toPlainString()
        val maxFee = (tx.fee * BigDecimal(2)).setScale(4, RoundingMode.UP).stripTrailingZeros().toPlainString()
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(tx.title) },
            text = { Text(t(R.string.wallet_confirm_fee, tx.summary, fee, maxFee)) },
            confirmButton = {
                TextButton(onClick = {
                    lock.ask(walletLock(tx.type)) {
                        if (confirm === tx) {
                            confirm = null
                            send(tx)
                        }
                    }
                }) { Text(t(R.string.common_send)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(t(R.string.common_cancel)) } },
        )
    }
}

private class WalletAction(val icon: ImageVector, val title: String, val enabled: Boolean, val onClick: () -> Unit)

/** The wallet's actions: round buttons side by side, their names under them; one row each with large fonts. */
@Composable
private fun WalletActions(vararg actions: WalletAction) {
    val under = largeFonts()
    val button = @Composable { action: WalletAction, modifier: Modifier ->
        val colors = MaterialTheme.colorScheme
        val shown = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = action.enabled, role = Role.Button, onClick = action.onClick)
            .alpha(if (action.enabled) 1f else 0.38f)
            .padding(vertical = 6.dp)
        val round = @Composable {
            Box(Modifier.size(48.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                Icon(action.icon, contentDescription = null, tint = colors.onPrimary)
            }
        }
        if (under) {
            Row(shown, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                round()
                Text(action.title, style = MaterialTheme.typography.labelLarge)
            }
        } else {
            Column(shown, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                round()
                Text(action.title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
    }
    if (under) Column(Modifier.fillMaxWidth()) { actions.forEach { button(it, Modifier.fillMaxWidth()) } }
    else Row(Modifier.fillMaxWidth()) { actions.forEach { button(it, Modifier.weight(1f)) } }
}

/** How many of the last transactions the page shows. */
private const val LAST_TRANSACTIONS = 3

/**
 * The account's last transactions, read from the node: again once [done], the wallet's own transactions, grows, or the
 * balance changes; those shown stay meanwhile. The rest is in the History.
 */
@Composable
private fun LastTransactions(status: NodeStatus, done: Int) {
    val context = LocalContext.current
    val address = status.address
    var txs by remember(address) { mutableStateOf<List<HistoryTx>?>(null) }
    var error by remember(address) { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    // While the node syncs, the balance may change at every block it catches up with.
    val coins = if (status.syncing) null else status.balance to status.stake
    LaunchedEffect(address, coins, done, tries) {
        withContext(Dispatchers.IO) { runCatching { readTransactions(context, address, null, LAST_TRANSACTIONS).first } }
            .onSuccess {
                txs = it.take(LAST_TRANSACTIONS)
                error = null
                if (it.any { tx -> tx.needsReceipt }) txs = withContext(Dispatchers.IO) { readReceipts(context, it) }.take(LAST_TRANSACTIONS)
            }
            .onFailure { error = it.message.toString() }
    }
    val shown = txs
    val names = rememberShownNames(shown.orEmpty().mapNotNull { it.counterParty(address) })
    PageCard {
        Text(t(R.string.wallet_last_transactions), style = MaterialTheme.typography.titleMedium)
        when {
            shown == null && error == null -> CircularProgressIndicator(Modifier.size(28.dp))
            shown != null && shown.isEmpty() -> Text(t(R.string.wallet_history_no_transactions), style = MaterialTheme.typography.bodyMedium)
            else -> shown?.forEach { TransactionLine(it, address, names) }
        }
        error?.let {
            Text(t(R.string.wallet_node_no_answer, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { error = null; tries++ }) { Text(t(R.string.common_try_again)) }
        }
        if (!shown.isNullOrEmpty()) {
            TextButton(onClick = { HistoryActivity.open(context, HistoryTab.Transactions) }, contentPadding = PaddingValues(0.dp)) { Text(t(R.string.wallet_all_transactions)) }
        }
    }
}

/** One of the last transactions: its direction, its kind, the other side and the day, and the amount. */
@Composable
private fun TransactionLine(tx: HistoryTx, address: String, names: Map<String, String>) {
    val signed = tx.signedAmount(address)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val sent = tx.from.equals(address, ignoreCase = true)
    val date = remember(tx.timestamp) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(tx.timestamp))
    }
    val other = tx.counterParty(address)?.takeUnless { it.equals(address, ignoreCase = true) }?.let { displayName(it, names) }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Icon(if (sent) AppIcons.Send else AppIcons.Receive, contentDescription = null, Modifier.size(20.dp), tint = muted)
        TextWithAction(
            Modifier.padding(start = 12.dp).weight(1f),
            action = {
                if (signed.signum() != 0) Text((if (signed.signum() > 0) "+" else "") + idna(signed.toPlainString()), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            },
        ) {
            Text(txTypeName(tx.type, tx.payload), style = MaterialTheme.typography.bodyLarge)
            val refused = if (tx.refused) t(R.string.wallet_history_refused_short) else null
            Text(listOfNotNull(refused, other, date).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

/** The identity's address as text and as a QR code, with a copy button. */
@Composable
private fun ReceiveDialog(address: String, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val qr = remember(address) { qrCode(address) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t(R.string.wallet_receive_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Dark modules on white whatever the theme, so that any scanner reads it.
                Image(bitmap = qr, contentDescription = t(R.string.wallet_address_qr), modifier = Modifier.size(220.dp), filterQuality = FilterQuality.None)
                SelectionContainer {
                    Text(address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                }
                Text(t(R.string.wallet_receive_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(address))
                copied = true
            }) { Text(t(if (copied) R.string.wallet_copied else R.string.wallet_copy)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t(R.string.common_close)) } },
    )
}

/** [text] as a QR code image, one pixel per module (drawn without smoothing). */
internal fun qrCode(text: String): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    val pixels = IntArray(matrix.width * matrix.height) { i ->
        if (matrix.get(i % matrix.width, i / matrix.width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/**
 * The recipient (typed, pasted or picked among the named people of the Social tab's People list; "@name" sends to
 * the holder of a name in the profiles contract, shown with its robot, address and state) and the amount; checked
 * here, then by the node's fee estimate; an optional comment. [onNext] gets the address, for "@name" the name, the
 * amount and the comment as typed.
 */
@Composable
private fun SendDialog(
    status: NodeStatus,
    people: Map<String, Person>,
    names: Map<String, String>,
    onDismiss: () -> Unit,
    onNext: (String, String?, BigDecimal, String) -> Unit,
) {
    val context = LocalContext.current
    var to by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val named = remember(people, names) { pickablePeople(people, names, status.address) }
    var amountText by remember { mutableStateOf("") }
    val amount = parseIdna(amountText)
    var comment by remember { mutableStateOf("") }
    val commentTooLong = (commentBytes(comment)?.size ?: 0) > MAX_COMMENT_BYTES
    val balance = status.balance.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val recipient = parseRecipient(to)
    val name = (recipient as? Recipient.Name)?.name
    // Null while the node is asked; looked up once the typing pauses.
    var resolved by remember(name) { mutableStateOf<Result<ResolvedName>?>(null) }
    LaunchedEffect(name) {
        if (name == null) return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        resolved = withContext(Dispatchers.IO) { runCatching { NodeProfilesSource(rpc(context)).resolve(name) } }
    }
    val address = recipientAddress(recipient, resolved?.getOrNull())
    val toValid = address != null
    val tooMuch = amount != null && amount > balance
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t(R.string.wallet_send_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t(R.string.wallet_balance_line, idna(status.balance)), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = to,
                    onValueChange = { to = it.trim() },
                    label = { Text(t(R.string.wallet_send_to)) },
                    singleLine = true,
                    isError = recipient == Recipient.Invalid || (name != null && resolved != null && !toValid),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
                name?.let { RecipientLine(it, resolved) }
                if (recipient is Recipient.Address) names[recipient.address]?.let {
                    Text(t(R.string.wallet_send_to_name, it), style = MaterialTheme.typography.bodyMedium)
                }
                if (named.isNotEmpty()) {
                    TextButton(onClick = { picking = !picking }) { Text(t(if (picking) R.string.wallet_hide_contacts else R.string.wallet_choose_contacts)) }
                    if (picking) {
                        named.forEach { (address, name) ->
                            TextButton(onClick = { to = address; picking = false }) {
                                Text("$name  ·  ${shortAddress(address)}", maxLines = 1)
                            }
                        }
                    }
                }
                if (address != null && address.equals(status.address, ignoreCase = true)) {
                    Text(t(R.string.wallet_own_address), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text(t(R.string.wallet_amount)) },
                    singleLine = true,
                    isError = amountText.isNotEmpty() && (amount == null || tooMuch),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                if (tooMuch) Text(t(R.string.wallet_too_much), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it },
                    label = { Text(t(R.string.wallet_comment)) },
                    placeholder = { Text(t(R.string.wallet_comment_example)) },
                    isError = commentTooLong,
                )
                Text(
                    t(if (commentTooLong) R.string.wallet_comment_too_long else R.string.wallet_comment_note, MAX_COMMENT_BYTES),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (commentTooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(t(R.string.wallet_send_final), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (address != null && amount != null) onNext(address, name, amount, comment) },
                enabled = toValid && amount != null && !tooMuch && !commentTooLong,
            ) { Text(t(R.string.common_next)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t(R.string.common_cancel)) } },
    )
}

/**
 * Whom "@[name]" sends to: its holder's robot, address and identity state, or why it cannot be sent to (looking it up,
 * the node did not answer, nobody holds it, or its holder is out of good standing: the name is hidden and may change
 * hands).
 */
@Composable
private fun RecipientLine(name: String, resolved: Result<ResolvedName>?) {
    val small = MaterialTheme.typography.bodySmall
    val error = MaterialTheme.colorScheme.error
    val found = resolved?.getOrNull()
    val problem = when {
        resolved == null -> t(R.string.wallet_name_looking, name)
        resolved.isFailure -> t(R.string.wallet_name_no_answer, name)
        found?.holder == null -> t(R.string.wallet_name_nobody, name)
        found.profile?.inStanding != true -> t(R.string.wallet_name_not_standing, name)
        else -> null
    }
    if (problem != null || found?.holder == null) {
        Text(problem.orEmpty(), style = small, color = if (resolved == null) MaterialTheme.colorScheme.onSurfaceVariant else error)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Avatar(found.holder, 32.dp)
        Column {
            Text(found.holder, style = small, fontFamily = FontFamily.Monospace)
            Text(memberStatus(found.profile?.state.orEmpty(), found.profile), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The amount to add to the identity's stake, with what it changes: the stake after, how much of it the
 * identity keeps if it misses or fails the next validation, the discrimination threshold, and that stake
 * cannot be withdrawn.
 */
@Composable
private fun StakeDialog(status: NodeStatus, onDismiss: () -> Unit, onNext: (BigDecimal) -> Unit) {
    val context = LocalContext.current
    var amountText by remember { mutableStateOf("") }
    var threshold by remember { mutableStateOf<BigDecimal?>(null) }
    LaunchedEffect(Unit) {
        threshold = withContext(Dispatchers.IO) { runCatching { rpc(context).discriminationThreshold() }.getOrNull() }
    }
    val amount = parseIdna(amountText)
    val balance = status.balance.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val stake = status.stake.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val locked = status.lockedStake.toBigDecimalOrNull() ?: BigDecimal.ZERO
    val tooMuch = amount != null && amount > balance
    val preview = StakePreview.of(status.identityState, status.age, stake, locked, amount ?: BigDecimal.ZERO, threshold)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t(R.string.wallet_add_stake)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t(R.string.wallet_balance_line, idna(status.balance)), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text(t(R.string.wallet_stake_amount)) },
                    singleLine = true,
                    isError = amountText.isNotEmpty() && (amount == null || tooMuch),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                if (tooMuch) Text(t(R.string.wallet_too_much), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Text(t(R.string.wallet_stake_change, idna(status.stake), idna(preview.newStake.toPlainString())), style = MaterialTheme.typography.bodyMedium)
                StakeProtection(status, preview)
                threshold?.let {
                    Text(
                        t(R.string.wallet_stake_threshold, idna(it.toPlainString())),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (preview.belowThreshold) {
                        Text(t(R.string.wallet_stake_below), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Text(
                    t(R.string.wallet_stake_no_withdraw),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { amount?.let(onNext) }, enabled = amount != null && !tooMuch) { Text(t(R.string.common_next)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t(R.string.common_cancel)) } },
    )
}

/** How much of the stake after the addition the identity keeps if it misses or fails the next validation. */
@Composable
private fun StakeProtection(status: NodeStatus, preview: StakePreview) {
    val missed = preview.keptIfMissed
    val failed = preview.keptIfFailed
    fun kept(share: Double) = idna((preview.newStake * BigDecimal(share)).setScale(4, RoundingMode.DOWN).toPlainString())
    when {
        missed == null || failed == null -> {}
        missed == 0.0 && failed == 0.0 -> Text(
            t(R.string.wallet_stake_all_burnt, identityStateText(status.identityState)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        else -> {
            Text(t(R.string.wallet_stake_kept_missed, percent(missed), kept(missed)), style = MaterialTheme.typography.bodyMedium)
            Text(t(R.string.wallet_stake_kept_failed, percent(failed), kept(failed)), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
