package io.github.truongfelix.idenanode

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The Identity page's Key card: create a new account or import a key; with a key, back it up or import another one.
 * A new account's key goes to the node only once its backup is checked (KeyBackup.kt).
 */

/**
 * [newKey] and [exportKey] make a backup with a password (Mobile.newKey, Mobile.exportKey; run off the main thread);
 * [onCreate] gives the node a new account's checked backup, [onImport] a key typed or chosen in a file. [start]: the
 * welcome's choice, whose form opens at once, the card scrolled into view; [onStarted] tells that it did.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeyCard(
    state: ScreenState,
    newKey: (String) -> String,
    exportKey: (String) -> String,
    onCreate: (String, String, (Boolean, String) -> Unit) -> Unit,
    start: WelcomeChoice? = null,
    onStarted: () -> Unit = {},
    onImport: (String, String, (Boolean, String) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var backingUp by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(start) {
        when (start) {
            WelcomeChoice.CreateAccount -> creating = true
            WelcomeChoice.ImportKey -> open = true
            WelcomeChoice.LookAround, null -> return@LaunchedEffect
        }
        // Once the form is laid out.
        repeat(2) { withFrameNanos {} }
        place.bringIntoView()
        onStarted()
    }
    val keyFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { readBackupFile(context, uri) } }
                .onSuccess { key = it; message = null }
                .onFailure { message = t(R.string.wallet_key_not_read, it.message.toString()) }
        }
    }
    if (creating) {
        KeyBackupDialog(
            newAccount = true,
            makeBackup = newKey,
            onUse = { backup, typed ->
                creating = false
                busy = true
                onCreate(backup, typed) { _, text -> busy = false; message = text }
            },
            onClose = { creating = false },
        )
    }
    if (backingUp) KeyBackupDialog(newAccount = false, makeBackup = exportKey, onUse = { _, _ -> }, onClose = { backingUp = false })
    if (state.hasKey && !open) {
        message?.let { Text(it) }
        PageLinks(
            listOf(
                { PageLink(Icons.Outlined.Lock, t(R.string.wallet_key_back_up)) { backingUp = true; message = null } },
                { PageLink(AppIcons.Receive, t(R.string.wallet_key_import_another)) { open = true; message = null } },
            ),
        )
        return
    }
    PageCard(Modifier.bringIntoViewRequester(place)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t(R.string.wallet_key_title), style = MaterialTheme.typography.titleMedium)
            if (!open) {
                Text(t(R.string.wallet_key_no_account))
                Button(enabled = !busy, onClick = { creating = true; message = null }) { Text(t(R.string.wallet_key_create)) }
                OutlinedButton(enabled = !busy, onClick = { open = true; message = null }) { Text(t(R.string.wallet_key_import_a_key)) }
                Text(
                    t(R.string.wallet_key_import_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                if (state.hasKey) {
                    Text(t(R.string.wallet_key_current_kept), style = MaterialTheme.typography.bodySmall)
                    Text(IMPORT_KEEPS_NODE_NOTE, style = MaterialTheme.typography.bodySmall)
                }
                state.status?.address?.let { UnopenedVotesWarning(it) }
                if (state.status?.let { it.online && it.delegatee == null } == true) {
                    Text(MINING_IMPORT_WARNING, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Text(
                    t(R.string.wallet_key_two_nodes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                if (key.isNotEmpty() || password.isNotEmpty()) SecretScreen()
                OutlinedTextField(
                    value = key, onValueChange = { key = it },
                    label = { Text(t(R.string.wallet_key_exported)) },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                Pill(t(R.string.wallet_key_choose_a_file), enabled = !busy) { keyFile.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) }
                OutlinedTextField(
                    value = password, onValueChange = { password = it },
                    label = { Text(t(R.string.wallet_key_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    Button(
                        enabled = !busy && key.isNotBlank() && password.isNotEmpty(),
                        onClick = {
                            busy = true
                            onImport(key, password) { imported, text ->
                                busy = false
                                if (imported) {
                                    key = ""
                                    password = ""
                                    open = false
                                }
                                message = text
                            }
                        },
                    ) { Text(t(R.string.wallet_key_import)) }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { open = false; key = ""; password = "" }) { Text(t(R.string.common_cancel)) }
                }
            }
            message?.let { Text(it) }
        }
    }
}

/** Before another key is imported: the votes of [address] sent from this phone that only this key can open. */
@Composable
private fun UnopenedVotesWarning(address: String) {
    val context = LocalContext.current
    var votes by remember(address) { mutableIntStateOf(0) }
    LaunchedEffect(address) { votes = withContext(Dispatchers.IO) { runCatching { SentVotes.waiting(context, votingNode(context), address).size }.getOrDefault(0) } }
    if (votes > 0) {
        Text(tp(R.plurals.wallet_key_votes_waiting, votes, votes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}
