package io.github.truongfelix.idenanode

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private fun stepNames() = listOf(t(R.string.ads_stage_draft), t(R.string.ads_step_review), t(R.string.ads_step_approved), t(R.string.ads_step_showing))

/**
 * Where an ad is on its way, as four circles on a line: a check for a step passed, a dot for the one it is at, a pause
 * for one that waits for its author, a cross for a review that did not approve it, an empty circle for what comes. The
 * steps' names stand under them unless the fonts are too large; the stage under it says the rest in words.
 */
@Composable
fun AdSteps(stage: AdStageKind, modifier: Modifier = Modifier) {
    val steps = adSteps(stage)
    val names = stepNames()
    val at = steps.indexOfFirst { it != AdStep.Done }
    val said = t(R.string.ads_step_of, at + 1, steps.size, names[at])
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = said }) {
        steps.forEachIndexed { i, step ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StepLine(if (i == 0) Color.Transparent else if (i <= at) colors.primary else colors.outlineVariant, Modifier.weight(1f))
                    StepMark(step)
                    StepLine(if (i == steps.lastIndex) Color.Transparent else if (i < at) colors.primary else colors.outlineVariant, Modifier.weight(1f))
                }
                if (!wideFonts()) {
                    Text(
                        names[i], style = MaterialTheme.typography.labelSmall, maxLines = 1,
                        fontWeight = if (i == at) FontWeight.Bold else FontWeight.Medium,
                        color = if (i == at) colors.onSurface else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepLine(color: Color, modifier: Modifier) = HorizontalDivider(modifier, thickness = 2.dp, color = color)

@Composable
private fun StepMark(step: AdStep) {
    val colors = MaterialTheme.colorScheme
    val (fill, edge) = when (step) {
        AdStep.Done -> colors.primary to colors.primary
        AdStep.Current, AdStep.Held -> Color.Transparent to colors.primary
        AdStep.Failed -> colors.error to colors.error
        AdStep.Next -> Color.Transparent to colors.outline
    }
    Surface(Modifier.size(22.dp), shape = CircleShape, color = fill, border = BorderStroke(2.dp, edge)) {
        Box(contentAlignment = Alignment.Center) {
            when (step) {
                AdStep.Done -> Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(16.dp), tint = colors.onPrimary)
                AdStep.Current -> Box(Modifier.size(10.dp).background(colors.primary, CircleShape))
                AdStep.Held -> Icon(AppIcons.Pause, contentDescription = null, Modifier.size(14.dp), tint = colors.primary)
                AdStep.Failed -> Icon(Icons.Filled.Close, contentDescription = null, Modifier.size(16.dp), tint = colors.onError)
                AdStep.Next -> {}
            }
        }
    }
}

/** My ads with none yet: the way of an ad and what each step costs in general, and the button that starts one ([onNew]). */
@Composable
fun NoAdsCard(onNew: () -> Unit) = PageCard {
    SectionTitle(t(R.string.ads_empty_title))
    QuietText(t(R.string.ads_empty_intro))
    val steps = listOf(
        t(R.string.ads_empty_draft) to t(R.string.ads_empty_draft_text),
        t(R.string.ads_empty_review) to t(R.string.ads_empty_review_text),
        t(R.string.ads_empty_show) to t(R.string.ads_empty_show_text),
    )
    steps.forEachIndexed { i, (title, text) ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${i + 1}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                QuietText(text)
            }
        }
    }
    QuietText(t(R.string.ads_empty_costs), style = MaterialTheme.typography.bodySmall)
    Button(onClick = onNew, modifier = Modifier.fillMaxWidth()) { Text(t(R.string.ads_empty_start)) }
}
