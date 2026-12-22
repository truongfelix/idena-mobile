package io.github.truongfelix.idenanode

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The New voting screen: the kind as pills (the desktop's presets), the question, its options, the start and the
 * secret voting's length, the rest under Advanced settings ([NewVotingAdvanced]). Publish checks the form, has the
 * node estimate the deploy, confirms with the stake and the fee, publishes, and launches the voting at once when it
 * starts now ([launchesAtOnce]); then [onPublished] opens it.
 */
@Composable
fun NewVotingScreen(me: String, onClose: () -> Unit, onPublished: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lock = rememberPhoneLock()
    var form by remember { mutableStateOf(NewVotingForm().withKind(VotingKind.Fact, Instant.now())) }
    var badNumbers by remember { mutableStateOf(setOf<String>()) }
    var problems by remember { mutableStateOf(emptyList<String>()) }
    var plan by remember { mutableStateOf<PublishPlan?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var published by remember { mutableStateOf<String?>(null) }
    var network by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) {
        network = withContext(Dispatchers.IO) {
            runCatching { (rpc(context).call("dna_globalState") as JSONObject).optLong("networkSize") }.getOrNull()
        }
    }

    Column(
        modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScreenTitle(t(R.string.voting_title_new), onClose)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VotingKind.entries.forEach { kind ->
                FilterChip(selected = form.kind == kind, onClick = { if (kind != form.kind) form = form.withKind(kind, Instant.now()) }, label = { Text(kind.title) })
            }
        }
        Text(form.kind.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(form.title, { form = form.copy(title = it) }, Modifier.fillMaxWidth(), label = { Text(t(R.string.voting_form_title)) }, singleLine = true)
        OutlinedTextField(form.desc, { form = form.copy(desc = it) }, Modifier.fillMaxWidth(), label = { Text(t(R.string.voting_form_description)) }, minLines = 3)
        Text(t(R.string.voting_options), style = MaterialTheme.typography.titleSmall)
        form.options.forEachIndexed { i, option ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    option,
                    { text -> form = form.copy(options = form.options.toMutableList().also { it[i] = text }) },
                    Modifier.weight(1f),
                    label = { Text(t(R.string.voting_form_option_n, i + 1)) },
                    singleLine = true,
                )
                if (form.options.size > 2) {
                    TextButton(onClick = { form = form.copy(options = form.options.filterIndexed { j, _ -> j != i }) }) { Text("✕") }
                }
            }
        }
        TextButton(onClick = { form = form.copy(options = form.options + "") }) { Text(t(R.string.voting_form_add_option)) }
        StartChoice(form) { form = it }
        Text(t(R.string.voting_form_secret_voting), style = MaterialTheme.typography.titleSmall)
        DurationPills(form.votingDuration) { form = form.copy(votingDuration = it) }
        NewVotingAdvanced(form, network, onChange = { form = it }, onBadNumbers = { badNumbers = it })

        problems.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        busy?.let {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.padding(4.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
        }
        val done = published
        if (done != null) {
            Button(onClick = { onPublished(done) }, Modifier.fillMaxWidth()) { Text(t(R.string.voting_open_the_voting)) }
        } else {
            Button(
                onClick = {
                    problems = form.problems() + if (badNumbers.isEmpty()) emptyList() else listOf(t(R.string.voting_problem_numbers))
                    message = null
                    if (problems.isNotEmpty()) return@Button
                    busy = t(R.string.voting_checking_voting)
                    scope.launch {
                        val made = withContext(Dispatchers.IO) { runCatching { planPublish(context, me, form) } }
                        busy = null
                        made.onSuccess { plan = it }.onFailure { message = t(R.string.voting_cannot_be_published, it.message.toString()) }
                    }
                },
                enabled = busy == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(t(R.string.voting_publish_ellipsis)) }
        }
        Spacer(Modifier.height(16.dp))
    }

    plan?.let { ready ->
        AlertDialog(
            onDismissRequest = { plan = null },
            title = { Text(t(R.string.voting_publish_title)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(publishConfirmText(form, ready) { dateText(it) }) } },
            confirmButton = {
                TextButton(onClick = {
                    // A voting always costs its stake.
                    lock.ask(LockedAction.FundVoting) {
                        if (plan !== ready) return@ask
                        plan = null
                        scope.launch {
                            val outcome = publishAndLaunch(rpc(context), NodeTxLookup(context), me, form, ready) { busy = it }
                            busy = null
                            published = outcome.contract
                            message = outcome.message
                            if (outcome.contract != null && outcome.message == null) onPublished(outcome.contract)
                        }
                    }
                }) { Text(t(R.string.voting_publish_button)) }
            },
            dismissButton = { TextButton(onClick = { plan = null }) { Text(t(R.string.common_cancel)) } },
        )
    }
}

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/** "8 Oct 2026, 18:30 (in 2 days)", as the voting's page. */
private fun dateText(time: Instant): String = "${dateFormat.format(time)} (${timeUntil(Instant.now(), time)})"

