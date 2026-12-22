package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit

/** The font's share that makes a line [needed] wide fit in [room]: 1 when it does already, at least [least]. */
fun fitScale(needed: Int, room: Int, least: Float = 0.5f): Float =
    // A little less than the exact share: the letters' widths are rounded up.
    if (needed <= room || needed <= 0) 1f else (room.toFloat() / needed * 0.97f).coerceIn(least, 1f)

/**
 * [text] on one line, its letters smaller where the line is too narrow for it (a small phone, large fonts), never cut in half.
 * Texts side by side with the same room keep one size: each is given them all ([beside]).
 */
@Composable
fun FitText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified, beside: List<String> = emptyList()) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val needed = remember(text, beside, style, measurer) { (beside + text).maxOf { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width } }
        val scale = if (constraints.hasBoundedWidth) fitScale(needed, constraints.maxWidth) else 1f
        // In pixels: Android 14 makes large texts grow less than small ones, so half the size is not half the width. The
        // letter spacing is part of the width and shrinks with the letters.
        fun TextUnit.shrunk() = if (isSp) with(density) { (toPx() * scale).toSp() } else this
        Text(
            text,
            style = style.copy(fontSize = style.fontSize.shrunk(), letterSpacing = style.letterSpacing.shrunk()),
            color = color, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
    }
}
