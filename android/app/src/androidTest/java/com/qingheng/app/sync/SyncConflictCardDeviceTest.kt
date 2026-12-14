package com.qingheng.app.sync

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.theme.BookkeepingAppTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic, isolated preferences. No live sync, credentials, personal ledger or network. */
@RunWith(AndroidJUnit4::class)
class SyncConflictCardDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("test_sync_conflict_card", Context.MODE_PRIVATE)
    private val eventId = "qa-conflict"
    private val row = TransactionEntity(
        id = 18L, amountCents = 1_800L, type = "EXPENSE", category = "FOOD",
        merchant = "测试咖啡店", source = "MANUAL", timestamp = 1_797_217_200_000L,
        remoteEventId = eventId, syncDirty = true, syncMutationId = "qa-local",
        syncModifiedMs = 1_797_217_200_000L, remoteReviewStatus = ReviewStatus.EXCLUDED,
    )
    private val snapshot = SyncSnapshot(
        enabled = false, url = "", token = "", needsReauth = false, credentialMessage = "",
        code = null, message = "", resultAtMs = 0, lastSuccessMs = 0, uploads = 1,
        conflictIds = setOf(eventId), missingIds = emptySet(), catalogStatus = null,
        catalogNotice = "", catalogPending = 0, catalogAtMs = 0,
    )

    @After fun cleanup() {
        prefs.edit().clear().commit()
    }

    private fun show(preview: String) {
        check(prefs.edit().clear().putString("conflict_server_preview:$eventId", preview).commit())
        val entry = buildConflictEntry(eventId, prefs, listOf(row), "qa", snapshot)
        ui.setContent {
            BookkeepingAppTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        var deferred by remember { mutableStateOf(false) }
                        ConflictCard(
                            entry, 1, 1, deferred,
                            onDefer = { deferred = true },
                            onRestore = { deferred = false },
                            onKeepPhone = { applyConflictChoice(prefs, entry, keepPhone = true) },
                            onKeepServer = { applyConflictChoice(prefs, entry, keepPhone = false) },
                        )
                    }
                }
            }
        }
    }

    @Test fun reviewOnlyAndDeferDoNotWrite() {
        show(
            """{"event_id":"qa-conflict","revision":7,"action":"upsert","record":{
                "timestamp_ms":1797217200000,"amount_cents":1800,"currency":"CNY",
                "merchant":"测试咖啡店","category":"FOOD","source":"MANUAL","direction":"EXPENSE",
                "review_status":"confirmed","event_time_needs_confirmation":false
            }}""",
        )
        val phase = InstrumentationRegistry.getArguments().getString("syncScreenshotPhase")
        if (phase == "before") {
            ui.onNodeWithText(tr("内容相同，仅版本号不同")).assertIsDisplayed()
        } else {
            ui.onNodeWithText(tr("不计入统计"), substring = true).assertIsDisplayed()
            ui.onNodeWithText(tr("已确认"), substring = true).assertIsDisplayed()
        }
        if (phase == "before" || phase == "after") {
            val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
            context.openFileOutput("$phase-sync-review.png", Context.MODE_PRIVATE).use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        }
        val original = prefs.all.toMap()
        ui.onNodeWithText(tr("稍后处理")).performScrollTo().performClick()
        ui.onNodeWithText(tr("稍后处理，仍在待处理列表")).assertIsDisplayed()
        assertEquals(original, prefs.all)
        ui.onNodeWithText(tr("展开")).performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals(original, prefs.all)
    }

    @Test fun cancelServerDeletionDoesNotApproveIt() {
        show("""{"event_id":"qa-conflict","revision":8,"action":"delete"}""")
        val original = prefs.all.toMap()
        ui.onNodeWithText(tr("采用服务器")).performScrollTo().performClick()
        ui.onNodeWithText(tr("取消")).performClick()
        ui.waitForIdle()
        assertEquals(original, prefs.all)
        ui.onNodeWithText(tr("采用服务器")).performScrollTo().performClick()
        ui.onNodeWithText(tr("确认删除")).performClick()
        ui.waitForIdle()
        assertEquals("keep_server", prefs.getString("conflict_choice:$eventId", null))
        assertEquals(8L, prefs.getLong("conflict_choice_revision:$eventId", -1L))
        assertEquals("qa-local", prefs.getString("conflict_choice_mutation_id:$eventId", null))
    }
}