/** Plans the publish once the node is synced: a node behind the chain estimates against an old state. */
private fun planPublish(context: Context, me: String, form: NewVotingForm): PublishPlan {
    val rpc = rpc(context)
    if (!rpc.synced()) throw IOException(t(R.string.voting_syncing_publish_later))
    return VotingOwnerNode(rpc).planPublish(me, form, Instant.now())
}

/** How a publish ended: the voting, if the deploy made one, and what went wrong (null when all went through). */
internal data class PublishOutcome(val contract: String?, val message: String?)

/**
 * Publishes [plan] and waits for its block ([onDeployed] then gets the voting); then, when the voting starts now,
 * launches it and waits again. [status] says each step. A launch that fails leaves the voting published, not started:
 * its page offers Launch.
 */
internal suspend fun publishAndLaunch(
    rpc: NodeRpc,
    lookup: TxLookup,
    me: String,
    form: NewVotingForm,
    plan: PublishPlan,
    onDeployed: (String) -> Unit = {},
    status: (String) -> Unit,
): PublishOutcome =
    withContext(Dispatchers.IO) {
        val node = VotingOwnerNode(rpc)
        status(t(R.string.voting_publishing))
        val hash = runCatching { node.publish(me, plan) }.getOrElse { e ->
            return@withContext PublishOutcome(null, sendFailureText(e) { t(R.string.voting_not_published, it) })
        }
        val block = waitForBlock(lookup, hash) ?: return@withContext PublishOutcome(null, t(R.string.voting_not_published, NOT_SENT))
        block.error?.let { return@withContext PublishOutcome(null, t(R.string.voting_contract_refused_it, it)) }
        val contract = runCatching { node.deployed(hash) }.getOrNull() ?: plan.contract
        onDeployed(contract)
        if (!launchesAtOnce(form)) return@withContext PublishOutcome(contract, null)
        status(t(R.string.voting_launching))
        val launched = runCatching {
            val voting = OracleVotingNode(rpc).voting(contract, me)
            // The form's rewards fund too: the contract keeps it only with an owner fee.
            val amount = maxOf(plan.launchAmount - voting.balance, launchAmount(voting))
            val cost = node.plan(VotingAction.Launch, me, voting, amount)
            waitForBlock(lookup, node.send(VotingAction.Launch, me, voting, amount, cost))
        }
        (launched.exceptionOrNull() as? SendFailure)?.takeIf { it.maySend }?.let {
            return@withContext PublishOutcome(contract, t(R.string.voting_published_launch_unsure, it.message.orEmpty()))
        }
        val error = launched.fold(
            onSuccess = { block -> if (block == null) NOT_SENT else block.error?.let { t(R.string.voting_contract_refused_it_lower, it) } },
            onFailure = { it.message ?: t(R.string.voting_node_refused_it_lower) },
        )
        PublishOutcome(contract, error?.let { t(R.string.voting_published_not_launched, it.trimEnd('.'), t(R.string.voting_launch_from_its_page)) })
    }

/** Start now, or at a picked date and time. */
@Composable
private fun StartChoice(form: NewVotingForm, onChange: (NewVotingForm) -> Unit) {
    val context = LocalContext.current
    Text(t(R.string.voting_form_start), style = MaterialTheme.typography.titleSmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = form.startNow, onClick = { onChange(form.copy(startNow = true)) })
        Text(t(R.string.voting_form_now))
        RadioButton(selected = !form.startNow, onClick = { onChange(form.copy(startNow = false)) })
        TextButton(onClick = { pickDateTime(context, form.startTime ?: Instant.now()) { onChange(form.copy(startNow = false, startTime = it)) } }) {
            Text(form.startTime?.takeIf { !form.startNow }?.let { dateFormat.format(it) } ?: t(R.string.voting_form_pick_date))
        }
    }
}

/** The durations as pills, the chosen one selected. */
@Composable
internal fun DurationPills(blocks: Long, onPick: (Long) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VOTING_DURATIONS.forEach { FilterChip(selected = blocks == it, onClick = { onPick(it) }, label = { Text(durationText(it)) }) }
    }
}

/** Android's date then time dialogs, from [initial]; [onPicked] gets the local date and time chosen. */
private fun pickDateTime(context: Context, initial: Instant, onPicked: (Instant) -> Unit) {
    val zone = ZoneId.systemDefault()
    val start = initial.atZone(zone)
    DatePickerDialog(context, { _, year, month, day ->
        TimePickerDialog(context, { _, hour, minute ->
            onPicked(ZonedDateTime.of(year, month + 1, day, hour, minute, 0, 0, zone).toInstant())
        }, start.hour, start.minute, true).show()
    }, start.year, start.monthValue - 1, start.dayOfMonth).show()
}
