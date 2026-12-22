package io.github.truongfelix.idenanode

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant

/*
 * The title row over Social: the name, the node's dot, the menu, and one strip under them while something needs the
 * person.
 */

/** What the strip under the title says, the most urgent first. */
enum class TitleNotice { Validation, Problem, NoAccount, SyncOff, Flips }

/** The flips missing show in the strip from this long before the validation; before, the menu's mark says it. */
val FLIPS_NOTICE_BEFORE: Duration = Duration.ofDays(3)

/**
 * The strip to show, or null. [guideShown]: the newcomer's guide is on the screen, which has its own button for the
 * account and for the sync. [flipsMissing]: 0 where they are not to be told (a conversation, an editor);
 * [untilValidation]: null when not known.
 */
fun titleNotice(
    validationOpen: Boolean,
    health: Health,
    hasKey: Boolean,
    syncEnabled: Boolean,
    guideShown: Boolean,
    flipsMissing: Int,
    untilValidation: Duration?,
): TitleNotice? = when {
    validationOpen -> TitleNotice.Validation
    health == Health.Bad -> TitleNotice.Problem
    !syncEnabled -> if (guideShown) null else if (hasKey) TitleNotice.SyncOff else TitleNotice.NoAccount
    flipsMissing > 0 && untilValidation != null && !untilValidation.isNegative && untilValidation <= FLIPS_NOTICE_BEFORE -> TitleNotice.Flips
    else -> null
}

/** "Idena", the node's dot (opens the Node page) and the menu, with a mark while [flipsMissing] flips are to be made. */
@Composable
fun TitleRow(node: NodeModel, onNode: () -> Unit, onMenu: () -> Unit) {
    val missing = node.flipsMissing
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Idena", style = MaterialTheme.typography.headlineSmall)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { NodeDot(node, onClick = onNode) }
        val description = listOfNotNull(t(R.string.menu_open), tp(R.plurals.menu_flips_missing, missing, missing).takeIf { missing > 0 }).joinToString(", ")
        IconButton(onClick = onMenu, Modifier.semantics { contentDescription = description }) {
            BadgedBox(badge = { if (missing > 0) Badge() }) {
                Icon(Icons.Filled.Menu, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The node's state as one dot, with a short word beside it as soon as all is not well ([dotWord]), unless [withWord] is
 * false (where a title needs the room); a tap opens the Node page.
 */
@Composable
fun NodeDot(node: NodeModel, withWord: Boolean = true, onClick: () -> Unit) {
    // Before the node's first read the dot says nothing yet.
    val bar = if (node.state.isRead) node.bar else null
    val word = if (withWord && node.state.isRead) node.dotWord else null
    val description = listOfNotNull(t(R.string.node_tab_node), bar?.label).joinToString(", ")
    Row(
        Modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        StatusDot(bar?.health ?: Health.Off)
        word?.let {
            Spacer(Modifier.width(8.dp))
            FitText(it, MaterialTheme.typography.labelLarge, Modifier.clearAndSetSemantics {}, MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The strip of [notice]: what it is about, a line more, and its button. */
@Composable
fun TitleStrip(notice: TitleNotice, node: NodeModel, onSync: () -> Unit, onPage: (AppPage) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val quota = node.flipQuota
    val missing = quota?.missing ?: 0
    val (title, line, button) = when (notice) {
        TitleNotice.Validation -> Triple(t(R.string.profile_validation_now), node.state.status?.period?.let(::periodText), t(R.string.title_open))
        TitleNotice.Problem -> Triple(t(R.string.title_node_problem), node.bar.label, t(R.string.node_notice_view))
        TitleNotice.NoAccount -> Triple(t(R.string.title_no_account), t(R.string.title_no_account_line), t(R.string.title_start))
        TitleNotice.SyncOff -> Triple(t(R.string.title_node_off), t(R.string.title_node_off_line), t(R.string.title_turn_on))
        TitleNotice.Flips -> Triple(
            tp(R.plurals.menu_flips_missing, missing, missing),
            node.state.status?.let { parseValidationTime(it.nextValidation) }?.let { t(R.string.menu_validation, timeUntil(Instant.now(), it)) },
            if (quota?.canMake == true) t(R.string.profile_make_flip) else t(R.string.node_notice_view),
        )
    }
    val action = {
        when (notice) {
            TitleNotice.Validation -> context.startActivity(Intent(context, ValidationActivity::class.java))
            TitleNotice.Problem -> onPage(AppPage.Node)
            TitleNotice.NoAccount -> onPage(AppPage.Identity)
            TitleNotice.SyncOff -> onSync()
            TitleNotice.Flips -> if (quota?.canMake == true) context.startActivity(Intent(context, FlipActivity::class.java)) else onPage(AppPage.Identity)
        }
    }
    val (back, front) = when (notice) {
        TitleNotice.Validation -> colors.primaryContainer to colors.onPrimaryContainer
        TitleNotice.Problem, TitleNotice.Flips -> colors.errorContainer to colors.onErrorContainer
        TitleNotice.NoAccount, TitleNotice.SyncOff -> colors.surfaceContainerHighest to colors.onSurface
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(back)) {
        TextWithAction(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            action = { Button(onClick = action) { Text(button, maxLines = 1) } },
        ) {
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, color = front)
                line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = front, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
