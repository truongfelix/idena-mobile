package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* Receiving an invitation, on the Identity page: accepting one sent to the address, or activating a code. */

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/**
 * In the Identity page, an invitation sent to the identity's address, waiting to be accepted: the activation
 * transaction makes the identity a candidate for the next validation. Only outside the ceremony. [actions] follows it in
 * [scope], whatever page is shown then.
 */
@Composable
fun AcceptInvitationSection(status: NodeStatus, actions: InviteActionState, scope: CoroutineScope, onChanged: () -> Unit) {
    val context = LocalContext.current
    var confirming by remember { mutableStateOf(false) }

    fun accept() {
        actions.message = null
        scope.launch {
            val hash = withContext(Dispatchers.IO) {
                runCatching { rpc(context).acceptInvitation() }
            }.getOrElse {
                actions.message = sendFailureText(it) { reason -> t(R.string.wallet_node_refused, reason) }
                return@launch
            }
            actions.busy = t(R.string.wallet_tx_waiting, hash.take(10))
            val mined = waitUntilMined(context, hash)
            actions.busy = null
            actions.message = if (mined) t(R.string.wallet_invite_accepted)
            else t(R.string.wallet_invite_not_accepted, NOT_SENT)
            onChanged()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(t(R.string.wallet_invite_invitation), style = MaterialTheme.typography.titleSmall)
        Text(t(R.string.wallet_invite_you_are_invited))
        actions.busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        actions.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        when {
            !canAcceptInvitation(status.period, status.identityState) ->
                Text(t(R.string.wallet_invite_accept_later), style = MaterialTheme.typography.bodySmall)
            actions.busy == null -> Button(onClick = { confirming = true }) { Text(t(R.string.wallet_invite_accept)) }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(t(R.string.wallet_invite_accept)) },
            text = { Text(t(R.string.wallet_invite_accept_text)) },
            confirmButton = { TextButton(onClick = { confirming = false; accept() }) { Text(t(R.string.common_send)) } },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(t(R.string.common_cancel)) } },
        )
    }
}

/**
 * In the Identity page, for an address without an identity: the invitation code field. Activating makes
 * the identity a Candidate for the next validation; [actions] follows it in [scope], whatever page is shown then.
 */
@Composable
fun ActivateCodeSection(status: NodeStatus, actions: InviteActionState, scope: CoroutineScope, onChanged: () -> Unit) {
    val context = LocalContext.current
    val code = parseInvitationCode(actions.code)
    if (actions.code.isNotBlank()) SecretScreen()

    fun activate(code: String) {
        actions.message = null
        actions.busy = t(R.string.wallet_invite_activating)
        scope.launch {
            val hash = withContext(Dispatchers.IO) { runCatching { rpc(context).activateInvite(code) } }.getOrElse {
                actions.busy = null
                actions.message = sendFailureText(it) { reason -> t(R.string.wallet_invite_code_refused, reason) }
                return@launch
            }
            actions.busy = t(R.string.wallet_invite_activated_waiting)
            if (!waitUntilMined(context, hash)) {
                actions.busy = null
                actions.message = t(R.string.wallet_invite_code_not_activated, NOT_SENT)
                return@launch
            }
            actions.busy = null
            actions.code = ""
            actions.message = t(R.string.wallet_invite_activated)
            onChanged()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(t(R.string.wallet_invite_code), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = actions.code,
            onValueChange = { actions.code = it },
            label = { Text(t(R.string.wallet_invite_paste_code)) },
            isError = actions.code.isNotBlank() && code == null,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        if (actions.code.isNotBlank() && code == null) {
            Text(t(R.string.wallet_invite_code_format), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { code?.let(::activate) }, enabled = code != null && actions.busy == null && canActivateCode(status.identityState, status.period)) {
                Text(t(R.string.wallet_invite_activate))
            }
            Spacer(Modifier.size(12.dp))
            Text(t(R.string.wallet_invite_no_fee), style = MaterialTheme.typography.bodySmall)
        }
        if (status.period != "None") Text(t(R.string.wallet_invite_codes_outside), style = MaterialTheme.typography.bodySmall)
        actions.busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        actions.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(t(R.string.wallet_invite_give_address), style = MaterialTheme.typography.bodySmall)
    }
}
