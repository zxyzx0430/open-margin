package com.qingheng.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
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

    private fun await(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(15_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }

    private fun tap(text: String, scroll: Boolean = false) {
        val node = await(hasText(text))
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    private fun gone(text: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun firstBillWithoutPermissions() {
        val db = BookkeepingDatabase.build(app)
        try {
            val dao = db.transactionDao()
            assertTrue(runBlocking { dao.currentActive().isEmpty() })
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                tap("手动记第一笔")
                await(hasText("新建账单")).assertIsDisplayed()
                ui.onNodeWithText("通知权限说明").assertDoesNotExist()
                val amount = await(hasSetTextAction() and (hasText("0.00") or hasAnyDescendant(hasText("0.00"))))
                amount.assertIsDisplayed().performTextInput("18")
                amount.performImeAction()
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
            }
        } finally {
            db.close()
        }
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
            ActivityScenario.launch(MainActivity::class.java).use {
                // Pre-existing bills skip onboarding. Decline the one-time app explanation.
                tap("暂不")
                tap("统计")
                await(hasText("餐饮") and hasContentDescription("查看子分类"))
                    .performScrollTo().assertIsDisplayed().performClick()
                tap("全部账单", scroll = true)
                await(hasText("在账单中查看")).assertIsDisplayed()
                await(hasText("· 2 笔", substring = true)).assertIsDisplayed()
                await(hasText("¥300.00") and hasAnySibling(hasText("该分类支出"))).assertIsDisplayed()
                tap("在账单中查看")
                gone("在账单中查看")
                await(hasText("支出 · ¥300.00")).assertIsDisplayed()
                tap("QA改类")
                tap("编辑")
                tap("交通", scroll = true)
                tap("保存")
                await(hasText("账单详情")).assertIsDisplayed()
                assertEquals("TRANSPORT", runBlocking { dao.currentActive().single { it.merchant == "QA改类" }.category })
                Espresso.pressBack()
                gone("账单详情")
                await(hasText("QA主单")).assertIsDisplayed()
                gone("QA改类")
                await(hasText("支出 · ¥282.00")).assertIsDisplayed()
                Espresso.pressBack()
                await(hasText("在账单中查看")).assertIsDisplayed()
                await(hasText("· 1 笔", substring = true)).assertIsDisplayed()
                await(hasText("¥282.00") and hasAnySibling(hasText("该分类支出"))).assertIsDisplayed()
                assertEquals(2, runBlocking { dao.currentActive().size })
            }
        } finally {
            db.close()
        }
    }
}
