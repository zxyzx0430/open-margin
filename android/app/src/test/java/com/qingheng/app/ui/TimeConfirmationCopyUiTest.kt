package com.qingheng.app.ui

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.ui.screen.capture.CaptureCandidateCard
import com.qingheng.app.ui.screen.transactions.DuplicateReviewChoices
import com.qingheng.app.ui.screen.transactions.LedgerRowUiModel
import com.qingheng.app.ui.screen.transactions.LedgerTransactionRow
import com.qingheng.app.ui.theme.BookkeepingAppTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Item 212: the ledger row badge, review-card chip and duplicate-review suffix
 * no longer show 「时间待确认」; the card still offers 「更正时间」 and the time
 * itself stays visible.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class TimeConfirmationCopyUiTest {
    @get:Rule val compose = createComposeRule()

    private val baseTransaction = TransactionEntity(
        id = 7L,
        amountCents = 3600L,
        type = "EXPENSE",
        category = "FOOD",
        merchant = "便利店",
        source = "WECHAT",
        timestamp = 1_795_064_400_000L,
    )

    @Test
    fun ledgerRowWithPendingTimeShowsNoBadge() {
        val transaction = baseTransaction.copy(eventTimeNeedsConfirmation = true)
        val model = LedgerRowUiModel.from(transaction, "2026-11-19 13:00")
        compose.setContent {
            BookkeepingAppTheme {
                LedgerTransactionRow(model = model, onClick = {})
            }
        }
        compose.waitForIdle()

        compose.onAllNodesWithText("时间待确认", substring = true).assertCountEquals(0)
        compose.onNodeWithText("便利店").assertIsDisplayed()
        assertTrue(
            compose.onAllNodesWithText("2026-11-19 13:00", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun captureReviewCardWithPendingTimeShowsNoChipAndKeepsCorrectTime() {
        val candidate = CaptureCandidate(
            packageName = CaptureCandidate.WECHAT,
            pageIdentity = "screenshot:wechat:PAYMENT:time-pending",
            amountCents = 3600L,
            merchantCandidates = listOf("便利店"),
            orderId = null,
            capturedAtMs = 1_795_064_400_000L,
            screenshotPath = null,
            confidence = 0.9f,
            reason = "test",
            direction = CaptureCandidate.DIRECTION_EXPENSE,
            eventTimeSource = CaptureCandidate.TIME_SOURCE_CAPTURE,
            eventTimeNeedsConfirmation = true,
            candidateId = "time-pending-card",
        )
        compose.setContent {
            BookkeepingAppTheme {
                CaptureCandidateCard(
                    candidate = candidate,
                    busy = false,
                    onOpenPreview = {},
                    onApprove = { _, _, _, _, _, _, _ -> },
                    onIgnore = {},
                )
            }
        }
        compose.waitForIdle()

        compose.onAllNodesWithText("时间待确认", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("点此确认", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("时间已确认", substring = true).assertCountEquals(0)
        compose.onNodeWithText("更正时间").assertIsDisplayed()
        assertTrue(
            compose.onAllNodesWithText("36.00", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun duplicateReviewEvidenceShowsTimeWithoutTheRemovedSuffix() {
        val original = baseTransaction.copy(id = 41L, merchant = "街角咖啡")
        val incoming = original.copy(
            id = 42L,
            timestamp = original.timestamp + 45_000L,
            duplicateOfId = original.id,
            remoteReviewStatus = ReviewStatus.POSSIBLE_DUPLICATE,
            captureKind = "payment",
            evidenceImageName = "fixture-only.png",
            sourceTransactionId = "ORDER12345678",
            eventTimeNeedsConfirmation = true,
        )
        compose.setContent {
            BookkeepingAppTheme {
                DuplicateReviewChoices(
                    original = original,
                    row = incoming,
                    onMerge = { _, _ -> },
                    onKeepBoth = {},
                    onDeleteNew = {},
                )
            }
        }
        compose.waitForIdle()

        val incomingTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
            .format(Date(incoming.timestamp))
        compose.onAllNodesWithText("时间待确认", substring = true).assertCountEquals(0)
        assertTrue(
            compose.onAllNodesWithText(incomingTime, substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
