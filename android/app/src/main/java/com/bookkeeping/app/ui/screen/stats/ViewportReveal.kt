package com.bookkeeping.app.ui.screen.stats

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.flow.first

/**
 * 统计页的滚动状态。卡片靠它判断「现在该不该开始播动画」。
 *
 * 传 null 表示页面没有可感知的滚动容器，卡片进入视口就直接播。
 */
val LocalStatsListState: ProvidableCompositionLocal<LazyListState?> =
    compositionLocalOf { null }

/**
 * 「滚到看得见了、并且滚动停下来了，再播动画」。
 *
 * 为什么必须等滚动停止：手指或惯性还在滑的时候，卡片同时在长条、滚数字，
 * 两种位移叠在一起会让人误以为掉帧。把入场动画推到滚动停下之后，
 * 滑动过程只剩纯粹的位移，停下来卡片再依次长出来，手感反而更利落。
 *
 * 为什么不用 LazyListState.visibleItemsInfo：统计页内容装在单个 LazyColumn item 里，
 * 拿不到卡片级别的可见性；而 onGloballyPositioned 在滚动导致位置变化时会被回调，
 * 卡片自身就能判断。
 *
 * @return first = 要挂到卡片根布局上的 Modifier，second = 是否可以开始播动画。
 */
@Composable
fun rememberViewportReveal(): Pair<Modifier, Boolean> {
    var intersecting by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    val view = LocalView.current
    val listState = LocalStatsListState.current

    // 按 view 记忆，避免每次重组都生成新的 onGloballyPositioned 导致重复测量。
    val modifier = remember(view) {
        Modifier.onGloballyPositioned { coordinates ->
            if (intersecting) return@onGloballyPositioned
            val bounds = coordinates.boundsInWindow()
            // view.height 在首帧可能还是 0，兜底用 1 保证「已经露头」也能判定为可见。
            val viewportHeight = maxOf(view.height, 1).toFloat()
            // 只要和视口有交集就算可见，不强求完全露出：用户已经能看到这张卡了。
            if (bounds.bottom > 0f && bounds.top < viewportHeight) {
                intersecting = true
            }
        }
    }

    LaunchedEffect(intersecting, listState) {
        if (!intersecting) return@LaunchedEffect
        if (listState == null) {
            revealed = true
            return@LaunchedEffect
        }
        // 已经停下就立刻放行；正在滑就等这次惯性结束再长出来。
        snapshotFlow { listState.isScrollInProgress }.first { !it }
        revealed = true
    }

    // A card only enters once per composition. Stop receiving position callbacks
    // once it has intersected, including while its existing fling gate is pending.
    return (if (intersecting) Modifier else modifier) to revealed
}
