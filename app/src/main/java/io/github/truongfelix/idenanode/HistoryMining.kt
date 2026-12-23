package io.github.truongfelix.idenanode

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** The most epochs the chart shows: more would leave bars too thin to tap. */
private const val CHART_EPOCHS = 20

/**
 * The chart's columns, the oldest first: every epoch from the newest of [rows] back, at most [most], null for one
 * without a record. Empty with fewer than two records or nothing but zeros: the total says it all then.
 */
fun chartEpochs(rows: List<MiningRow>, most: Int = CHART_EPOCHS): List<Pair<Int, MiningRow?>> {
    val newest = rows.maxOfOrNull { it.epoch } ?: return emptyList()
    val byEpoch = rows.filter { it.epoch > newest - most }.associateBy { it.epoch }
    if (byEpoch.size < 2 || byEpoch.values.all { it.total.signum() == 0 }) return emptyList()
    return (byEpoch.keys.min()..newest).map { it to byEpoch[it] }
}

/** The values of the chart's lines: round, evenly spaced, 0 among them, from under the least to over the most of [values]. */
fun chartLines(values: List<Double>): List<Double> {
    val low = minOf(0.0, values.minOrNull() ?: 0.0)
    val high = maxOf(0.0, values.maxOrNull() ?: 0.0)
    if (high - low <= 0.0) return listOf(0.0)
    val rough = (high - low) / 3
    val unit = 10.0.pow(floor(log10(rough)))
    val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * unit >= rough * 0.999 } * unit
    return (floor(low / step + 1e-9).toInt()..ceil(high / step - 1e-9).toInt()).map { it * step }
}

/** The History's mining: the totals, a chart of the last epochs, then each epoch. */
internal fun LazyListScope.mining(history: IdentityHistory, picked: Int?, onPick: (Int) -> Unit) {
    val rows = history.mining
    if (rows.isEmpty()) {
        item { EmptyNote(t(R.string.wallet_history_no_mining)) }
        return
    }
    item {
        PageCard {
            PageLine(t(R.string.wallet_history_total), idna(rows.fold(BigDecimal.ZERO) { sum, row -> sum + row.total }.toPlainString()))
            PageLine(t(R.string.wallet_history_proposed), rows.sumOf { it.proposedBlocks }.toString())
            PageLine(t(R.string.wallet_history_committee), rows.sumOf { it.committeeBlocks }.toString())
            val burnt = rows.fold(BigDecimal.ZERO) { sum, row -> sum + row.penaltyBurnt }
            if (burnt.signum() > 0) PageLine(t(R.string.wallet_history_penalties), "-" + idna(burnt.toPlainString()), MaterialTheme.colorScheme.error)
            Note(if (rows.any { it.epoch == history.epoch }) t(R.string.wallet_history_current_epoch, history.epoch) else t(R.string.wallet_history_recorded_only))
        }
    }
    val columns = chartEpochs(rows)
    if (columns.isNotEmpty()) item { MiningChart(columns, history.epoch, picked, onPick) }
    items(rows, key = { it.epoch }) { row -> MiningCard(row) }
}

