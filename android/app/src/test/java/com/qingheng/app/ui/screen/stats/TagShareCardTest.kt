package com.qingheng.app.ui.screen.stats

import com.qingheng.app.data.tag.TagSummaryRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TagShareCardTest {

    @Test
    fun percentagesUseTheTagTotalAsDenominatorAndSumToOneHundredPercent() {
        val share = tagShareStats(
            listOf(
                TagSummaryRow(name = "出差", totalCents = 3_000L, count = 2),
                TagSummaryRow(name = "报销", totalCents = 1_000L, count = 1),
                TagSummaryRow(name = "团建", totalCents = 0L, count = 0),
            ),
        )

        assertEquals(4_000L, share.sumOf { it.totalCents })
        assertEquals(0.75f, share[0].percentage, 0.0001f)
        assertEquals(0.25f, share[1].percentage, 0.0001f)
        assertEquals(0f, share[2].percentage, 0.0001f)
        assertEquals(1f, share.map { it.percentage }.sum(), 0.0001f)
    }

    @Test
    fun aBillWithTwoTagsKeepsItsFullAmountUnderEachTag() {
        // summarize 的结果里，一笔 30 元挂两个标签会各记 30 元；
        // 环图分母必须跟着变成 60 元，这样两段各 50%，而不是各 100%。
        val share = tagShareStats(
            listOf(
                TagSummaryRow(name = "出差", totalCents = 3_000L, count = 1),
                TagSummaryRow(name = "报销", totalCents = 3_000L, count = 1),
            ),
        )

        assertEquals(6_000L, share.sumOf { it.totalCents })
        assertEquals(0.5f, share[0].percentage, 0.0001f)
        assertEquals(0.5f, share[1].percentage, 0.0001f)
    }

    @Test
    fun emptySummaryProducesNoSlices() {
        assertTrue(tagShareStats(emptyList()).isEmpty())
    }
}
