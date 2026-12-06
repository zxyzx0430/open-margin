package com.qingheng.app.ui.screen.settings

import com.qingheng.app.backup.webdav.WebDavSettingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C5: the first-ever automatic backup failure must be visible in Settings. */
class WebDavBackupSubtitleTest {

    @Test
    fun firstAutoBackupFailureIsVisibleBeforeAnySuccess() {
        val snapshot = WebDavSettingsSnapshot(
            serverUrl = "https://dav.example.com/backup/",
            username = "user",
            password = "secret",
            lastBackupFailed = true,
            lastBackupFailureMs = 1_700_000_000_000L,
            lastBackupStatus = "自动备份失败：连接超时",
        )

        val text = webDavBackupSubtitle(snapshot) { "never formatted" }

        assertTrue(text.contains("自动备份失败"))
        assertTrue(text.contains("连接超时"))
        assertFalse("「已配置」不能再遮住失败", text.contains("已配置 ·"))
    }

    @Test
    fun successAfterFailureShowsTheBackupTimeAgain() {
        val snapshot = WebDavSettingsSnapshot(
            lastBackupMs = 1_700_000_000_000L,
            lastBackupStatus = "备份成功（3 笔账单）",
            lastBackupFailed = false,
        )

        val text = webDavBackupSubtitle(snapshot) { "2026-12-07 10:00" }

        assertTrue(text.contains("2026-12-07 10:00"))
    }

    @Test
    fun configuredWithoutAnyAttemptKeepsTheOriginalHint() {
        val snapshot = WebDavSettingsSnapshot(
            serverUrl = "https://dav.example.com/backup/",
            username = "user",
            password = "secret",
        )

        assertEquals("已配置 · 点击管理备份与恢复", webDavBackupSubtitle(snapshot) { "unused" })
    }
}
