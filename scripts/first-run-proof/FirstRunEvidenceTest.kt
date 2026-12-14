package com.qingheng.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qingheng.app.i18n.AppLanguage
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** QA-branch-only fixture. Do not install or exercise it on a user's device. */
@RunWith(AndroidJUnit4::class)
class FirstRunEvidenceTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val side = InstrumentationRegistry.getArguments().getString("evidenceSide").orEmpty()

    @Before
    fun isolatedEmulator() {
        check(InstrumentationRegistry.getArguments().getString("disposableJourney") == "true")
        check(side in setOf("before", "after"))
        check(app.packageName == "com.qingheng.app.journey.sync3")
        check(Build.VERSION.SDK_INT == 35 && "x86_64" in Build.SUPPORTED_ABIS)
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        instrumentation.runOnMainSync { check(AppLanguage.set(app, AppLanguage.CHINESE)) }
        assertNoGrants()
    }

    private fun assertNoGrants() {
        for (permission in listOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS, Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_MEDIA_IMAGES)) {
            assertEquals(permission, PackageManager.PERMISSION_DENIED, app.checkSelfPermission(permission))
        }
    }

    private fun label(text: String): SemanticsNodeInteraction {
        ui.waitUntil(20_000L) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodesWithText(text).onFirst()
    }

    private fun capture(fileName: String) {
        ui.waitForIdle()
        instrumentation.waitForIdleSync()
        // Let both sides finish the same Android window transition before the system screenshot.
        SystemClock.sleep(950)
        ui.waitForIdle()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            app.openFileOutput(fileName, 0).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun firstRunAndSetup() {
        ActivityScenario.launch(MainActivity::class.java).use {
            label("手动记第一笔").assertIsDisplayed()
            label("你想怎么开始记账？").assertIsDisplayed()
            assertNoGrants()
            capture("01-welcome.png")
            label("开启自动记账").performScrollTo().assertIsDisplayed().performClick()
            label(if (side == "before") "允许通知和短信" else "接收清衡的记账提醒").assertIsDisplayed()
            label("1/5").assertIsDisplayed()
            assertNoGrants()
            capture("02-setup.png")
            if (side == "after") {
                label("先不开提醒，继续配置").assertIsDisplayed().performClick()
                label("开启通知使用权").assertIsDisplayed()
                label("2/5").assertIsDisplayed()
                assertNoGrants()
                capture("03-deferred.png")
            }
        }
    }

    private fun findDeny(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && node.isClickable &&
            (node.viewIdResourceName?.endsWith(":id/permission_deny_button") == true ||
             node.text?.toString()?.lowercase().orEmpty().replace('’', '\'') in setOf("don't allow", "不允许", "拒绝"))) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            findDeny(child)?.let { return it }
        }
        return null
    }

    @Test
    fun denyReminderThenContinue() {
        check(side == "after")
        ActivityScenario.launch(MainActivity::class.java).use {
            label("开启自动记账").performScrollTo().assertIsDisplayed().performClick()
            label("接收清衡的记账提醒").assertIsDisplayed()
            label("允许通知").assertIsDisplayed().performClick()
            val automation = instrumentation.uiAutomation
            val info = automation.serviceInfo
            info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            var denied = false
            val deadline = SystemClock.elapsedRealtime() + 12_000
            while (!denied && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(150)
                val root = automation.rootInActiveWindow ?: continue
                if (root.packageName?.toString().orEmpty() !in setOf("com.android.permissioncontroller",
                    "com.google.android.permissioncontroller")) continue
                denied = findDeny(root)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            check(denied) { "No recognized Android deny button; no alternate choice was clicked" }
            label("提醒未开启，你仍可继续配置。").assertIsDisplayed()
            assertNoGrants()
            capture("04-denied.png")
            label("先不开提醒，继续配置").assertIsDisplayed().performClick()
            label("开启通知使用权").assertIsDisplayed()
            label("2/5").assertIsDisplayed()
            assertNoGrants()
            capture("05-continued.png")
        }
    }
}
