package com.qingheng.app.ui.screen.transactions

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.SemanticsMatcher
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.ui.theme.BookkeepingAppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Guards the v1.49.7/v1.49.9 new-bill form layout on a common 393x873dp screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h873dp-420dpi")
class NewBillPanelOneScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun newBillFormShowsAllFieldsWithoutScrolling() {
        compose.setContent {
            BookkeepingAppTheme {
                AddTransactionDialog(
                    onDismiss = {},
                    availableTags = listOf(
                        TagUsageRow(id = 1L, name = "社团", usageCount = 0),
                        TagUsageRow(id = 2L, name = "加班", usageCount = 0),
                    ),
                    onConfirm = { _, _, _, _, _, _, _, _, _ -> 0L },
                )
            }
        }
        compose.waitForIdle()

        // Removed v1.50.0-only entries / hints must not come back.
        compose.onAllNodesWithText("语音记账").assertCountEquals(0)
        compose.onAllNodesWithText("选付款截图").assertCountEquals(0)
        compose.onAllNodesWithText("未选分类时，保存为「其他」").assertCountEquals(0)
        compose.onAllNodesWithText("金额").assertCountEquals(0)

        // Every section of the form is present and visible without scrolling.
        listOf("分类", "标签", "账户", "商户/对方（可选）", "备注（可选）", "保存").forEach { label ->
            compose.onNodeWithText(label).assertIsDisplayed()
        }

        val scrollNodes = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).fetchSemanticsNodes()
        assertEquals("expected one vertical scroll container", 1, scrollNodes.size)
        val scrollRange = scrollNodes.single().config[SemanticsProperties.VerticalScrollAxisRange]
        val density = compose.density.density
        val saveBottomDp = compose.onNodeWithText("保存").fetchSemanticsNode().boundsInRoot.bottom / density
        println(
            "new-bill form: scroll maxValue=${scrollRange.maxValue()} saveBottom=${saveBottomDp}dp",
        )
        assertTrue("save button must be on screen, bottom=${saveBottomDp}dp", saveBottomDp <= 873f)
        assertEquals("new-bill form must fit one screen without vertical scroll", 0f, scrollRange.maxValue())
    }
}
