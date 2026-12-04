package com.qingheng.app.ui.screen.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LedgerHeaderLayoutTest {

    @Test
    fun `duplicates index equals the number of rendered header sections`() {
        val layout = ledgerHeaderLayout(
            showStatusRow = true,
            hasSiteUpdateBanner = true,
            hasCaptureReviewSection = true,
        )
        assertEquals(
            listOf(
                "period",
                "summary",
                "status",
                "site_update_banner",
                "capture_review",
                "search",
                "filters",
            ),
            layout.keys,
        )
        // The index is the rendered list's size, not a separately maintained count.
        assertEquals(layout.keys.size, layout.duplicatesIndex)
        assertEquals(layout.keys.size, layout.dayGroupsStartIndex(hasDuplicates = false))
        assertEquals(layout.keys.size + 1, layout.dayGroupsStartIndex(hasDuplicates = true))
    }

    @Test
    fun `no permission banner slot is reserved`() {
        // The old index added one when notification access or page recognition was
        // off, but that banner was never rendered. Permission state must not add a
        // header slot at all.
        val allOn = ledgerHeaderLayout(
            showStatusRow = false,
            hasSiteUpdateBanner = false,
            hasCaptureReviewSection = false,
        )
        assertEquals(listOf("period", "summary", "search", "filters"), allOn.keys)
        assertFalse(allOn.keys.any { it == "permission_banner" })
    }

    @Test
    fun `a conditional header shifts the index only when it renders`() {
        val base = ledgerHeaderLayout(false, false, false)

        assertEquals(
            base.duplicatesIndex + 1,
            ledgerHeaderLayout(false, true, false).duplicatesIndex,
        )
        assertEquals(
            base.duplicatesIndex + 1,
            ledgerHeaderLayout(true, false, false).duplicatesIndex,
        )
        assertEquals(
            base.duplicatesIndex + 1,
            ledgerHeaderLayout(false, false, true).duplicatesIndex,
        )
    }
}
