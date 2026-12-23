package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/*
 * The results of a practice validation: what each session gave, then its flips with their pictures, the right story
 * beside the one chosen, so that a mistake can be seen and not only counted.
 */

/** A flip's picture opened full screen. */
private class OpenedPicture(val flip: Flip, val image: Int)

/** The results, on the flips [FlipResult.toReview] first when there are any; "Practice again" stays at the foot. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PracticeResultsScreen(practice: Practice, short: Answers, long: Answers, onAgain: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val shortResults = remember(practice, short) { practiceResults(practice.short, short, withKeywords = false) }
    val longResults = remember(practice, long) { practiceResults(practice.long, long, withKeywords = true) }
    val all = shortResults + longResults
    val missed = all.count { it.toReview }
    var onlyMissed by remember(practice) { mutableStateOf(missed > 0) }
    var opened by remember { mutableStateOf<OpenedPicture?>(null) }

    ScreenFrame(t(R.string.ceremony_results_title), onClose, modifier, closes = true) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                PageCard {
                    val solvable = longResults.filter { it.story != null }
                    val toReport = longResults.filter { it.story == null }
                    PageLine(t(R.string.validation_short_session), t(R.string.ceremony_stories_right, shortResults.count { it.story == StoryResult.Right }, shortResults.size))
                    PageLine(t(R.string.validation_long_session), t(R.string.ceremony_stories_right, solvable.count { it.story == StoryResult.Right }, solvable.size))
                    PageLine(
                        t(R.string.ceremony_reports),
                        t(R.string.ceremony_reports_result, toReport.count { it.check == CheckResult.Reported }, toReport.size, long.reportsAllowed),
                    )
                }
            }
            item {
                if (missed == 0) {
                    QuietText(t(R.string.ceremony_nothing_missed))
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = onlyMissed, onClick = { onlyMissed = true }, label = { Text(t(R.string.ceremony_to_review, missed)) })
                        FilterChip(selected = !onlyMissed, onClick = { onlyMissed = false }, label = { Text(t(R.string.ceremony_all_flips, all.size)) })
                    }
                }
            }
            for ((title, results) in listOf(R.string.validation_short_session to shortResults, R.string.validation_long_session to longResults)) {
                val shown = if (onlyMissed) results.filter { it.toReview } else results
                if (shown.isEmpty()) continue
                item(key = title) { SectionTitle(t(title)) }
                items(shown, key = { "$title/${it.number}" }) { result ->
                    FlipResultCard(result) { opened = OpenedPicture(result.practice.flip, it) }
                }
            }
        }
        Button(onClick = onAgain, Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text(t(R.string.ceremony_practice_again), textAlign = TextAlign.Center) }
    }
    opened?.let { ZoomedImage(it.flip, it.image) { opened = null } }
}

/** A flip: its words, how its story and its keywords were judged, and its pictures in the right order and in the chosen one. */
@Composable
private fun FlipResultCard(result: FlipResult, onPicture: (Int) -> Unit) {
    val flip = result.practice.flip
    PageCard {
        Text(
            t(R.string.ceremony_flip_title, result.number, flip.keywords.joinToString(", ") { it.name }),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (result.story) {
                StoryResult.Right -> Verdict(true, t(R.string.ceremony_story_right))
                StoryResult.Wrong -> Verdict(false, t(R.string.ceremony_story_wrong))
                StoryResult.NotSolved -> Verdict(false, t(R.string.ceremony_story_not_solved))
                null -> {}
            }
            when (result.check) {
                CheckResult.Approved -> Verdict(true, t(R.string.ceremony_approved_ok))
                CheckResult.Reported -> Verdict(true, t(R.string.ceremony_reported_ok))
                CheckResult.ShouldApprove -> Verdict(false, t(R.string.ceremony_good_flip_approve))
                CheckResult.ShouldReport -> Verdict(false, t(R.string.ceremony_to_report))
                CheckResult.NotChecked -> Verdict(false, t(R.string.ceremony_keywords_not_checked))
                CheckResult.NoReportLeft -> VerdictLine(Icons.Outlined.Info, MaterialTheme.colorScheme.onSurfaceVariant, t(R.string.ceremony_no_report_left))
                null -> {}
            }
            if (result.best) VerdictLine(Icons.Filled.Star, MaterialTheme.colorScheme.onSurfaceVariant, t(R.string.ceremony_your_best))
        }
        if (result.story == null) QuietText(t(R.string.ceremony_report_reason, reportReasonText(result.practice.reportReason)))
        // A flip to report has no right story: its pictures only.
        val right = if (result.story == null) null else t(R.string.ceremony_right_story)
        StoryStrip(flip, result.practice.answer, right, onPicture)
        if (result.story == StoryResult.Wrong) StoryStrip(flip, result.choice, t(R.string.ceremony_your_story), onPicture)
    }
}

@Composable
private fun Verdict(good: Boolean, text: String) =
    VerdictLine(if (good) Icons.Filled.Check else Icons.Filled.Close, (if (good) Health.Good else Health.Bad).color(), text)

@Composable
private fun VerdictLine(icon: ImageVector, color: Color, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, contentDescription = null, Modifier.size(20.dp), tint = color)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

/** The four pictures of the story of [side], first to last, under its [title]; a tap opens one full screen. */
@Composable
private fun StoryStrip(flip: Flip, side: Choice, title: String?, onPicture: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        title?.let { QuietText(it, style = MaterialTheme.typography.labelMedium) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            flip.order(side).forEachIndexed { i, image ->
                OpenedImage(flip, image, i + 1, title, Modifier.weight(1f).aspectRatio(1f).clip(MaterialTheme.shapes.extraSmall)) { onPicture(image) }
            }
        }
    }
}
