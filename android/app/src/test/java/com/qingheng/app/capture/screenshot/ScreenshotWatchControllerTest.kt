package com.qingheng.app.capture.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotWatchControllerTest {
    @Test fun detectsHuaweiScreenshotsAndSvid() {
        assertTrue(ScreenshotWatchController.looksLikeScreenshot("Screenshot_20261124_121500.jpg", "Pictures/Screenshots/"))
        assertTrue(ScreenshotWatchController.looksLikeScreenshot("SVID_20261124_121500.jpg", "DCIM/"))
    }

    @Test fun detectsColorOsRealmeVivoAndIqooWithoutForegroundPackage() {
        val fileName = "Screenshot_2026-11-24-12-35-40.jpg"
        for (path in listOf("Pictures/Screenshots/", "DCIM/Screenshots/", "DCIM/截屏/")) {
            assertTrue(ScreenshotWatchController.looksLikeScreenshot(fileName, path))
            assertFalse(isOwnAppScreenshot(fileName, "com.qingheng.app.sync2"))
        }
    }

    @Test fun detectsXiaomiPackageNamesButSkipsOwnApp() {
        val wechat = "Screenshot_2026-11-24-12-35-40_com.tencent.mm.jpg"
        assertTrue(ScreenshotWatchController.looksLikeScreenshot(wechat, "DCIM/Screenshots/"))
        assertFalse(isOwnAppScreenshot(wechat, "com.qingheng.app"))
        assertTrue(isOwnAppScreenshot("Screenshot_2026-11-24_com.qingheng.app.sync2.jpg", "com.qingheng.app"))
    }

    @Test fun cameraPhotosAreNotScreenshots() {
        assertFalse(ScreenshotWatchController.looksLikeScreenshot("IMG_1234.jpg", "DCIM/Camera/"))
    }

    @Test fun pendingImagesNeverQualifyForWatermark() {
        assertFalse(isMediaRowReady(1))
        assertTrue(isMediaRowReady(0))
        val nowMs = 1_800_000_000_000L
        assertEquals(
            listOf(102L, 103L),
            nextIdsToScan(101L, listOf(100L, 102L, 103L).map { CatchUpRow(it, nowMs) }, nowMs),
        )
        // On a pending row, the sequential worker stops before 103 and keeps 101 as watermark.
        assertEquals(101L, watermarkAfterMediaRow(101L, 102L, false))
        assertEquals(102L, watermarkAfterMediaRow(101L, 102L, true))
        assertEquals(102L, watermarkAfterMediaRow(102L, 100L, true))
        assertEquals(101L, resolveBaselineId(101L, 103L))
    }

    @Test fun registrationFailureIsNeverReportedAsActive() {
        // 有权限、开关也开着，但 ContentObserver 注册失败：状态不能继续骗人。
        assertEquals(
            ScreenshotWatchController.State.REGISTRATION_FAILED,
            resolveWatchState(ScreenshotWatchPermissionPolicy.State.ACTIVE, registrationFailed = true),
        )
        assertEquals(
            ScreenshotWatchController.State.ACTIVE,
            resolveWatchState(ScreenshotWatchPermissionPolicy.State.ACTIVE, registrationFailed = false),
        )
        // 权限状态优先级更高：没权限时仍显示没权限。
        assertEquals(
            ScreenshotWatchController.State.PERMISSION_MISSING,
            resolveWatchState(
                ScreenshotWatchPermissionPolicy.State.PERMISSION_MISSING,
                registrationFailed = true,
            ),
        )
        assertEquals(
            ScreenshotWatchController.State.OFF,
            resolveWatchState(ScreenshotWatchPermissionPolicy.State.OFF, registrationFailed = true),
        )
    }
}
