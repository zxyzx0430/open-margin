package com.qingheng.app.ui.screen.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FeedbackAttachmentPlannerTest {
    private fun shot(id: String, capturedAtMs: Long) =
        FeedbackShotSource(File("/tmp/$id.jpg"), id, capturedAtMs, FeedbackAttachmentCollector.SOURCE_PAGE_CAPTURE)

    @Test
    fun `select sends the newest screenshots first and stops at the budget`() {
        val shots = listOf(shot("old", 1_000), shot("new", 3_000), shot("mid", 2_000))
        val sizes = mapOf("old" to 400_000L, "new" to 400_000L, "mid" to 400_000L)

        val picked = FeedbackAttachmentPlanner.select(shots, budgetBytes = 900_000L) { sizes[it.attemptId] }

        assertEquals(listOf("new", "mid"), picked.map { it.source.attemptId })
        assertEquals(800_000L, picked.sumOf { it.bytes })
    }

    @Test
    fun `select skips a single oversized screenshot instead of dropping the rest`() {
        val shots = listOf(shot("mid", 2_000), shot("huge", 3_000), shot("old", 1_000))
        val sizes = mapOf("huge" to 5_000_000L, "mid" to 300_000L, "old" to 300_000L)

        val picked = FeedbackAttachmentPlanner.select(shots, budgetBytes = 1_000_000L) { sizes[it.attemptId] }

        assertEquals(listOf("mid", "old"), picked.map { it.source.attemptId })
    }

    @Test
    fun `select returns nothing when the budget cannot hold a screenshot`() {
        val shots = listOf(shot("a", 1_000))
        val picked = FeedbackAttachmentPlanner.select(shots, budgetBytes = 50_000L) { 400_000L }
        assertTrue(picked.isEmpty())
    }

    @Test
    fun `attachmentBudget keeps the whole request under the 7_5 MiB client cap`() {
        val reserved = 1_800_000L
        val budget = FeedbackAttachmentPlanner.attachmentBudget(reserved)

        assertEquals(
            FeedbackAttachmentPlanner.MAX_PACKAGE_BYTES -
                FeedbackAttachmentPlanner.FRAMING_OVERHEAD_BYTES -
                reserved,
            budget,
        )
        // Payload plus screenshots plus framing must stay below what the server takes.
        assertTrue(budget + reserved + FeedbackAttachmentPlanner.FRAMING_OVERHEAD_BYTES <= 8L * 1024 * 1024)
        assertTrue(FeedbackAttachmentPlanner.MAX_PACKAGE_BYTES < 8L * 1024 * 1024)
    }

    @Test
    fun `dedupe keeps only the first entry for an attempt`() {
        val shots = listOf(shot("a", 1_000), shot("b", 2_000), shot("a", 3_000))
        assertEquals(listOf("a", "b"), FeedbackAttachmentPlanner.dedupe(shots).map { it.attemptId })
    }

    @Test
    fun `safeName cannot escape the cache directory`() {
        assertEquals("evil.jpg", FeedbackAttachmentPlanner.safeName("../../evil.jpg"))
        assertEquals("shot", FeedbackAttachmentPlanner.safeName(""))
        assertEquals("shot", FeedbackAttachmentPlanner.safeName(".."))
        assertFalse(FeedbackAttachmentPlanner.safeName("a/b\\c").contains('/'))
        assertTrue(FeedbackAttachmentPlanner.safeName("Ev_1234-abcd.jpg").isNotEmpty())
    }
}
