package io.github.truongfelix.idenanode

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long the section waits for the report it asked for. */
private const val REPORT_WAIT_MS = 30_000L

/**
 * The node reports in Advanced settings ([NodeReports]): the app's last restart of the node, and buttons to make a
 * report from the running node ([syncEnabled]) and to save the last one as a file the user picks.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NodeReportsSection(syncEnabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reads by remember { mutableIntStateOf(0) }
    val restarts = remember(reads) { NodeReports.restarts(context) }
    val latest = remember(reads) { NodeReports.latest(context) }
    var making by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val report = latest
        if (uri == null || report == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { NodeReports.save(context, report, uri) } }
            note = result.fold({ t(R.string.node_report_saved) }, { t(R.string.node_report_not_saved, "${it.message}") })
        }
    }
    LaunchedEffect(making) {
        if (!making) return@LaunchedEffect
        val before = latest?.name
        var waited = 0L
        while (waited < REPORT_WAIT_MS && NodeReports.latest(context)?.name == before) {
            delay(1_000)
            waited += 1_000
        }
        note = if (NodeReports.latest(context)?.name == before) t(R.string.node_report_none_made) else null
        making = false
        reads++
    }

    val small = MaterialTheme.typography.bodySmall
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(lastRestartText(restarts), Modifier.weight(1f), style = small, color = dim)
        InfoButton(t(R.string.node_reports_about)) { showInfo = true }
    }
    latest?.let { Text(t(R.string.node_report_last, reportTime(it.lastModified())), style = small, color = dim) }
    note?.let { Text(it, style = small, color = dim) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        LinkButton(if (making) t(R.string.node_report_making) else t(R.string.node_report_make), enabled = syncEnabled && !making) {
            note = null
            making = true
            NodeService.makeReport(context)
        }
        LinkButton(t(R.string.node_report_save_last), enabled = latest != null) { latest?.let { saver.launch(it.name) } }
    }
    if (showInfo) {
        AppDialog(
            onDismissRequest = { showInfo = false },
            title = { Text(t(R.string.node_reports_title)) },
            text = { Text(t(R.string.node_reports_info)) },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text(t(R.string.common_close)) } },
        )
    }
}
