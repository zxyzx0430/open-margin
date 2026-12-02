package com.bookkeeping.app.ui.screen.stats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView

/**
 * 「滚动到看得见了再播动画」。
 *
 * 统计页是一屏长列表，如果动画在组合时就开始，用户在顶部时下面几张卡已经播完，
 * 等滚到那里只剩一个静止的终值——等于白做了动效。这里用卡片在窗口中的实际位置
 * 判断是否进入视口，进过一次就置为 true 并保持，避免来回滚动反复重播。
 *
 * 为什么不用 LazyListState.visibleItemsInfo：统计页的内容装在单个 LazyColumn item 里，
 * 拿不到卡片级别的可见性；而 onGloballyPositioned 在滚动导致位置变化时会被回调，
 * 不依赖容器类型，卡片自身就能判断。
 *
 * @return first = 要挂到卡片根布局上的 Modifier，second = 是否已进入过视口。
 */
@Composable
fun rememberViewportReveal(): Pair<Modifier, Boolean> {
    var revealed by remember { mutableStateOf(false) }
    val view = LocalView.current

    // 按 view 记忆，避免每次重组都生成新的 onGloballyPositioned 导致重复测量。
    val modifier = remember(view) {
        Modifier.onGloballyPositioned { coordinates ->
            if (revealed) return@onGloballyPositioned
            val bounds = coordinates.boundsInWindow()
            // view.height 在首帧可能还是 0，兜底用 1 保证「已经露头」也能判定为可见。
            val viewportHeight = maxOf(view.height, 1).toFloat()
            // 只要和视口有交集就算可见，不强求完全露出：用户已经能看到这张卡了。
            if (bounds.bottom > 0f && bounds.top < viewportHeight) {
                revealed = true
            }
        }
    }

    return modifier to revealed
}
