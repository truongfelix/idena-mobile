package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import java.io.IOException

/**
 * "Open my vote", while the votes are counted: the node opens only the votes it keeps itself, with the key that sent
 * them. The vote is found again from the key ([OracleVotingNode.planOpening]), confirmed with its fee (it sends no
 * coins), sent and followed; [onDone] then reads the voting again.
 */
@Composable
fun OpenVote(voting: OracleVoting, me: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var plan by remember { mutableStateOf<OpeningPlan?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    OutlinedButton(
        onClick = {
            message = null
            busy = t(R.string.voting_open_vote_checking)
            scope.launch {
                val made = withContext(Dispatchers.IO) { runCatching { planOpening(context, me, voting) } }
                busy = null
                made.onSuccess { plan = it }.onFailure { message = cannotText(it) }
            }
        },
        enabled = busy == null,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(t(R.string.voting_open_vote)) }
    Text(t(R.string.voting_open_vote_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    busy?.let {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.padding(4.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

    fun send(ready: OpeningPlan) {
        busy = t(R.string.voting_sending_vote)
        scope.launch {
            message = withContext(Dispatchers.IO) {
                val hash = runCatching {
                    checkSynced(context)
                    votingNode(context).open(ready)
                }.getOrElse { e ->
                    if (e is ContractRefusal) return@withContext openVoteErrorText(e.message)
                    return@withContext sendFailureText(e) { t(R.string.voting_open_vote_not_sent, it) }
                }
                val block = waitForBlock(NodeTxLookup(context), hash)
                when {
                    block == null -> t(R.string.voting_open_vote_not_sent, NOT_SENT)
                    block.error != null -> openVoteErrorText(block.error)
                    else -> null
                }
            }
            busy = null
            onDone()
        }
    }
    plan?.let { ready ->
        AlertDialog(
            onDismissRequest = { plan = null },
            title = { Text(t(R.string.voting_open_vote)) },
            text = { Text(t(R.string.voting_open_vote_confirm, optionText(voting, ready.vote.option)) + "\n\n" + feeLine(ready.cost)) },
            confirmButton = {
                TextButton(onClick = {
                    plan = null
                    send(ready)
                }) { Text(t(R.string.voting_open_vote)) }
            },
            dismissButton = { TextButton(onClick = { plan = null }) { Text(t(R.string.common_cancel)) } },
        )
    }
}

private fun cannotText(error: Throwable): String =
    if (error is ContractRefusal) openVoteErrorText(error.message) else t(R.string.voting_open_vote_cannot, error.message.toString())

/** A node behind the chain reads an old voting, maybe prolonged since. */
private fun checkSynced(context: Context) {
    if (!NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context)).synced()) throw IOException(t(R.string.voting_syncing_vote_later))
}

/** Plans the opening once the node is synced. */
private fun planOpening(context: Context, me: String, voting: OracleVoting): OpeningPlan {
    checkSynced(context)
    return votingNode(context).planOpening(me, voting)
}
