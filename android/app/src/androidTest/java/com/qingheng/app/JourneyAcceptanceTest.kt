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
import com.qingheng.app.data.category.CategoryCatalog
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
class JourneyAcceptanceTest {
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

    @Test
    fun firstBillWithoutPermissions() {
        val db = BookkeepingDatabase.build(app)
        try {
            val dao = db.transactionDao()
            assertTrue(runBlocking { dao.currentActive().isEmpty() })
            journey { scenario ->
                tap("手动记第一笔")
                await(hasText("新建账单")).assertIsDisplayed()
                ui.onNodeWithText("通知权限说明").assertDoesNotExist()
                val amount = await(hasSetTextAction() and (hasText("0.00") or hasAnyDescendant(hasText("0.00"))))
                amount.assertIsDisplayed().performTextInput("18")
                // After input the placeholder no longer exists, so the old matcher is invalid.
                Espresso.closeSoftKeyboard()
                tap("保存", scroll = true)
                gone("新建账单")
                ui.waitUntil(15_000) { runBlocking { dao.currentActive().isNotEmpty() } }
                scenario.recreate()
                ui.waitUntil(15_000) {
                    ui.onAllNodesWithText("18.00", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                ui.onAllNodesWithText("18.00", substring = true).onFirst().assertIsDisplayed()
                ui.onNodeWithText("手动记第一笔").assertDoesNotExist()
                val bill = runBlocking { dao.currentActive().single() }
                assertEquals(1800L, bill.amountCents)
                assertEquals("EXPENSE", bill.type)
                assertEquals("MANUAL", bill.source)
                assertNoPermissions()
                path = "first manual entry after recreation"
                assertNoSpuriousRecognitionAlert()
            }
        } finally {
            db.close()
        }
    }

    private fun assertNoSpuriousRecognitionAlert() {
        stage = "never-enabled page recognition must not report a disconnect"
        ui.waitForIdle()
        ui.onNodeWithText("页面识别已关闭", substring = true).assertDoesNotExist()
    }

    private fun assertScopedLedgerReady() {
        gone("编辑")
        gone("在账单中查看")
        await(hasContentDescription("返回") and hasClickAction()).assertIsDisplayed()
        assertNoSpuriousRecognitionAlert()
    }

    private fun assertUpdatedCategorySheet() {
        await(hasText("在账单中查看")).assertIsDisplayed()
        await(hasText("· 1 笔", substring = true)).assertIsDisplayed()
        await(hasText("¥282.00") and hasAnySibling(hasText("该分类支出"))).assertIsDisplayed()
        assertNoSpuriousRecognitionAlert()
    }

    @Test
    fun categoryChildrenEditAndReturn() {
        val db = BookkeepingDatabase.build(app)
        try {
            val dao = db.transactionDao()
            assertTrue(runBlocking { dao.currentActive().isEmpty() })
            val child = CategoryCatalog.get(app)
                .addCustomCategory("外卖", "restaurant", 0xFFE8590CL, parentId = "FOOD").getOrThrow()
            val now = System.currentTimeMillis()
            fun bill(amount: Long, name: String) = TransactionEntity(
                amountCents = amount, category = child.id, type = "EXPENSE",
                merchant = name, source = "MANUAL", timestamp = now,
            )
            runBlocking { dao.insertAll(listOf(bill(28200, "QA主单"), bill(1800, "QA改类"))) }
            journey {
                // Pre-existing bills skip onboarding. Decline the one-time app explanation.
                tap("暂不")
                tap("统计")
                val parent = hasText("餐饮") and hasContentDescription("查看子分类")
                val row = await(parent).performScrollTo()
                // Minimal scrolling can leave the legend under the floating navigation bar.
                // Center it within the stats LazyColumn before sending an actual pointer tap.
                val list = ui.onNode(hasScrollToIndexAction() and hasAnyDescendant(parent))
                val shift = row.fetchSemanticsNode().boundsInRoot.center.y -
                    list.fetchSemanticsNode().boundsInRoot.center.y
                if (shift > 0f) list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, shift) }
                row.assertIsDisplayed().performClick()
                await(hasContentDescription("返回全部分类")).assertExists()
                await(hasText("外卖") and hasClickAction()).assertExists()
                tap("全部账单", scroll = true)
                await(hasText("在账单中查看")).assertIsDisplayed()
                await(hasText("· 2 笔", substring = true)).assertIsDisplayed()
                await(hasText("¥300.00") and hasAnySibling(hasText("该分类支出"))).assertIsDisplayed()
                tap("在账单中查看")
                gone("在账单中查看")
                await(hasText("支出 · ¥300.00")).assertIsDisplayed()
                path = "first scoped ledger → receipt"
                assertNoSpuriousRecognitionAlert()
                tap("QA改类")
                tap("编辑")
                tap("交通", scroll = true)
                tap("保存")
                gone("编辑账单")
                await(hasText("编辑") and hasClickAction()).assertIsDisplayed()
                assertEquals("TRANSPORT", runBlocking { dao.currentActive().single { it.merchant == "QA改类" }.category })
                Espresso.pressBack()
                gone("编辑")
                await(hasText("QA主单")).assertIsDisplayed()
                gone("QA改类")
                await(hasText("支出 · ¥282.00")).assertIsDisplayed()
                path = "edited receipt dismissed → scoped ledger → toolbar"
                assertScopedLedgerReady()
                stage = "tap scoped ledger return arrow"
                ui.onNode(hasContentDescription("返回") and hasClickAction()).performClick()
                assertUpdatedCategorySheet()

                // Verify system Back independently, not as a fallback for a failed tap.
                tap("在账单中查看")
                gone("在账单中查看")
                await(hasText("支出 · ¥282.00")).assertIsDisplayed()
                path = "reopened scoped ledger → system Back"
                assertScopedLedgerReady()
                stage = "system Back from scoped ledger"
                Espresso.pressBack()
                assertUpdatedCategorySheet()
                assertEquals(2, runBlocking { dao.currentActive().size })
            }
        } finally {
            db.close()
        }
    }
}
