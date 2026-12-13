package com.qingheng.app.ui.components

/**
 * 首页筛选行右侧渐隐的显示条件。
 *
 * 只有横向还能继续往右滚（视图区右边界之外还有内容）时才显示；
 * 滚到最右端（value == maxValue）或内容本来就装得下（maxValue == 0）时隐藏。
 *
 * 纯整数判断，不依赖 Compose，JVM 单测可以直接钉住边界。
 */
internal object FilterRowFadePolicy {
    fun showTrailingFade(valuePx: Int, maxValuePx: Int): Boolean = valuePx < maxValuePx
}
