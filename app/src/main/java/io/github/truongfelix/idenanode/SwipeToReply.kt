package io.github.truongfelix.idenanode

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** How far a message is swiped before letting it go answers it, and how far it follows the finger. */
private val REPLY_AT = 56.dp
private val FARTHEST = 80.dp

/**
 * [content], a message, that a swipe to the right answers ([onReply]; null: it cannot be answered, and does not move). A
 * swipe to the left is left to the screen, whose menu it opens. The long press offers the same: the swipe is only faster.
 */
@Composable
fun SwipeToReply(onReply: (() -> Unit)?, content: @Composable () -> Unit) {
    // One layout for both: a message that can be answered or not from one moment to the next keeps its state (a picture shown).
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reply by rememberUpdatedState(onReply)
    var dragged by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxWidth().pointerInput(Unit) {
            val far = FARTHEST.toPx()
            val enough = REPLY_AT.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (reply == null) return@awaitEachGesture
                // Only a swipe to the right is taken: any other stays with what is around.
                val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                    if (over > 0) {
                        change.consume()
                        dragged = over
                    }
                } ?: return@awaitEachGesture
                val ended = horizontalDrag(start.id) { change ->
                    val before = dragged
                    dragged = (dragged + change.positionChange().x).coerceIn(0f, far)
                    if (before < enough && dragged >= enough) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    change.consume()
                }
                if (ended && dragged >= enough) reply?.invoke()
                scope.launch { Animatable(dragged).animateTo(0f) { dragged = value } }
            }
        },
    ) {
        Icon(
            painterResource(R.drawable.ic_reply), contentDescription = null,
            Modifier.align(Alignment.CenterStart).padding(start = 8.dp).size(24.dp).graphicsLayer { alpha = (dragged / REPLY_AT.toPx()).coerceIn(0f, 1f) },
            tint = MaterialTheme.colorScheme.primary,
        )
        Box(Modifier.offset { IntOffset(dragged.roundToInt(), 0) }) { content() }
    }
}
