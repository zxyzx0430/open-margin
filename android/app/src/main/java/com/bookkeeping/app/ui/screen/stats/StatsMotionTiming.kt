package com.bookkeeping.app.ui.screen.stats

/**
 * 统计页所有金额开始滚动的统一延迟。
 *
 * 切 Tab / 切月份时内容有约 160ms 的滑入淡入，金额若同时开滚，看起来像
 * 「页面还没停稳、数字先跑了」。全页统一用同一个延迟，保证同一屏里的
 * 金额是「一起开始、一起结束」，不会出现有的已经跑完、有的还在数。
 */
internal const val StatsAmountStartDelayMs = 200L
