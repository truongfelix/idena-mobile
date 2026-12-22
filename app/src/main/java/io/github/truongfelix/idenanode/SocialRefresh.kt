package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay

/** The least time (ms) the indicator of a pull turns. */
private const val MIN_TURNING = 600L

/**
 * A list of Social ([list]) that a pull at its top reads again at once ([onRefresh]), the round indicator turning
 * while it is read ([refreshing]), [indicatorTop] pixels under the top (under the feed's sliding header). Only a
 * vertical drag the list leaves unused pulls: the chips' rows and the panel's swipe keep theirs. What the read adds
 * above the first item then shows, unless the list was scrolled meanwhile.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    list: LazyListState,
    modifier: Modifier = Modifier,
    indicatorTop: () -> Int = { 0 },
    content: @Composable () -> Unit,
) {
    val state = rememberPullToRefreshState()
    // The first item when the list was pulled: the list stays on it when others come above.
    var pulledAt by remember { mutableStateOf<Any?>(null) }
    // A read can end before the next frame (the node off, nothing new): the box would never see it and keep its
    // indicator down, so each pull turns for a moment.
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(held) {
        if (!held) return@LaunchedEffect
        delay(MIN_TURNING)
        held = false
    }
    val turning = refreshing || held
    LaunchedEffect(turning) {
        if (turning) return@LaunchedEffect
        if (pulledAt != null && list.firstVisibleItemScrollOffset == 0 && list.firstKey() == pulledAt) list.scrollToItem(0)
        pulledAt = null
    }
    PullToRefreshBox(
        isRefreshing = turning,
        onRefresh = {
            pulledAt = list.firstKey()
            held = true
            onRefresh()
        },
        modifier = modifier,
        state = state,
        indicator = {
            Box(Modifier.align(Alignment.TopCenter).offset { IntOffset(0, indicatorTop()) }) { Indicator(state, turning) }
        },
    ) { content() }
}

/** The key of the first item under the list's top padding. */
private fun LazyListState.firstKey(): Any? = layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex }?.key