@Composable
private fun MiningCard(row: MiningRow) {
    PageCard {
        Row {
            Text(t(R.string.wallet_history_epoch, row.epoch), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            Text(idna(row.total.toPlainString()), style = MaterialTheme.typography.titleSmall)
        }
        Note(t(R.string.wallet_history_proposed_line, row.proposedBlocks, amount(row.proposerReward)))
        Note(t(R.string.wallet_history_committee_line, row.committeeBlocks, amount(row.committeeReward)))
        if (row.penaltyBurnt.signum() > 0) {
            Text(t(R.string.wallet_history_burnt, amount(row.penaltyBurnt)), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The bars: the app's blue; in the dark theme Idena's own, since the pale one of its texts shines as a surface. */
@Composable
private fun barColor(): Color = if (isSystemInDarkTheme()) Color(0xFF578FFF) else MaterialTheme.colorScheme.primary

/**
 * The total of each epoch as a bar, under the zero line when the penalties took more than was earned. A tap picks an
 * epoch, whose total is written above; at first the newest. A screen reader hears what the chart shows as a whole, and
 * finds each epoch in the cards under it.
 */
@Composable
private fun MiningChart(columns: List<Pair<Int, MiningRow?>>, current: Int, picked: Int?, onPick: (Int) -> Unit) {
    val values = columns.map { it.second?.total?.toDouble() }
    val lines = remember(columns) { chartLines(values.filterNotNull()) }
    val chosen = columns.firstOrNull { it.first == picked } ?: columns.last()
    val best = columns.mapNotNull { it.second }.maxBy { it.total }
    val worst = columns.mapNotNull { it.second }.minBy { it.total }
    val said = t(
        R.string.wallet_history_chart_said, columns.first().first, columns.last().first,
        best.epoch, idna(best.total.toPlainString()), worst.epoch, idna(worst.total.toPlainString()),
    )
    val bar = barColor()
    val band = MaterialTheme.colorScheme.surfaceContainerHighest
    val line = MaterialTheme.colorScheme.outlineVariant
    val zero = MaterialTheme.colorScheme.outline
    val style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val names = lines.map { measurer.measure(amount(BigDecimal(it).setScale(6, java.math.RoundingMode.HALF_UP)), style, maxLines = 1) }
    val firstEpoch = measurer.measure(columns.first().first.toString(), style, maxLines = 1)
    val lastEpoch = measurer.measure(columns.last().first.toString(), style, maxLines = 1)
    val density = LocalDensity.current
    val left = names.maxOf { it.size.width } + with(density) { 8.dp.toPx() }
    val pick by rememberUpdatedState(onPick)
    PageCard {
        SectionTitle(t(R.string.wallet_history_chart_title))
        val total = chosen.second?.total
        Text(
            if (total == null) t(R.string.wallet_history_chart_nothing, chosen.first) else t(R.string.wallet_history_chart_epoch, chosen.first, idna(total.toPlainString())),
            style = MaterialTheme.typography.bodyMedium,
        )
        Canvas(
            Modifier.fillMaxWidth().height(180.dp).semantics { contentDescription = said }.pointerInput(columns, left) {
                detectTapGestures { at ->
                    val slot = (size.width - left) / columns.size
                    if (at.x >= left) columns.getOrNull(((at.x - left) / slot).toInt())?.let { pick(it.first) }
                }
            },
        ) {
            val textHeight = names.first().size.height.toFloat()
            val top = textHeight / 2
            val bottom = size.height - textHeight - 8.dp.toPx()
            val span = (lines.last() - lines.first()).takeIf { it > 0 } ?: 1.0
            fun y(value: Double) = (bottom - (value - lines.first()) / span * (bottom - top)).toFloat()
            val slot = (size.width - left) / columns.size
            val at = columns.indexOf(chosen)
            drawRoundRect(band, Offset(left + slot * at, top), Size(slot, bottom - top), CornerRadius(4.dp.toPx()))
            lines.forEachIndexed { i, value ->
                drawLine(if (value == 0.0) zero else line, Offset(left, y(value)), Offset(size.width, y(value)), 1.dp.toPx())
                drawText(names[i], topLeft = Offset(left - 8.dp.toPx() - names[i].size.width, y(value) - names[i].size.height / 2f))
            }
            val width = minOf(24.dp.toPx(), maxOf(slot - 2.dp.toPx(), slot * 0.6f))
            columns.forEachIndexed { i, (epoch, _) ->
                val value = values[i]?.takeIf { it != 0.0 } ?: return@forEachIndexed
                val x = left + slot * i + (slot - width) / 2
                // The least one can see: a small total is not none.
                val height = maxOf(kotlin.math.abs(y(value) - y(0.0)), 2.dp.toPx())
                val round = CornerRadius(minOf(4.dp.toPx(), height, width / 2))
                val flat = CornerRadius.Zero
                val rect = if (value > 0) Rect(x, y(0.0) - height, x + width, y(0.0)) else Rect(x, y(0.0), x + width, y(0.0) + height)
                val shape = if (value > 0) RoundRect(rect, round, round, flat, flat) else RoundRect(rect, flat, flat, round, round)
                // The current epoch is not over: paler, as the note under the totals says.
                drawPath(Path().apply { addRoundRect(shape) }, bar, alpha = if (epoch == current) 0.55f else 1f)
            }
            val low = size.height - firstEpoch.size.height
            fun under(i: Int, width: Int) = (left + slot * (i + 0.5f) - width / 2f).coerceIn(left, size.width - width)
            drawText(firstEpoch, topLeft = Offset(under(0, firstEpoch.size.width), low))
            if (columns.size > 1) drawText(lastEpoch, topLeft = Offset(under(columns.lastIndex, lastEpoch.size.width), low))
        }
        Note(if (columns.last().first == current) t(R.string.wallet_history_chart_note_current) else t(R.string.wallet_history_chart_note))
    }
}
