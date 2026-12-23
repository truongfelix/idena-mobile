package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant

/** The History's validations: what the known ones add up to, then each one, the report of the epoch [open] unfolded. */
internal fun LazyListScope.ceremonies(history: IdentityHistory, open: Int?, onOpen: (Int) -> Unit) {
    if (!history.ceremoniesComplete) item { Note(t(R.string.wallet_history_finding)) }
    if (history.ceremonies.isEmpty()) {
        if (history.ceremoniesComplete) item { EmptyNote(t(R.string.wallet_history_no_validation)) }
    } else {
        item { SummaryCard(ceremonySummary(history.ceremonies)) }
    }
    items(history.ceremonies, key = { it.epoch }) { row -> CeremonyCard(row, expanded = open == row.epoch) { onOpen(row.epoch) } }
    item {
        LearnMore(t(R.string.wallet_history_ceremonies_note), t(R.string.wallet_history_ceremonies_note_more), title = t(R.string.wallet_history_tab_ceremonies), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "87%", rounded down; null out of nothing. */
private fun share(points: Double, flips: Int): String? = if (flips > 0) percent(points / flips) else null

private fun points(value: Double): String = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

/** [points] of [flips] with the share, as every score is written. */
private fun score(points: Double, flips: Int): String =
    share(points, flips)?.let { t(R.string.wallet_history_score_share, points(points), flips, it) } ?: t(R.string.wallet_history_score_none)

/** What the validations listed add up to: only the lines the node knows something for, each saying over how many. */
@Composable
private fun SummaryCard(sum: CeremonySummary) {
    if (sum.known == 0 && sum.scored == 0 && sum.reports == 0) return
    PageCard {
        SectionTitle(t(R.string.wallet_history_summary))
        if (sum.known > 0) PageLine(t(R.string.wallet_history_validated), t(R.string.wallet_history_n_of_m, sum.validated, sum.known))
        if (sum.scored > 0) PageLine(t(R.string.wallet_history_summary_score), score(sum.points, sum.flips))
        if (sum.reports > 0) {
            PageLine(t(R.string.wallet_history_summary_rewards), idna(sum.earned.toPlainString()))
            if (sum.toPool.signum() > 0) PageLine(t(R.string.wallet_history_summary_to_pool), idna(sum.toPool.toPlainString()))
            val missed = sum.missed?.takeIf { it.signum() > 0 }?.let { idna(it.toPlainString()) }
            when {
                missed != null -> PageLine(t(R.string.wallet_history_summary_missed), if (sum.missedMore) t(R.string.wallet_history_at_least, missed) else missed)
                sum.missedMore -> PageLine(t(R.string.wallet_history_summary_missed), t(R.string.wallet_history_amount_unknown))
            }
        }
        val over = buildList {
            if (sum.known > 0) add(tp(R.plurals.wallet_history_over_results, sum.known, sum.known))
            if (sum.scored > 0) add(tp(R.plurals.wallet_history_over_scores, sum.scored, sum.scored))
            if (sum.reports > 0) add(tp(R.plurals.wallet_history_over_reports, sum.reports, sum.reports))
        }
        Note(t(R.string.wallet_history_summary_note, over.joinToString(", ")))
    }
}

@Composable
private fun outcomeText(row: CeremonyRow): Pair<String, Color> {
    val palette = statusPalette()
    return when (row.outcome) {
        CeremonyOutcome.Validated -> (row.state?.let { identityStatus(it) } ?: t(R.string.wallet_history_validated)) to palette(row.state ?: "Verified")
        CeremonyOutcome.NotValidated -> (row.state?.let { identityStatus(it) } ?: t(R.string.wallet_history_not_validated)) to MaterialTheme.colorScheme.error
        CeremonyOutcome.NoIdentity -> t(R.string.wallet_history_no_identity) to MaterialTheme.colorScheme.onSurfaceVariant
        CeremonyOutcome.Failed -> t(R.string.wallet_history_failed) to MaterialTheme.colorScheme.error
        CeremonyOutcome.Unknown -> t(R.string.wallet_history_unknown) to MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
private fun CeremonyCard(row: CeremonyRow, expanded: Boolean, onClick: () -> Unit) {
    val report = row.report
    // A screen reader says whether the report is unfolded.
    val folds = if (report == null) Modifier else Modifier.semantics { if (expanded) collapse { onClick(); true } else expand { onClick(); true } }
    AppCard(Modifier.fillMaxWidth().then(folds), onClick = onClick.takeIf { report != null }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t(R.string.wallet_history_epoch, row.shownEpoch), style = MaterialTheme.typography.titleSmall)
                    row.time?.let { Note(dayFormat.format(Instant.ofEpochSecond(it))) }
                }
                if (report != null) Icon(if (expanded) AppIcons.Fold else AppIcons.Unfold, contentDescription = null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val (text, color) = outcomeText(row)
            val change = if (row.prevState != null && row.state != null && row.prevState != row.state) "${identityStatus(row.prevState)} → " else ""
            Text(change + text, color = color, style = MaterialTheme.typography.bodyMedium)
            val details = buildList {
                row.score?.let { add(t(R.string.wallet_history_score, points(it.first), it.second)) }
                if (row.flips > 0) add(t(R.string.wallet_history_flips, row.flips))
                // With a report, its own lines tell what became of the answers.
                if (report == null) when {
                    row.shortAnswersSent && row.longAnswersSent -> add(t(R.string.wallet_history_both_answers))
                    row.shortAnswersSent -> add(t(R.string.wallet_history_short_answers))
                    row.longAnswersSent -> add(t(R.string.wallet_history_long_answers))
                }
            }
            if (details.isNotEmpty()) Note(details.joinToString(" · "))
            if (report != null && !expanded) {
                val missed = report.missedRewards
                val earned = idna(report.earned.toPlainString())
                Note(
                    when {
                        missed.signum() > 0 -> t(if (report.missedMore) R.string.wallet_history_rewards_missed_least else R.string.wallet_history_rewards_missed, earned, amount(missed))
                        report.missedMore -> t(R.string.wallet_history_rewards_missed_unknown, earned)
                        else -> t(R.string.wallet_history_rewards, earned)
                    },
                )
            }
            if (report != null && expanded) ReportDetails(report)
        }
    }
}

/** The report of a validation: what went wrong first, then the sessions, then each reward earned and lost. */
@Composable
private fun ReportDetails(report: ValidationReport) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        if (!report.participated) {
            Note(t(R.string.wallet_history_not_candidate))
            return@Column
        }
        if (report.missed) Problem(t(R.string.wallet_history_validation_missed))
        if (!report.approved && !report.missed) Problem(t(R.string.wallet_history_not_approved))
        if (report.penalized) Problem(penaltyText(report.penaltyReason)?.let { t(R.string.wallet_history_penalized_reason, it) } ?: t(R.string.wallet_history_penalized))
        if (report.wrongGrades) Problem(t(R.string.wallet_history_wrong_grades))
        Text(t(R.string.wallet_history_answers_title), style = MaterialTheme.typography.titleSmall)
        PageLine(t(R.string.wallet_history_short), score(report.shortPoints, report.shortFlips))
        PageLine(t(R.string.wallet_history_long), score(report.longPoints, report.longFlips))
        PageLine(t(R.string.wallet_history_answers_given), t(R.string.wallet_history_answers_short_long, report.shortAnswers, report.longAnswers))
        PageLine(t(R.string.wallet_history_flips_made), report.madeFlips.toString())
        Text(t(R.string.wallet_history_rewards_title), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleSmall)
        val lines = report.rewards.filter { it.earned.signum() != 0 || (it.missed?.signum() ?: 0) != 0 || it.lostUnknown }
        if (lines.isEmpty()) Note(t(R.string.wallet_history_no_reward))
        lines.forEach { RewardRow(it) }
        if (lines.size > 1) {
            HorizontalDivider()
            PageLine(t(R.string.wallet_history_total), amount(report.earned))
        }
        report.delegatee?.let { Note(t(R.string.wallet_history_pool_paid, idna(report.delegated.toPlainString()), shortAddress(it))) }
    }
}

@Composable
private fun Problem(text: String) = Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)

/** One kind of reward: what it earned, and under it what was lost and why, as far as the node tells. */
@Composable
private fun RewardRow(line: RewardLine) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        PageLine(line.kind, amount(line.earned))
        val reason = line.reason.ifEmpty { null }?.let { missedReason(it) }
        val missed = line.missed
        val lost = when {
            missed != null && missed.signum() > 0 -> if (reason != null) t(R.string.wallet_history_lost_reason, amount(missed), reason) else t(R.string.wallet_history_lost, amount(missed))
            line.lostUnknown && reason != null -> t(R.string.wallet_history_lost_unknown, reason)
            else -> null
        }
        lost?.let { Note(it) }
    }
}
