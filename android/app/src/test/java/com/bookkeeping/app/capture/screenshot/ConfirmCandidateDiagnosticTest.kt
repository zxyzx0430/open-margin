package com.bookkeeping.app.capture.screenshot

import com.bookkeeping.app.data.diagnostics.DiagnosticStep
import com.bookkeeping.app.data.diagnostics.TransactionDiagnostics
import com.bookkeeping.app.data.local.entity.TransactionDiagnosticEventEntity
import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.data.repository.DuplicateReason
import com.bookkeeping.app.data.repository.LedgerInsertResult
import com.bookkeeping.app.notification.capture.CaptureCandidate
import com.bookkeeping.app.notification.capture.CaptureCandidateStore
import com.bookkeeping.app.ui.screen.diagnostics.DiagnosticTimeline
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用户现场：诊断日志里出现 `duration=3837 min 23 s` 和 `duration=794 min 11 s`。
 *
 * 待确认候选可以隔几天才被确认入账，而确认路径曾复用候选采集时的
 * `diagnosticAttemptId`。诊断页把同一个 attemptId 的行归成一条链路，
 * 耗时 = 最后一行 − 第一行，于是「等了三天才点确认」被算成一次采集耗时。
 *
 * 这里钉死：确认是一次独立的新尝试（新 attemptId），来源候选 id 仍然可追溯，
 * 诊断时间线上也不会再出现跨天的那条链路。
 *
 * 真实的 `insertIfNotDuplicateResult` 需要 Room，JVM 单测跑不了；coordinator 的
 * writer seam 与生产 repository 分支读的是同一个 `attemptId`，所以在 seam 上
 * 断言即可覆盖两条分支的取值。
 */
class ConfirmCandidateDiagnosticTest {

    private val now = System.currentTimeMillis()

    /** Records the attemptId the confirm path actually hands to the ledger seam. */
    private class RecordingWriter(private val result: LedgerInsertResult) : ScreenshotLedgerWriter {
        var confirmCalls = 0
        var lastAttemptId: String? = null

        override suspend fun insert(entity: TransactionEntity, attemptId: String): LedgerInsertResult =
            LedgerInsertResult.Failed(IllegalStateException("confirm must not use insert"))

        override suspend fun confirm(entity: TransactionEntity, attemptId: String): LedgerInsertResult {
            confirmCalls++
            lastAttemptId = attemptId
            return result
        }
    }

    private fun candidate(
        id: String,
        capturedAtMs: Long,
        attemptId: String?,
    ): CaptureCandidate = CaptureCandidate(
        packageName = null,
        pageIdentity = "screenshot:wechat:payment",
        amountCents = 2_000L,
        merchantCandidates = listOf("麦当劳"),
        orderId = "4200001234567890",
        capturedAtMs = capturedAtMs,
        screenshotPath = null,
        confidence = 0.9f,
        reason = "test",
        status = CaptureCandidate.STATUS_PENDING,
        kind = CaptureCandidate.KIND_PAYMENT,
        direction = CaptureCandidate.DIRECTION_EXPENSE,
        paymentPlatform = CaptureCandidate.PLATFORM_WECHAT,
        diagnosticAttemptId = attemptId,
        candidateId = id,
    )

