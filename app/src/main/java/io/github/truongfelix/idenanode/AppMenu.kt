package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant

/**
 * The menu from the right: whose account it is, then the Wallet with its balance, the Identity with the validation and
 * the flips to make, and the Node with its state, each opening its page; then the app's language and new versions.
 */
@Composable
fun AppMenu(node: NodeModel, social: SocialModel, onPage: (AppPage) -> Unit, onClose: () -> Unit) {
    val state = node.state
    val colors = MaterialTheme.colorScheme
    val ready = state.status?.takeUnless { it.accountPending }
    val address = state.status?.address ?: state.keyAddress
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            address?.let {
                PersonAvatar(it, 48.dp)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    if (address == null) "Idena" else displayName(address, social.names),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (address != null && ready != null) IdentityStateLine(address, ready, MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = t(R.string.common_close), tint = colors.onSurfaceVariant) }
        }
        MenuDoor(AppIcons.Wallet, t(R.string.wallet_title), first = true, onClick = { onPage(AppPage.Wallet) }) {
            if (ready == null) {
                Text(t(if (state.hasKey) R.string.menu_after_sync else R.string.title_no_account), style = MaterialTheme.typography.bodyMedium)
            } else {
                FitText(idna(ready.balance), MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium))
                Text("${t(R.string.wallet_stake)} ${idna(ready.stake)}", style = MaterialTheme.typography.bodySmall)
            }
        }
        MenuDoor(AppIcons.Identity, t(R.string.profile_identity), onClick = { onPage(AppPage.Identity) }) {
            val medium = MaterialTheme.typography.bodyMedium
            when {
                !state.hasKey -> Text(t(R.string.guide_make_account), style = medium, color = colors.primary)
                ready == null -> Text(t(R.string.menu_after_sync), style = medium, color = colors.onSurfaceVariant)
                // Its last blocks may be of a validation past while the node catches up.
                periodText(ready.period) != null && !ready.syncing -> Text(t(R.string.profile_validation_now), style = medium, fontWeight = FontWeight.Medium, color = colors.primary)
                else -> {
                    val start = parseValidationTime(ready.nextValidation)
                    val now = Instant.now()
                    val line = if (start == null || ready.syncing && start <= now) t(R.string.menu_after_sync) else t(R.string.menu_validation, timeUntil(now, start))
                    Text(line, style = medium, color = colors.onSurfaceVariant)
                }
            }
            val missing = node.flipsMissing
            if (missing > 0) Text(tp(R.plurals.menu_flips_missing, missing, missing), style = medium, fontWeight = FontWeight.Medium, color = colors.error)
        }
        MenuDoor(AppIcons.Node, t(R.string.node_tab_node), onClick = { onPage(AppPage.Node) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(node.bar.health, size = 10)
                Spacer(Modifier.width(6.dp))
                Text(node.bar.label, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        Text(t(R.string.menu_app), Modifier.padding(start = 4.dp, top = 6.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = colors.primary)
        PageLinks(listOf({ LanguageRow() }, { ReleaseRow() }))
    }
}

/** One of the menu's three doors: its [icon] and [title], and what it holds now. */
@Composable
private fun MenuDoor(icon: ImageVector, title: String, first: Boolean = false, onClick: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val card = if (first) CardDefaults.cardColors(colors.primaryContainer, colors.onPrimaryContainer) else CardDefaults.cardColors(colors.surfaceContainer)
    Card(onClick = onClick, Modifier.fillMaxWidth(), colors = card) {
        Row(Modifier.padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = colors.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                FitText(title, MaterialTheme.typography.titleMedium)
                body()
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant)
        }
    }
}
