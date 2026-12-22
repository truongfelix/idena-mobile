package io.github.truongfelix.idenanode

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The Node page: sync, mining on this phone, and what else concerns the node; the confirmation of a mining change
 * ([MiningDialog]); the delegation for the advanced settings.
 */

/** [onReading] opens the details of what Social read of the chain ([SocialInfoDialog]), [onPage] another page. */
@Composable
fun NodePage(model: NodeModel, keep: PageKeep, setSync: (Boolean) -> Unit, onReading: () -> Unit, onPage: (AppPage) -> Unit) {
    val context = LocalContext.current
    val state = model.state
    val ready = state.status?.takeUnless { it.accountPending }
    var details by remember { mutableStateOf(false) }
    val restart = remember { RestartQuestion() }
    SyncCard(model, setSync) { details = true }
    RestartToApply(state, restart, onRestart = { NodeService.restart(context) })
    ready?.let { MiningCard(it, keep.mining(it.address)) }
    PageLinks(
        listOfNotNull(
            { ScreenOffLink(state) },
            { PageLink(AppIcons.Social, t(R.string.node_reading_social), onClick = onReading) },
            ready?.let { { PageLink(AppIcons.History, t(R.string.node_mining_rewards)) { HistoryActivity.open(context, HistoryTab.Mining) } } },
            { PageLink(Icons.Filled.Settings, t(R.string.node_advanced_settings)) { onPage(AppPage.Advanced) } },
        ),
    )
    if (details) NodeInfoDialog(model) { details = false }
}

/**
 * The node's sync: the switch, the state in words, the progress while syncing in a slot of fixed height, so that the rows
 * under it never move; why it could not start; its peers, last block and network, and the rest behind [onDetails].
 */
@Composable
private fun SyncCard(model: NodeModel, setSync: (Boolean) -> Unit, onDetails: () -> Unit) {
    val state = model.state
    // What a silent node said before is not its state now.
    val status = state.status.takeUnless { state.silent }
    val node = model.view.takeUnless { state.silent }
    val error = MaterialTheme.colorScheme.error
    PageCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(model.bar.health, size = 14)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                FitText(t(R.string.node_sync_title), MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        state.startError != null -> t(R.string.node_stopped_could_not_start)
                        status != null && status.syncing -> model.bar.label
                        status != null && headIsStale(status.headTime, System.currentTimeMillis() / 1000) -> t(R.string.node_running_behind)
                        status != null -> t(R.string.node_running_synced)
                        state.syncEnabled -> state.startPhase?.let { startLabel(it, state.runningForMs) } ?: model.bar.label
                        !state.hasKey -> t(R.string.node_stopped_no_key)
                        else -> t(R.string.node_stopped)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            SyncSwitch(model, setSync)
        }
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (status != null && status.syncing && status.highestBlock > 0) {
                // The step's share: the headers', or the chain's ([syncStep]).
                val step = syncStep(status.stateBlock, status.currentBlock, status.highestBlock, (state.blocksPerSecond ?: 0.0) > 0)
                LinearProgressIndicator(
                    progress = { if (step.total > 0) step.done.toFloat() / step.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        state.startError?.let { Text(it, color = error) }
        if (node != null) {
            if (node.wrongTime) Text(t(R.string.node_clock_wrong), style = MaterialTheme.typography.bodyMedium, color = error)
            PageLine(t(R.string.node_field_peers), node.peers.toString())
            node.headTime?.let {
                val now = System.currentTimeMillis() / 1000
                PageLine(t(R.string.node_field_last_block), if (it > now) t(R.string.time_now) else t(R.string.node_ago, timeAgo(it, now)))
            }
        }
        PageLine(t(R.string.node_field_network), state.network)
        TextButton(onClick = onDetails, contentPadding = PaddingValues(0.dp)) { Text(t(R.string.node_all_details)) }
    }
}

/**
 * Running with the screen off ([BackgroundSettings], also in the details): in red with "Fix" while Android may stop the
 * node.
 */
@Composable
private fun ScreenOffLink(state: ScreenState) {
    var open by remember { mutableStateOf(false) }
    val error = MaterialTheme.colorScheme.error
    if (backgroundIssue(state.ignoringBatteryOptimizations) != null) {
        PageLink(AppIcons.Phone, t(R.string.node_may_stop_screen_off), t(R.string.node_fix), titleColor = error, detailColor = error) { open = true }
    } else {
        PageLink(AppIcons.Phone, t(R.string.node_screen_off_title)) { open = true }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { BackgroundSettings(state) } },
            confirmButton = { TextButton(onClick = { open = false }) { Text(t(R.string.common_close)) } },
        )
    }
}

/** A mining change the validator confirms: the dialog text and the node call. */
enum class MiningChange(@StringRes private val titleId: Int, @StringRes private val textId: Int) {
    Start(R.string.node_mine_on_phone, R.string.node_mining_start_text),
    Stop(R.string.node_stop_mining, R.string.node_mining_stop_text),
    Delegate(R.string.node_delegate, R.string.node_mining_delegate_text),
    Undelegate(R.string.node_undelegate, R.string.node_mining_undelegate_text),
    ;

    val title: String get() = t(titleId)
    val text: String get() = t(textId)
}

/**
 * The mining change under way, shared by the Mining card ([MiningCard]) and the delegation in the advanced settings
 * ([DelegationSection]): the change being confirmed, the pool typed, the transaction waiting for its block, the outcome.
 */
