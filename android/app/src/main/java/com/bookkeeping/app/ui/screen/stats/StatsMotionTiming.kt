package com.bookkeeping.app.ui.screen.stats

/**
 * 统计页所有金额开始滚动的统一延迟。
 *
 * 切 Tab / 切月份时内容有 160ms 的滑入淡入（`StatsScreen` 里的 AnimatedContent：
 * slideInHorizontally(tween(160)) + fadeIn(tween(160))）。延迟必须**大于**这段
 * 过渡，否则数字会在页面还差一点没到位时就开始跑——视觉上就是「页面还在滑，
 * 数已经跳了」。原来取 120ms，比 160ms 短 40ms，正好落在滑动尾段里。
 *
 * 取 200ms：过渡 160ms 结束 + 40ms 缓冲，留一点「停稳」的呼吸。
 */
internal const val StatsAmountStartDelayMs = 200L
