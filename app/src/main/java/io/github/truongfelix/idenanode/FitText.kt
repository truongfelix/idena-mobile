package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow

/** The font's share that makes a line [needed] wide fit in [room]: 1 when it does already, at least [least]. */
fun fitScale(needed: Int, room: Int, least: Float = 0.5f): Float =
    // A little less than the exact share: the letters' widths are rounded up.
    if (needed <= room || needed <= 0) 1f else (room.toFloat() / needed * 0.97f).coerceIn(least, 1f)

/** [text] on one line, its letters smaller where the line is too narrow for it (a small phone, large fonts), never cut in half. */
@Composable
fun FitText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val needed = remember(text, style, measurer) { measurer.measure(text, style, maxLines = 1, softWrap = false).size.width }
        val scale = if (constraints.hasBoundedWidth) fitScale(needed, constraints.maxWidth) else 1f
        // Material's letter spacing is part of the width: it shrinks with the letters.
        val spacing = if (style.letterSpacing.isSp) style.letterSpacing * scale else style.letterSpacing
        Text(
            text,
            style = style.copy(fontSize = style.fontSize * scale, letterSpacing = spacing),
            color = color, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
    }
}