class MiningActionState {
    var change by mutableStateOf<MiningChange?>(null)
    var pool by mutableStateOf("")
    var pendingTx by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
}

private fun miningActions(status: NodeStatus) = MiningActions.of(
    status.period, status.identityState, status.online, status.isPool, status.delegatee != null,
    status.delegationEpoch, status.epoch, status.penaltySeconds,
)

/**
 * Asks to confirm the change of [mining], from the Mining card or the delegation ([DelegationSection]), sends it, and
 * follows the transaction in [scope] until it is in a block, whatever page is shown then. The node applies online and
 * delegation changes every 50 blocks (about 17 minutes).
 */
@Composable
fun MiningDialog(mining: MiningActionState, scope: CoroutineScope, onChanged: suspend () -> Unit) {
    val context = LocalContext.current
    val lock = rememberPhoneLock()

    fun send(change: MiningChange) {
        mining.message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))
                    when (change) {
                        MiningChange.Start -> rpc.startMining()
                        MiningChange.Stop -> rpc.stopMining()
                        MiningChange.Delegate -> rpc.delegate(mining.pool.trim())
                        MiningChange.Undelegate -> rpc.undelegate()
                    }
                }
            }
            val hash = result.getOrElse {
                mining.message = t(R.string.node_refused, "${it.message}")
                return@launch
            }
            mining.pendingTx = hash
            val mined = waitUntilMined(context, hash)
            mining.pendingTx = null
            mining.message = if (mined) t(R.string.node_mining_done, change.title)
            else t(R.string.node_mining_not_sent, change.title, NOT_SENT)
            onChanged()
        }
    }

    mining.change?.let { selected ->
        val poolValid = Regex("^0x[0-9a-fA-F]{40}$").matches(mining.pool.trim())
        AlertDialog(
            onDismissRequest = { mining.change = null },
            title = { Text(selected.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(selected.text)
                    if (selected == MiningChange.Delegate) {
                        OutlinedTextField(value = mining.pool, onValueChange = { mining.pool = it }, label = { Text(t(R.string.node_pool_address)) }, singleLine = true)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        lock.ask(miningLock(selected)) {
                            if (mining.change == selected) {
                                mining.change = null
                                send(selected)
                            }
                        }
                    },
                    enabled = selected != MiningChange.Delegate || poolValid,
                ) { Text(t(R.string.common_send)) }
            },
            dismissButton = { TextButton(onClick = { mining.change = null }) { Text(t(R.string.common_cancel)) } },
        )
    }
}

/**
 * Mining: the switch that mines with this phone's node, under the identity's mining status (with this phone, delegated to
 * a pool, or none), and the change under way ([MiningDialog]).
 */
@Composable
private fun MiningCard(status: NodeStatus, mining: MiningActionState) {
    val actions = miningActions(status)
    PageCard {
        // The switch sends the change, after its dialog; delegation is in the advanced settings.
        val miningHere = status.online && status.delegatee == null
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t(R.string.node_mine_on_phone), style = MaterialTheme.typography.titleMedium)
                Text(status.miningStatus, style = MaterialTheme.typography.bodyMedium)
            }
            Switch(
                checked = miningHere,
                onCheckedChange = { on -> mining.change = if (on) MiningChange.Start else MiningChange.Stop },
                enabled = mining.pendingTx == null && (actions.canStartMining || actions.canStopMining),
            )
        }
        if (status.period == "None" && status.delegatee == null && !status.isPool && status.identityState !in validatedStates) {
            Text(t(R.string.node_mining_needs_validated), style = MaterialTheme.typography.bodySmall)
        }
        if (status.penaltySeconds > 0) {
            PageLine(t(R.string.node_field_penalty), t(R.string.node_penalty_left, duration(status.penaltySeconds.toDouble())))
        }
        mining.pendingTx?.let { Text(t(R.string.node_tx_waiting, it.take(10)), style = MaterialTheme.typography.bodySmall) }
        mining.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (status.period != "None") Text(t(R.string.node_mining_wait_validation), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Delegation, in the advanced settings: Delegate to a pool or Stop delegation when the node would accept it now (see
 * [MiningActions]). [MiningDialog] confirms the change and follows its transaction.
 */
@Composable
fun DelegationSection(status: NodeStatus, mining: MiningActionState) {
    val actions = miningActions(status)
    val small = MaterialTheme.typography.bodySmall
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            status.period != "None" -> Text(t(R.string.node_delegation_wait_validation), style = small)
            mining.pendingTx != null -> Text(t(R.string.node_mining_change_waiting), style = small)
            else -> {
                mining.message?.let { Text(it, style = small) }
                if (actions.canDelegate) OutlinedButton(onClick = { mining.change = MiningChange.Delegate }) { Text(MiningChange.Delegate.title) }
                if (actions.canUndelegate) OutlinedButton(onClick = { mining.change = MiningChange.Undelegate }) { Text(MiningChange.Undelegate.title) }
                if (status.delegatee != null && !actions.canUndelegate) {
                    Text(t(R.string.node_delegation_next_epoch), style = small)
                }
                if (status.delegatee == null && !actions.canDelegate && status.penaltySeconds > 0) {
                    Text(t(R.string.node_no_delegation_penalty), style = small)
                }
                if (status.isPool) Text(t(R.string.node_identity_is_pool), style = small)
            }
        }
    }
}
