package com.qingheng.app

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.ui.screen.capture.IgnoredCandidateRow
import com.qingheng.app.ui.screen.transactions.DuplicateReviewCard
import com.qingheng.app.ui.screen.transactions.TransactionViewModel
import com.qingheng.app.ui.theme.BookkeepingAppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual production composables with synthetic records. No ledger, permissions, or sync service. */
@RunWith(AndroidJUnit4::class)
class ReviewDecisionUiTest {
    @get:Rule val ui = createComposeRule()
    private val ignoredMode = mutableStateOf(false)
    private val events = mutableListOf<String>()
    private val original = TransactionEntity(
        id = 41L, amountCents = 1_800L, type = "EXPENSE", category = "FOOD",
        merchant = "街角咖啡", source = "WECHAT", timestamp = 1_796_600_280_000L,
        sourceTransactionId = "ORDER12345678", note = "private-note", account = "private-account",
    )
    private val row = mutableStateOf(original.copy(
        id = 42L, timestamp = original.timestamp + 45_000L, duplicateOfId = original.id,
        remoteReviewStatus = ReviewStatus.POSSIBLE_DUPLICATE, sourceTransactionId = null,
        captureKind = "payment", evidenceImageName = "fixture-only.png",
    ))
    private val ignored = CaptureCandidate(
        packageName = CaptureCandidate.WECHAT, pageIdentity = "synthetic",
        amountCents = original.amountCents, merchantCandidates = listOf(original.merchant),
        orderId = null, capturedAtMs = original.timestamp, screenshotPath = null,
        confidence = 0.8f, reason = "fixture", status = CaptureCandidate.STATUS_IGNORED,
    )

    private fun showCards() {
        ui.setContent {
            BookkeepingAppTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        if (ignoredMode.value) {
                            IgnoredCandidateRow(ignored, false, { events.add("restore") }, { events.add("delete") })
                        } else {
                            DuplicateReviewCard(
                                candidates = listOf(TransactionViewModel.DuplicateCandidate(row.value, original)),
                                expanded = false,
                                onToggleExpanded = {},
                                onMerge = { keep, remove -> events.add("merge:${keep.id}:${remove.id}") },
                                onKeepBoth = { events.add("both:${it.id}") },
                                onDeleteNew = { events.add("delete:${it.id}") },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun openMerge() {
        ui.onNodeWithText(tr("同一笔，保留") + " ¥18.00").performScrollTo().performClick()
        ui.onNodeWithText(tr("确认只记一笔？")).assertIsDisplayed()
    }

    @Test fun cancellationNeverWritesAndTwoPaymentsRemainSeparate() {
        showCards()
        for (secret in listOf("ORDER12345678", "private-account", "private-note", "fixture-only.png")) {
            ui.onNodeWithText(secret, substring = true).assertDoesNotExist()
        }
        ui.onNodeWithText("····5678", substring = true).assertExists()
        openMerge()
        ui.onNodeWithText(tr("取消")).performClick()
        ui.runOnIdle { assertTrue(events.isEmpty()) }
        ui.onNodeWithText(tr("确实是两笔，共") + " ¥36.00").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(listOf("both:42"), events) }
    }

    @Test fun consentDoesNotFollowAReplacementRow() {
        showCards()
        openMerge()
        ui.runOnIdle { row.value = row.value.copy(id = 43L) }
        ui.onNodeWithText(tr("确认只记一笔？")).assertDoesNotExist()
        ui.runOnIdle { assertTrue(events.isEmpty()) }
        openMerge()
        ui.onNodeWithText(tr("合并为一笔")).performClick()
        ui.runOnIdle { assertEquals(listOf("merge:41:43"), events) }
    }

    @Test fun ignoredRecordRequiresExplicitDeletionAndRestoreIsSeparate() {
        ignoredMode.value = true
        showCards()
        ui.onNodeWithText(tr("删除")).performClick()
        ui.onNodeWithText(tr("取消")).performClick()
        ui.runOnIdle { assertTrue(events.isEmpty()) }
        ui.onNodeWithText(tr("恢复为待确认")).performClick()
        ui.runOnIdle { assertEquals(listOf("restore"), events) }
        ui.onNodeWithText(tr("删除")).performClick()
        ui.onNodeWithText(tr("永久删除")).performClick()
        ui.runOnIdle { assertEquals(listOf("restore", "delete"), events) }
    }

    /** Opt-in evidence on a disposable emulator only. Same fixture and geometry on both revisions. */
    @Test fun reviewScreenshots() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("disposableJourney") == "true")
        val side = args.getString("evidenceSide")
        assumeTrue(side == "before" || side == "after")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        check(app.packageName == "com.qingheng.app.journey.sync3")
        check(Build.SUPPORTED_ABIS.contains("x86_64") && Build.HARDWARE in setOf("ranchu", "goldfish"))
        fun capture(label: String) {
            ui.waitForIdle()
            instrumentation.waitForIdleSync()
            val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                app.openFileOutput("review-$side-$label.png", 0).use { out ->
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
                }
            } finally {
                image.recycle()
            }
        }
        showCards()
        ui.onNodeWithText(tr("删除新记录")).assertExists()
        capture("duplicate")
        if (side == "after") {
            openMerge()
            capture("merge-confirm")
            ui.onNodeWithText(tr("取消")).performClick()
        }
        ui.runOnIdle { ignoredMode.value = true }
        ui.onNodeWithText(tr("恢复为待确认")).assertIsDisplayed()
        capture("ignored")
        if (side == "after") {
            ui.onNodeWithText(tr("删除")).performClick()
            ui.onNodeWithText(tr("永久删除")).assertIsDisplayed()
            capture("delete-confirm")
            ui.onNodeWithText(tr("取消")).performClick()
        }
        ui.runOnIdle { assertTrue(events.isEmpty()) }
    }
}