    private fun withStore(block: suspend (CaptureCandidateStore, File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("confirm-duration").toFile()
        try {
            block(CaptureCandidateStore(dir), dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun captureRow(attemptId: String, atMs: Long) = TransactionDiagnosticEventEntity(
        eventId = "capture-row",
        attemptId = attemptId,
        transactionId = null,
        occurredAtMs = atMs,
        stage = TransactionDiagnostics.STAGE_CAPTURE,
        result = TransactionDiagnostics.RESULT_SUCCESS,
        details = "Payment page parsed",
        callSite = ScreenshotIntakeCoordinator.CALL_SITE_INGEST,
    )

    /**
     * What the diagnostics screen reads back for the confirm write: one row per
     * step the confirm path recorded, all carrying the attempt id it handed to
     * the ledger.
     */
    private fun confirmRows(steps: List<DiagnosticStep>, atMs: Long): List<TransactionDiagnosticEventEntity> =
        steps.mapIndexed { index, step ->
            TransactionDiagnosticEventEntity(
                eventId = "confirm-row-$index",
                attemptId = step.attemptId,
                transactionId = step.transactionId,
                occurredAtMs = atMs,
                stage = step.stage,
                result = step.result,
                details = step.details,
                callSite = step.callSite,
                inputSummary = step.inputSummary,
                outputSummary = step.outputSummary,
                rawText = step.rawText,
            )
        }

    @Test
    fun `confirming a days old candidate never reuses the capture attempt`() = withStore { store, _ ->
        // 三天的等待：候选采集时带着原 attempt，确认发生在今天。
        val captureAttemptId = "capture-attempt-3-days-ago"
        val capturedAtMs = now - 3L * 24L * 60L * 60L * 1_000L
        val stored = candidate("waiting-for-days", capturedAtMs, captureAttemptId)
        assertNotNull(store.save(stored, null))
        // 候选确实把采集 attempt 带在身上，旧实现正是从这里复用它。
        assertEquals(captureAttemptId, store.pending().single().diagnosticAttemptId)

        val steps = mutableListOf<DiagnosticStep>()
        val writer = RecordingWriter(LedgerInsertResult.Inserted(41L))
        val coordinator = ScreenshotIntakeCoordinator(
            store = store,
            diagnosticSink = { steps += it },
            ledgerWriter = writer,
        )

        val result = coordinator.confirmCandidate(stored)

        assertEquals(ScreenshotIntakeCoordinator.ConfirmationResult.SAVED, result)
        assertEquals(1, writer.confirmCalls)
        val confirmAttemptId = writer.lastAttemptId
        assertNotNull("the confirm path must hand over an attempt id", confirmAttemptId)
        assertTrue(
            "the fresh attempt must be a real id, not a blank placeholder",
            confirmAttemptId.orEmpty().isNotBlank(),
        )
        assertNotEquals(
            "confirming days later must start a new attempt, not extend the capture chain",
            captureAttemptId,
            confirmAttemptId,
        )

        // 诊断时间线：采集那一条与确认这一条必须是两条链路。
        val timeline = DiagnosticTimeline.build(
            listOf(captureRow(captureAttemptId, capturedAtMs)) + confirmRows(steps, now),
        )
        val captureChain = timeline.first { it.attemptId == captureAttemptId }
        assertEquals(
            "the capture chain must end at capture time, not absorb the later confirm",
            1,
            captureChain.steps.size,
        )
        val confirmChain = timeline.firstOrNull { it.attemptId == confirmAttemptId }
        assertNotNull("the confirm write must be its own chain", confirmChain)
        assertTrue(
            "the days of waiting must not become the confirm chain's duration",
            confirmChain!!.durationMs < 60_000L,
        )
        assertFalse(
            "no chain may span the waiting period (the reported 3837 min bug)",
            timeline.any { it.durationMs > 60_000L },
        )
    }

    @Test
    fun `the confirm chain still names the source candidate`() = withStore { store, _ ->
        val stored = candidate("trace-me", now, "capture-attempt-trace")
        assertNotNull(store.save(stored, null))
        val steps = mutableListOf<DiagnosticStep>()
        val coordinator = ScreenshotIntakeCoordinator(
            store = store,
            diagnosticSink = { steps += it },
            ledgerWriter = RecordingWriter(LedgerInsertResult.Inserted(42L)),
        )

        coordinator.confirmCandidate(stored)

        assertTrue("the confirm chain must be traceable", steps.isNotEmpty())
        assertTrue(
            "every confirm step must carry the candidate it came from",
            steps.all { it.callSite.orEmpty().contains(stored.candidateId) },
        )
        assertEquals(
            "the confirm chain must stay one attempt",
            1,
            steps.map { it.attemptId }.distinct().size,
        )
        assertFalse(
            "the capture attempt id must not leak into the confirm chain",
            steps.any { it.attemptId == "capture-attempt-trace" },
        )
    }

    @Test
    fun `two confirmations of different cards get two different attempts`() = withStore { store, _ ->
        val first = candidate("first-card", now, "capture-attempt-first")
        val second = candidate("second-card", now + 1L, "capture-attempt-second")
        assertNotNull(store.save(first, null))
        assertNotNull(store.save(second, null))
        val writer = RecordingWriter(LedgerInsertResult.Inserted(43L))
        val coordinator = ScreenshotIntakeCoordinator(store = store, ledgerWriter = writer)

        coordinator.confirmCandidate(first)
        val firstAttemptId = writer.lastAttemptId
        coordinator.confirmCandidate(second)
        val secondAttemptId = writer.lastAttemptId

        assertEquals(2, writer.confirmCalls)
        assertNotEquals(
            "each confirmation is its own write attempt",
            firstAttemptId,
            secondAttemptId,
        )
        assertNotEquals(firstAttemptId, "capture-attempt-first")
        assertNotEquals(secondAttemptId, "capture-attempt-second")
    }

    @Test
    fun `a card without a capture attempt still gets a fresh one on confirm`() = withStore { store, _ ->
        val stored = candidate("legacy-card", now, attemptId = null)
        assertNotNull(store.save(stored, null))
        // save() backfills a capture attempt for legacy rows; confirm must still
        // not reuse it.
        val backfilledAttemptId = store.pending().single().diagnosticAttemptId
        assertNotNull(backfilledAttemptId)
        val writer = RecordingWriter(LedgerInsertResult.Inserted(44L))
        val coordinator = ScreenshotIntakeCoordinator(store = store, ledgerWriter = writer)

        val result = coordinator.confirmCandidate(stored)

        assertEquals(ScreenshotIntakeCoordinator.ConfirmationResult.SAVED, result)
        assertEquals(1, writer.confirmCalls)
        assertTrue("legacy rows keep working", writer.lastAttemptId.orEmpty().isNotBlank())
        assertNotEquals(backfilledAttemptId, writer.lastAttemptId)
    }

    @Test
    fun `a rejected duplicate keeps the card pending and still uses a fresh attempt`() = withStore { store, _ ->
        val stored = candidate("duplicate-card", now, "capture-attempt-duplicate")
        assertNotNull(store.save(stored, null))
        val writer = RecordingWriter(
            LedgerInsertResult.Duplicate(
                existingTransactionId = 42L,
                reason = DuplicateReason.CROSS_SOURCE,
            ),
        )
        val coordinator = ScreenshotIntakeCoordinator(store = store, ledgerWriter = writer)

        val result = coordinator.confirmCandidate(stored)

        assertEquals(ScreenshotIntakeCoordinator.ConfirmationResult.ALREADY_EXISTS, result)
        assertNotEquals(
            "the dedup verdict must not restore the old attempt",
            "capture-attempt-duplicate",
            writer.lastAttemptId,
        )
        assertEquals(
            "a cross-channel hit still keeps the card for the user",
            CaptureCandidate.STATUS_PENDING,
            store.pending().single().status,
        )
    }
}
