package com.qingheng.app.ui.screen.transactions

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.ui.components.LedgerFilterChip
import com.qingheng.app.ui.components.LedgerFilterRow
import com.qingheng.app.ui.theme.BookkeepingAppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression coverage for the entry panel's 排序/完成 toggles and the other
 * extracted 48dp hit-area control (LedgerFilterChip).
 *
 * v1.50.0 rewrote EntrySortToggle (Text + clickable + padding) into a 48dp
 * Box + clickable(role = Button). These tests drive real Compose pointer input
 * through hit testing, so they fail if the hit area is detached from the
 * rendered layout, clipped by the panel's scroll viewport, or the toggle state
 * is lost on recomposition.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-420dpi")
class EntrySortToggleUiTest {
    @get:Rule val compose = createComposeRule()

    private val categories = listOf(
        CategoryDefinition("FOOD", "餐饮", "food", 0xFFE57373, isBuiltIn = true),
        CategoryDefinition("TRANSPORT", "交通", "transport", 0xFF64B5F6, isBuiltIn = true),
        CategoryDefinition("SHOPPING", "购物", "shopping", 0xFFBA68C8, isBuiltIn = true),
        CategoryDefinition("ENTERTAINMENT", "娱乐", "entertainment", 0xFFFFB74D, isBuiltIn = true),
        CategoryDefinition("OTHER", "其他", "other", 0xFF90A4AE, isBuiltIn = true),
    )

    private val tags = listOf(
        TagUsageRow(id = 1L, name = "社团", usageCount = 0),
        TagUsageRow(id = 2L, name = "加班", usageCount = 0),
    )

    private fun assertAtLeast48Dp(nodeText: String, index: Int) {
        val density = compose.density.density
        val size = compose.onAllNodesWithText(nodeText)[index].fetchSemanticsNode().size
        assertTrue(
            "$nodeText[$index] hit width=${size.width / density}dp height=${size.height / density}dp",
            size.width / density >= 48f && size.height / density >= 48f,
        )
    }

    @Test
    fun categorySortToggleEntersAndExitsSortMode() {
        var selected: String? = null
        compose.setContent {
            BookkeepingAppTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    EntryCategoryGrid(
                        activeCategories = categories,
                        selectedCategory = "OTHER",
                        isExpense = true,
                        onSelect = { selected = it },
                        tags = tags,
                        selectedTags = emptyList(),
                        onToggleTag = {},
                    )
                }
            }
        }
        compose.onAllNodesWithText("排序").assertCountEquals(2)
        assertAtLeast48Dp("排序", 0)

        compose.onAllNodesWithText("排序")[0].performClick()
        compose.onNodeWithText("完成").assertExists()
        compose.onAllNodesWithText("排序").assertCountEquals(1)

        // Sort mode swallows tile taps so reordering does not change the category.
        compose.onNodeWithText("餐饮").performClick()
        assertNull(selected)

        compose.onNodeWithText("完成").performClick()
        compose.onAllNodesWithText("排序").assertCountEquals(2)

        compose.onNodeWithText("餐饮").performClick()
        assertEquals("FOOD", selected)
    }

    @Test
    fun tagSortToggleEntersAndExitsSortMode() {
        var toggled: String? = null
        compose.setContent {
            BookkeepingAppTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    EntryCategoryGrid(
                        activeCategories = categories,
                        selectedCategory = "OTHER",
                        isExpense = true,
                        onSelect = {},
                        tags = tags,
                        selectedTags = emptyList(),
                        onToggleTag = { toggled = it },
                    )
                }
            }
        }
        compose.onAllNodesWithText("排序").assertCountEquals(2)
        assertAtLeast48Dp("排序", 1)

        compose.onAllNodesWithText("排序")[1].performClick()
        compose.onNodeWithText("完成").assertExists()
        compose.onAllNodesWithText("排序").assertCountEquals(1)

        compose.onNodeWithText("社团").performClick()
        assertNull(toggled)

        compose.onNodeWithText("完成").performClick()
        compose.onAllNodesWithText("排序").assertCountEquals(2)

        compose.onNodeWithText("社团").performClick()
        assertEquals("社团", toggled)
    }

    @Test
    fun sortToggleHitAreaCoversFull48dpAboveCompactRow() {
        compose.setContent {
            BookkeepingAppTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    EntryCategoryGrid(
                        activeCategories = categories,
                        selectedCategory = "OTHER",
                        isExpense = true,
                        onSelect = {},
                        tags = tags,
                        selectedTags = emptyList(),
                        onToggleTag = {},
                    )
                }
            }
        }
        compose.onAllNodesWithText("排序").assertCountEquals(2)
        assertAtLeast48Dp("排序", 0)
        // Click 4dp below the top of the 48dp target, above the compact label row.
        val edgeOffsetPx = with(compose.density) { 4.dp.toPx() }
        compose.onAllNodesWithText("排序")[0].performTouchInput {
            click(Offset(centerX, edgeOffsetPx))
        }
        compose.onNodeWithText("完成").assertExists()
    }

    @Test
    fun sortToggleRespondsInsideEntryPanelScrollArea() {
        compose.setContent {
            BookkeepingAppTheme {
                AddTransactionDialog(
                    onDismiss = {},
                    availableTags = tags,
                    onConfirm = { _, _, _, _, _, _, _, _, _ -> 0L },
                )
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("排序").assertCountEquals(2)
        assertAtLeast48Dp("排序", 0)
        assertAtLeast48Dp("排序", 1)

        compose.onAllNodesWithText("排序")[0].performClick()
        compose.onNodeWithText("完成").assertExists()
        compose.onNodeWithText("完成").performClick()
        compose.onAllNodesWithText("排序").assertCountEquals(2)

        compose.onAllNodesWithText("排序")[1].performClick()
        compose.onNodeWithText("完成").assertExists()
        compose.onNodeWithText("完成").performClick()
        compose.onAllNodesWithText("排序").assertCountEquals(2)
    }

    @Test
    fun ledgerFilterChipKeeps48DpHitAreaAndReceivesClick() {
        var clicked: String? = null
        compose.setContent {
            BookkeepingAppTheme {
                LedgerFilterRow {
                    LedgerFilterChip(label = "全部", selected = true, onClick = { clicked = "全部" })
                    LedgerFilterChip(label = "餐饮", selected = false, onClick = { clicked = "餐饮" })
                }
            }
        }
        // Chips keep their 34dp visual and are narrower than 48dp; only height is guaranteed.
        val density = compose.density.density
        val size = compose.onNodeWithText("餐饮").fetchSemanticsNode().size
        assertTrue("chip height=${size.height / density}dp", size.height / density >= 48f)

        compose.onNodeWithText("餐饮").performClick()
        assertEquals("餐饮", clicked)
    }
}
