package io.github.truongfelix.idenanode

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * What Social shows while a list loads for the first time with nothing in it: grey shapes of what comes, in place of
 * the "nothing here" lines, which would not be true yet. Only while something is really being read ([isFirstLoad]):
 * a node that is off, syncing or failing keeps its guide, its error or its empty line.
 */

/**
 * Whether an empty list of Social is one that loads: the scan kept on the phone is not read back yet ([restored]
 * false), or the scan runs and is not at the end of the history ([historyDone]). Not while the node is not [ready]
 * (off, syncing, in a validation), with "Scan blocks" off ([scanning]), when the last step [failed], nor while the
 * scan waits for the node's newest blocks ([waitsForBlocks]).
 */
fun isFirstLoad(
    restored: Boolean, ready: Boolean, scanning: Boolean, failed: Boolean, waitsForBlocks: Boolean, historyDone: Boolean,
): Boolean = !restored || ready && scanning && !failed && !waitsForBlocks && !historyDone

/**
 * Whether an empty conversations list is one that loads: the scan kept is not read back yet, or the node answers
 * ([answers]) and the account's messages were not looked for ([read]) in the scan ([hasScan]), or in the one that
 * [starts] now.
 */
fun isFirstChatLoad(restored: Boolean, answers: Boolean, failed: Boolean, read: Boolean, hasScan: Boolean, starts: Boolean): Boolean =
    !restored || answers && !failed && !read && (hasScan || starts)

/**
 * Grey shapes that pulse softly, still when the phone's animations are off; a screen reader finds one "Loading"
 * instead of each shape.
 */
@Composable
private fun Placeholder(modifier: Modifier = Modifier, spacing: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    val loading = t(R.string.social_scan_loading)
    val animated = remember { ValueAnimator.areAnimatorsEnabled() }
    val pulse = if (!animated) remember { mutableStateOf(1f) } else rememberInfiniteTransition(label = "placeholder").animateFloat(
        initialValue = 1f, targetValue = 0.45f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "placeholder",
    )
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = loading }.graphicsLayer { alpha = pulse.value },
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/** A grey bar as high as a text of [size], [share] of the width, or [width] wide. */
@Composable
private fun Bar(size: TextUnit, modifier: Modifier = Modifier, share: Float = 1f, width: Dp? = null) {
    val height = with(LocalDensity.current) { size.toDp() }
    Box(
        modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth(share)).height(height)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(4.dp)),
    )
}

/** A grey disc in place of an avatar. */
@Composable
private fun Disc(size: Dp) = Box(Modifier.size(size).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape))

/** The lines of a text, the last one shorter, on [lines] lines. */
@Composable
private fun TextBars(lines: Int) {
    repeat(lines) { Bar(14.sp, share = if (it == lines - 1) 0.6f else 1f) }
}

/** The actions under a post: like, answer, tip. */
@Composable
private fun ActionBars() {
    Row(Modifier.padding(top = 6.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) { repeat(3) { Bar(16.sp, width = 32.dp) } }
}

/** Posts of a feed ([PostCard]'s shape) that are not read yet. */
@Composable
fun FeedPlaceholder(modifier: Modifier = Modifier, posts: Int = 5) = Placeholder(modifier) {
    repeat(posts) { i ->
        if (i > 0) HorizontalDivider()
        Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Disc(32.dp)
                Bar(13.sp, share = 0.5f)
            }
            TextBars(if (i % 2 == 0) 3 else 2)
            ActionBars()
        }
    }
}

/** A thread that is not read yet: its post, then its replies. */
@Composable
fun ThreadPlaceholder(modifier: Modifier = Modifier) = Placeholder(modifier, spacing = 16.dp) {
    repeat(3) { i ->
        Column(Modifier.padding(start = if (i == 0) 0.dp else 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Disc(42.dp)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Bar(14.sp, share = 0.45f)
                    Bar(11.sp, share = 0.3f)
                }
            }
            TextBars(if (i == 0) 4 else 2)
            ActionBars()
        }
        if (i == 0) HorizontalDivider()
    }
}

/** The conversations ([MessagesList]'s rows) while the account's messages are first read. */
@Composable
fun ConversationsPlaceholder(modifier: Modifier = Modifier) = Placeholder(modifier, spacing = 20.dp) {
    repeat(6) { i ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Disc(44.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Bar(14.sp, share = if (i % 2 == 0) 0.45f else 0.6f)
                Bar(13.sp, share = if (i % 2 == 0) 0.9f else 0.75f)
            }
            Bar(11.sp, width = 28.dp)
        }
    }
}

/** The entries of the Activity (Notifications) while the first posts are read. */
@Composable
fun ActivityPlaceholder(modifier: Modifier = Modifier) = Placeholder(modifier, spacing = 8.dp) {
    repeat(4) {
        // The cards' outline: their own grey would hide the shapes.
        Column(
            Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardDefaults.shape).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Disc(32.dp)
                Bar(14.sp, share = 0.7f)
            }
            TextBars(2)
        }
    }
}

/** The identity's own profile before its address is known: the picture, the name, the counts, then posts. */
@Composable
fun ProfilePlaceholder(modifier: Modifier = Modifier) = Placeholder(modifier.padding(top = 8.dp), spacing = 10.dp) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Disc(72.dp)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Bar(11.sp, share = 0.8f)
            Bar(11.sp, share = 0.5f)
        }
    }
    Bar(20.sp, share = 0.5f)
    repeat(3) { Bar(14.sp, share = 0.75f - it * 0.1f) }
    repeat(2) {
        HorizontalDivider()
        TextBars(3)
        ActionBars()
    }
}

/** One line of a profile's header while the node is asked for it. */
@Composable
fun LinePlaceholder(modifier: Modifier = Modifier) = Placeholder(modifier.padding(vertical = 4.dp)) { Bar(14.sp, share = 0.65f) }
