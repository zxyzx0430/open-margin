package com.qingheng.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qingheng.app.data.budget.BudgetPreferences
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.i18n.AppLanguage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated, explicitly opted-in emulator only. The two tests each require a fresh install. */
@RunWith(AndroidJUnit4::class)
class LedgerPriorityProofTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    @Before
    fun disposableEmulatorOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposableJourney") == "true")
        check(app.packageName == "com.qingheng.app.journey.sync3")
        check(Build.SUPPORTED_ABIS.contains("x86_64") && Build.HARDWARE in setOf("ranchu", "goldfish"))
        instrumentation.runOnMainSync { check(AppLanguage.set(app, AppLanguage.CHINESE)) }
        assertNoPermissions()
    }

    private fun assertNoPermissions() {
        listOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_MEDIA_IMAGES).forEach {
            assertEquals(it, PackageManager.PERMISSION_DENIED, app.checkSelfPermission(it))
        }
    }

    private var stage = "launch"
    private var path = "entry"

    private fun journey(block: (ActivityScenario<MainActivity>) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                block(scenario)
            } catch (problem: Throwable) {
                // Capture while the activity and any modal windows still exist.
                runCatching {
                    app.openFileOutput("failure.png", 0).use { out ->
                        instrumentation.uiAutomation.takeScreenshot()?.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                }
                runCatching {
                    val roots = ui.onAllNodes(isRoot(), useUnmergedTree = true)
                    val trees = "Stage: $path / $stage\n" + roots.fetchSemanticsNodes().indices.joinToString("\n") {
                        roots[it].printToString(maxDepth = 80)
                    }
                    app.openFileOutput("semantics.txt", 0).bufferedWriter().use { it.write(trees) }
                    android.util.Log.e("JourneyFailure", trees.take(3500))
                }
                throw AssertionError("Journey failed at $path / $stage", problem)
            }
        }
    }

    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        stage = "find $matcher"
        ui.waitUntil(15_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }

    private fun tap(text: String, scroll: Boolean = false) {
        val node = await(hasText(text))
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    private fun gone(text: String) {
        stage = "dismiss $text"
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }

    private val side = InstrumentationRegistry.getArguments().getString("evidenceSide").orEmpty()

    private fun snap(label: String) {
        check(side in setOf("before","after"))
        ui.waitForIdle()
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(1100)
        ui.waitForIdle()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            app.openFileOutput("ledger-$side-$label.png", 0).use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG,100,output))
            }
        } finally { bitmap.recycle() }
    }

    @Test
    fun exportSafety() {
        val db = BookkeepingDatabase.build(app)
        try {
            val dao = db.transactionDao()
            runBlocking {
                check(dao.currentActive().isEmpty())
                val sample = TransactionEntity(amountCents = 8_000L, category = "FOOD", type = "EXPENSE",
                    merchant = "街角咖啡", source = "MANUAL", timestamp = 1_796_600_280_000L,
                    remoteReviewStatus = ReviewStatus.CONFIRMED)
                dao.insertAll(listOf(sample, sample.copy(merchant = "模拟不计入", amountCents = 12_000L,
                    timestamp = sample.timestamp + 45_000L, remoteReviewStatus = ReviewStatus.EXCLUDED)))
            }
            journey {
                tap("暂不")
                await(hasContentDescription("导入账单") and hasClickAction()).assertIsDisplayed().performClick()
                val exportLabel = if (side == "before") "导出账单（CSV / Excel）" else "导出报表（CSV / Excel）"
                val export = await(hasText(exportLabel) and hasClickAction())
                export.performScrollTo().assertIsDisplayed()
                snap("05-transfer")
                export.performClick()
                await(hasText("下一步：选格式") and hasClickAction() and isEnabled()).assertIsDisplayed().performClick()
                await(hasText(if (side == "before") "选择导出格式" else "选择报表格式")).assertIsDisplayed()
                await(hasText("CSV")).assertExists()
                snap("06-export")
                if (side == "after") {
                    val backup = await(hasText("改用完整备份 (.zip)") and hasClickAction())
                    backup.performScrollTo().assertIsDisplayed()
                    snap("07-warning")
                    backup.performClick()
                    await(hasText("数据迁移与备份")).assertIsDisplayed()
                    await(hasText("导出完整备份 (.zip)")).assertIsDisplayed()
                    snap("08-backup")
                }
                // No document picker or generated file. The preview must leave both records intact.
                assertEquals(listOf(8_000L, 12_000L),runBlocking { dao.currentActive().map { it.amountCents }.sorted() })
                assertNoPermissions()
            }
        } finally { db.close() }
    }

    @Test
    fun firstEmptyLedger() {
        journey {
            tap("直接进账本")
            await(hasText("还没有账单")).performScrollTo().assertIsDisplayed()
            snap("00-empty")
            assertNoPermissions()
        }
    }

    @Test
    fun manualAmount() {
        journey {
            tap("手动记第一笔")
            await(hasText("新建账单")).assertIsDisplayed()
            ui.waitUntil(10_000L) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            if (side == "after") {
                await(hasContentDescription("金额") and hasSetTextAction()).assertIsDisplayed()
            }
            snap("01-manual")
            assertNoPermissions()
        }
    }

    @Test
    fun budgetAndSearch() {
        val db = BookkeepingDatabase.build(app)
        try {
            val dao = db.transactionDao()
            val now = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.DAY_OF_MONTH, 10)
                set(java.util.Calendar.HOUR_OF_DAY, 12)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            val food = TransactionEntity(amountCents=30_000L, category="FOOD", type="EXPENSE",
                merchant="街角咖啡", source="MANUAL", timestamp=now, remoteReviewStatus=ReviewStatus.CONFIRMED)
            val transfer = food.copy(amountCents=50_000L, category="OTHER", merchant="银行转账",
                timestamp=now - 3600000L, remoteReviewStatus=ReviewStatus.TRANSFER)
            runBlocking {
                check(dao.currentActive().isEmpty())
                BudgetPreferences(app).setMonthlyTotal(100_000L)
                dao.insertAll(listOf(food,transfer))
            }
            journey {
                tap("暂不")
                await(hasText("本月支出")).assertIsDisplayed()
                val expected = if (side == "before") "200.00" else "700.00"
                ui.waitUntil(20_000L) {
                    ui.onAllNodes(hasText(expected, substring = true),useUnmergedTree=true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                if (side == "after") await(hasText("预算剩余")).assertIsDisplayed()
                snap("02-overview")
                val search = await(hasSetTextAction())
                search.performTextReplacement("咖啡")
                Espresso.closeSoftKeyboard()
                gone("银行转账")
                await(hasText("街角咖啡")).assertExists()
                if (side == "after") {
                    await(hasText("筛选结果 · 1 笔")).assertIsDisplayed()
                    await(hasText("清空筛选") and hasClickAction()).assertIsDisplayed()
                }
                snap("03-filter")
                if (side == "after") ui.onNodeWithText("本月支出").assertDoesNotExist()
                search.performTextReplacement("不存在的商户")
                Espresso.closeSoftKeyboard()
                await(hasText("没有符合条件的账单")).assertExists()
                snap("04-zero")
                if (side == "after") ui.onNodeWithText("本月支出").assertDoesNotExist()
                tap("清空筛选", scroll=true)
                await(hasText("本月支出")).assertIsDisplayed()
                assertEquals(2,runBlocking { dao.currentActive().size })
            }
        } finally { db.close() }
    }
}
