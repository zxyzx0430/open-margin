package com.qingheng.app.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 筛选行右侧是否还有内容：直接决定渐隐显不显示。 */
class FilterRowFadePolicyTest {

    @Test
    fun fadeShowsOnlyWhileContentRemainsToTheRight() {
        assertTrue(FilterRowFadePolicy.showTrailingFade(valuePx = 0, maxValuePx = 120))
        assertTrue(FilterRowFadePolicy.showTrailingFade(valuePx = 119, maxValuePx = 120))
    }

    @Test
    fun fadeHidesAtTheRightEdge() {
        assertFalse(FilterRowFadePolicy.showTrailingFade(valuePx = 120, maxValuePx = 120))
    }

    @Test
    fun fadeHidesWhenEverythingFits() {
        assertFalse(FilterRowFadePolicy.showTrailingFade(valuePx = 0, maxValuePx = 0))
    }
}
