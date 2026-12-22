package io.github.truongfelix.idenanode

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import java.time.Instant

/** Whether the restart that applies the settings is being asked about. */
class RestartQuestion {
    var open by mutableStateOf(false)
}

/**
 * The advanced settings of the node, in four groups: Mining (the [delegation], once the node has the account),
 * Connections (the [routerPort] on Wi-Fi, given what its "Use port" does, the node port ([NODE_PORTS]), the direct peers
 * ([DirectPeersSection]), the peer level ([PeerLevel]) and the IPFS connection limit ([IpfsConnections])), Storage (the
 * write buffer of each database, [WriteBuffer]) and the [NodeReportsSection]. The node takes the connection and storage
 * settings at its start: while it runs with others, [RestartToApply] offers the restart that applies them. [onChanged]
 * runs after a choice is saved.
 */
@Composable
fun AdvancedSettings(
    state: ScreenState,
    delegation: @Composable (NodeStatus) -> Unit,
    routerPort: @Composable (onUsePort: (Int) -> Unit) -> Unit,
    onChanged: () -> Unit,
    onRestart: () -> Unit,
) {
    val context = LocalContext.current
    val question = remember { RestartQuestion() }
    val options = state.options

    // Asks for the restart at once when the choice just saved is one the node does not run with.
    fun saved(title: String) {
        onChanged()
        question.open = pendingChanges(state.syncEnabled, NodeSettings.options(context), state.runningOptions).any { it.title == title }
    }

    RestartToApply(state, question, onRestart)
    PageCard {
        state.status?.takeUnless { it.accountPending }?.let {
            GroupTitle(t(R.string.node_group_mining))
            delegation(it)
        }
        GroupTitle(t(R.string.node_group_connections))
        routerPort { port ->
            NodeSettings.setNodePort(context, port)
            saved(NODE_PORT_TITLE)
        }
        ChoiceRow(
            title = NODE_PORT_TITLE,
            info = { NODE_PORT_INFO },
            choices = NODE_PORTS,
            chosen = options.nodePort,
            label = { it.toString() },
            note = { if (it == DEFAULT_NODE_PORT) t(R.string.node_default) else null },
            onChange = {
                NodeSettings.setNodePort(context, it)
                saved(NODE_PORT_TITLE)
            },
        )
        DirectPeersSection(state) { saved(DIRECT_PEERS_TITLE) }
        ChoiceRow(
            title = PEER_LEVEL_TITLE,
            info = { PEER_LEVEL_INFO },
            choices = PeerLevel.entries,
            chosen = options.peerLevel,
            label = { it.label },
            note = { if (it == PeerLevel.DEFAULT) t(R.string.node_peer_level_note_default, it.maxPeers) else t(R.string.node_peer_level_note, it.maxPeers) },
            onChange = {
                NodeSettings.setPeerLevel(context, it)
                saved(PEER_LEVEL_TITLE)
            },
        )
        ChoiceRow(
            title = IPFS_CONNECTIONS_TITLE,
            info = { IPFS_CONNECTIONS_INFO },
            choices = IpfsConnections.entries,
            chosen = options.ipfsConnections,
            label = { it.label },
            note = {
                when {
                    !it.allows(options.peerLevel) -> t(R.string.node_ipfs_too_few, options.peerLevel.label)
                    it == IpfsConnections.DEFAULT -> t(R.string.node_default)
                    else -> null
                }
            },
            enabled = { it.allows(options.peerLevel) },
            onChange = {
                NodeSettings.setIpfsConnections(context, it)
                saved(IPFS_CONNECTIONS_TITLE)
            },
        )
        GroupTitle(t(R.string.node_group_storage))
        NodeDatabase.entries.forEach { database ->
            ChoiceRow(
                title = database.title,
                info = { "${database.about}\n\n$WRITE_BUFFER_INFO\n\n" + t(R.string.node_phone_ram, ramGb(totalRam(context))) },
                choices = WriteBuffer.entries,
                chosen = options.writeBuffers[database] ?: WriteBuffer.DEFAULT,
                label = { it.label },
                note = { if (it == WriteBuffer.DEFAULT) "${it.mib} MiB" else null },
                onChange = {
                    NodeSettings.setWriteBuffer(context, database, it)
                    saved(database.title)
                },
            )
        }
        GroupTitle(t(R.string.node_reports_title))
        NodeReportsSection(state.syncEnabled)
    }
}

/** While the node runs with other settings than those chosen: which, and the restart that applies them, after [question]. */
@Composable
fun RestartToApply(state: ScreenState, question: RestartQuestion, onRestart: () -> Unit) {
    val pending = pendingChanges(state.syncEnabled, state.options, state.runningOptions)
    if (pending.isNotEmpty()) {
        PageCard {
            TextWithAction(Modifier.fillMaxWidth(), action = { TextButton(onClick = { question.open = true }) { Text(t(R.string.node_restart)) } }) {
                Text(t(R.string.node_restart_to_apply, pending.joinToString(", ") { it.title }), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (question.open) {
        val status = state.status
        val risk = status?.let { restartRisk(Instant.now(), parseValidationTime(it.nextValidation), it.period) }
        AlertDialog(
            onDismissRequest = { question.open = false },
            title = { Text(t(R.string.node_restart_question)) },
            text = {
                Text(
                    t(R.string.node_restart_takes) + "\n" + pending.joinToString("\n") { t(R.string.node_restart_item, it.title, it.value) } +
                        "\n\n" + t(R.string.node_restart_takes_minutes) +
                        (risk?.let { "\n\n${it.message}" } ?: ""),
                )
            },
            confirmButton = {
                TextButton(enabled = risk?.canRestart != false, onClick = { question.open = false; onRestart() }) { Text(t(R.string.node_restart_now)) }
            },
            dismissButton = { TextButton(onClick = { question.open = false }) { Text(t(R.string.node_later)) } },
        )
    }
}

/** The title of a group of advanced settings. */
@Composable
private fun GroupTitle(title: String) {
    Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

/**
 * One setting: its [title] with ⓘ for [info], and a chip with the [chosen] choice that opens a menu of all
 * [choices], each with its [label] and an optional [note] under it; a choice not [enabled] shows but cannot be
 * picked.
 */
@Composable
private fun <T> ChoiceRow(
    title: String,
    info: () -> String,
    choices: List<T>,
    chosen: T,
    label: (T) -> String,
    note: (T) -> String?,
    enabled: (T) -> Boolean = { true },
    onChange: (T) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            // The ⓘ keeps its room beside a long title.
            Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium)
            Icon(
                Icons.Outlined.Info,
                contentDescription = t(R.string.node_about_setting, title),
                Modifier.clickable { showInfo = true }.padding(6.dp).size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            AssistChip(onClick = { menu = true }, label = { Text("${label(chosen)}  ▾") })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                choices.forEach { option ->
                    DropdownMenuItem(
                        leadingIcon = { RadioButton(selected = option == chosen, onClick = null, enabled = enabled(option)) },
                        text = {
                            Column {
                                Text(label(option))
                                note(option)?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        },
                        enabled = enabled(option),
                        onClick = {
                            menu = false
                            if (option != chosen) onChange(option)
                        },
                    )
                }
            }
        }
    }
    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text(title) },
            text = { Text(info()) },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text(t(R.string.common_ok)) } },
        )
    }
}

/** The phone's RAM in bytes, as Android reports it. */
private fun totalRam(context: Context): Long =
    ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
