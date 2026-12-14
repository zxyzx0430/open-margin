package com.qingheng.app

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.ui.components.monthLabel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar

/** Copy into androidTest for offline disposable emulator only. Does not alter production UI. */
@RunWith(AndroidJUnit4::class)
class StatsJourneyEvidenceTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private lateinit var side: String
    private var stage = "initialize"

    @Test
    fun compareMonthAndTrend() {
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableJourney") == "true")
        side = requireNotNull(args.getString("evidenceSide"))
        check(side == "before" || side == "after")
        check(app.packageName == "com.qingheng.app.journey.sync3")
        check(Build.SUPPORTED_ABIS.contains("x86_64") && Build.HARDWARE in setOf("ranchu", "goldfish"))
        instrumentation.runOnMainSync { check(AppLanguage.set(app, AppLanguage.CHINESE)) }

        val db = BookkeepingDatabase.build(app)
        try {
            val dao = db.transactionDao()
            val fixture = listOf(
                fixtureBill(2025, 10, 6_000L),
                fixtureBill(2025, 11, 8_000L),
                fixtureBill(2025, 12, 10_000L),
                fixtureBill(2026, 1, 12_000L),
            )
            runBlocking {
                check(dao.currentActive().isEmpty()) { "Evidence requires fresh QA app data" }
                dao.insertAll(fixture)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                try {
                    runEvidence()
                    assertEquals(4, runBlocking { dao.currentActive().size })
                } catch (problem: Throwable) {
                    runCatching { capture("failure") }
                    runCatching {
                        val roots = ui.onAllNodes(isRoot(), useUnmergedTree = true)
                        app.openFileOutput("stats-$side-semantics.txt", 0).bufferedWriter().use { out ->
                            out.appendLine("Failed: $stage")
                            repeat(roots.fetchSemanticsNodes().size) { index ->
                                out.appendLine(roots[index].printToString(maxDepth = 35))
                            }
                        }
                    }
                    throw AssertionError("Statistics evidence $side failed at $stage", problem)
                }
            }
        } finally {
            db.close()
        }
    }

    private fun fixtureBill(year: Int, month: Int, cents: Long): TransactionEntity {
        val timestamp = Calendar.getInstance().apply {
            clear()
            set(year, month - 1, 15, 12, 0, 0)
        }.timeInMillis
        return TransactionEntity(
            amountCents = cents,
            category = "FOOD",
            type = "EXPENSE",
            merchant = "QA虚构账单 $year-$month",
            source = "MANUAL",
            timestamp = timestamp,
            currency = "CNY",
        )
    }

    private fun runEvidence() {
        // Seeded bills skip onboarding, but notification explanation may still appear.
        val decline = hasText("暂不") and hasClickAction()
        val statsTab = hasText("统计") and hasClickAction()
        await(decline or statsTab)
        if (ui.onAllNodes(decline).fetchSemanticsNodes().isNotEmpty()) {
            await(decline).performClick()
        }
        await(statsTab).performClick()
        val initial = BudgetMonth.currentKey()
        if (initial != "2026-01") {
            click(monthLabel(initial))
            await(hasText("选择月份")).assertIsDisplayed()
            val currentYear = requireNotNull(BudgetMonth.parse(initial)).year
            require(currentYear in 2021..2031) { "Unexpected emulator year: $currentYear" }
            val step = if (currentYear > 2026) "上一年" else "下一年"
            repeat(kotlin.math.abs(currentYear - 2026)) {
                await(hasContentDescription(step) and hasClickAction()).performClick()
            }
            await(hasText("2026")).assertIsDisplayed()
            click("1月")
        }

        await(hasText(monthLabel("2026-01")) and hasClickAction()).assertIsDisplayed()
        await(hasText("较上月")).assertIsDisplayed()
        await(hasText("↑ 20.0%")).assertIsDisplayed()
        capture("01-summary")

        center(hasText("同比"))
        click("上月")
        if (side == "before") {
            center(hasText("同比"))
            await(hasText("上一年无数据")).assertIsDisplayed()
            await(hasText("去年无数据")).assertIsDisplayed()
        } else {
            center(hasText("月份对比"))
            assertComparison("2025-12", "¥100.00", "↑ 20.0%", "较上月")
        }
        capture("02-comparison")

        if (side == "after") {
            click("前2")
            assertComparison("2025-11", "¥80.00", "↑ 50.0%", "较前 2 个月")
            click("前3")
            assertComparison("2025-10", "¥60.00", "↑ 100%", "较前 3 个月")
        }

        val chart = hasContentDescription("每日趋势", substring = true)
        center(chart)
        val peakCta = hasText("查看 1月15日 账单") and hasClickAction()
        await(peakCta).assertIsDisplayed()
        capture("03-trend")
        if (side == "before") {
            assertTrue(ui.onAllNodesWithContentDescription("后一天").fetchSemanticsNodes().isEmpty())
            return
        }

        // A touch on the 16th slot must change the tooltip and CTA together.
        await(chart).performTouchInput { click(center) }
        assertSelectedZero(chart)
        capture("04-selected-zero")
        click("查看 1月16日 账单")
        await(hasText("1月16日")).assertIsDisplayed()
        await(hasText("0 笔")).assertIsDisplayed()
        await(hasText("暂无记录")).assertIsDisplayed()
        capture("05-day-ledger")

        stage = "system back from 16 January ledger"
        Espresso.pressBack()
        assertSelectedZero(chart)
        click("线")
        assertSelectedZero(chart)
        click("柱")
        assertSelectedZero(chart)
        capture("06-return")
        await(hasContentDescription("前一天") and hasClickAction()).performClick()
        await(peakCta).assertIsDisplayed()
        await(chart and hasContentDescription("1月15日 ¥120.00", substring = true)).assertIsDisplayed()
        await(hasContentDescription("后一天") and hasClickAction()).performClick()
        assertSelectedZero(chart)
    }

    private fun assertSelectedZero(chart: SemanticsMatcher) {
        await(chart and hasContentDescription("1月16日 ¥0.00", substring = true)).assertIsDisplayed()
        val cta = hasText("查看 1月16日 账单") and hasClickAction()
        await(cta and hasText("¥0.00")).assertIsDisplayed()
    }

    private fun assertComparison(month: String, amount: String, rate: String, caption: String) {
        // The waterfall above also renders December and its exact total. Check the
        // visible comparison row, not an off-screen duplicate in the same lazy item.
        val matching = hasText(amount) and hasAnySibling(hasText(month))
        stage = "visible comparison $month $amount"
        fun visibleAmountRows() : List<SemanticsNodeInteraction> {
            val rows = ui.onAllNodes(matching)
            return rows.fetchSemanticsNodes().indices.map { rows[it] }.filter { it.isDisplayed() }
        }
        ui.waitUntil(20_000L) { visibleAmountRows().isNotEmpty() }
        visibleAmountRows().last().assertIsDisplayed()
        // The dashboard and the comparison card both show a rate and caption.
        // Select the visible badge physically below the comparison heading.
        val heading = await(hasText("月份对比")).fetchSemanticsNode().boundsInRoot
        val rateFinder = hasText(rate) and hasAnySibling(hasText("  " + caption))
        stage = "visible rate $rate next to $caption under 月份对比"
        fun ratesUnderHeading(): List<SemanticsNodeInteraction> {
            val rates = ui.onAllNodes(rateFinder)
            return rates.fetchSemanticsNodes().indices.map { rates[it] }.filter {
                it.isDisplayed() && it.fetchSemanticsNode().boundsInRoot.center.y > heading.center.y
            }
        }
        ui.waitUntil(20_000L) { ratesUnderHeading().isNotEmpty() }
        ratesUnderHeading().last().assertIsDisplayed()
    }

    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        stage = "find $matcher"
        ui.waitUntil(20_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }

    private fun click(text: String) {
        await(hasText(text) and hasClickAction()).assertIsDisplayed().performClick()
    }

    private fun center(target: SemanticsMatcher) {
        val node = await(target).performScrollTo()
        val list = ui.onNode(hasScrollToIndexAction() and hasAnyDescendant(target))
        val shift = node.fetchSemanticsNode().boundsInRoot.center.y -
            list.fetchSemanticsNode().boundsInRoot.center.y
        if (kotlin.math.abs(shift) > 8f) {
            list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, shift) }
        }
        node.assertIsDisplayed()
    }

    private fun capture(name: String) {
        ui.waitForIdle()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            app.openFileOutput("stats-$side-$name.png", 0).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
