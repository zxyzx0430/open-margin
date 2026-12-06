package com.qingheng.app

import com.qingheng.app.i18n.EnglishUiText
import com.qingheng.app.sync.SyncConflictDiff
import com.qingheng.app.sync.SyncConflictField
import com.qingheng.app.sync.SyncConflictSide
import com.qingheng.app.sync.SyncResultCode
import com.qingheng.app.sync.SyncState
import com.qingheng.app.sync.SyncStateKind
import com.qingheng.app.sync.endpointHost
import com.qingheng.app.sync.formatConflictAmount
import com.qingheng.app.sync.relativeSyncTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 状态判定与冲突对比是「状态页说什么」的唯一来源，必须能脱离 Compose 单测。
 */
class SyncStatusPolicyTest {

    @Test
    fun disabledSyncWinsOverEverythingElse() {
        assertEquals(
            SyncStateKind.NOT_ENABLED,
            SyncState.of(enabled = false, configured = true, code = SyncResultCode.AUTH, lastSuccessMs = 1L),
        )
    }

    @Test
    fun invalidCredentialsReadAsNotConfigured() {
        assertEquals(
            SyncStateKind.NOT_CONFIGURED,
            SyncState.of(enabled = true, configured = false, code = null, lastSuccessMs = 0L),
        )
        // Worker 关闭同步时也会写 CONFIG；开关关着的时候仍然先说「同步未开启」。
        assertEquals(
            SyncStateKind.NOT_CONFIGURED,
            SyncState.of(enabled = true, configured = true, code = SyncResultCode.CONFIG, lastSuccessMs = 5L),
        )
    }

    @Test
    fun decryptFailureIsVisibleAsReauthInsteadOfNotConfigured() {
        // 密文解不开时 configured=false，但绝不能显示成「未配置」。
        assertEquals(
            SyncStateKind.REAUTH,
            SyncState.of(
                enabled = true,
                configured = false,
                code = null,
                lastSuccessMs = 0L,
                needsReauth = true,
            ),
        )
        // 开关关着仍然先说「同步未开启」，和原有优先级一致。
        assertEquals(
            SyncStateKind.NOT_ENABLED,
            SyncState.of(
                enabled = false,
                configured = false,
                code = null,
                lastSuccessMs = 0L,
                needsReauth = true,
            ),
        )
        // 可解密的凭据不受历史 REAUTH 结果码影响，避免重新配对后一直显示旧错误。
        assertEquals(
            SyncStateKind.OK,
            SyncState.of(
                enabled = true,
                configured = true,
                code = SyncResultCode.REAUTH,
                lastSuccessMs = 1L,
            ),
        )
    }

    @Test
    fun structuredCodeDrivesStatusWord() {
        assertEquals(
            SyncStateKind.OK,
            SyncState.of(true, true, SyncResultCode.OK, 0L),
        )
        assertEquals(SyncStateKind.RETRY, SyncState.of(true, true, SyncResultCode.RETRY, 0L))
        assertEquals(SyncStateKind.BLOCKED, SyncState.of(true, true, SyncResultCode.BLOCKED, 0L))
        assertEquals(SyncStateKind.AUTH, SyncState.of(true, true, SyncResultCode.AUTH, 0L))
    }

    @Test
    fun noCodeFallsBackToLastSuccess() {
        assertEquals(SyncStateKind.NEVER_RUN, SyncState.of(true, true, null, 0L))
        assertEquals(SyncStateKind.OK, SyncState.of(true, true, null, 1_000L))
    }

    @Test
    fun configurationMatchesWorkerValidation() {
        assertTrue(SyncState.isConfigured("https://pc.tailnet.ts.net/finance", "0123456789abcdef"))
        assertFalse(SyncState.isConfigured("http://pc.tailnet.ts.net/finance", "0123456789abcdef"))
        assertFalse(SyncState.isConfigured("https://pc.tailnet.ts.net/finance", "short"))
        assertFalse(SyncState.isConfigured("", ""))
        assertFalse(SyncState.isConfigured(null, null))
    }

    @Test
    fun reconnectOnlyOfferedWhenSettingsCanFixIt() {
        assertTrue(SyncStateKind.NOT_CONFIGURED.needsReconnect)
        assertTrue(SyncStateKind.AUTH.needsReconnect)
        assertTrue(SyncStateKind.BLOCKED.needsReconnect)
        assertTrue(SyncStateKind.NOT_ENABLED.needsReconnect)
        assertTrue(SyncStateKind.REAUTH.needsReconnect)
        // 网络类异常：点「立即同步」重试即可，去设置页没有可改的东西。
        assertFalse(SyncStateKind.RETRY.needsReconnect)
        assertFalse(SyncStateKind.OK.needsReconnect)
        assertTrue(SyncStateKind.OK.syncAvailable)
        assertTrue(SyncStateKind.RETRY.syncAvailable)
        assertFalse(SyncStateKind.NOT_ENABLED.syncAvailable)
        assertFalse(SyncStateKind.NOT_CONFIGURED.syncAvailable)
        assertFalse(SyncStateKind.REAUTH.syncAvailable)
    }

    @Test
    fun conflictDiffNamesEveryChangedField() {
        val phone = SyncConflictSide(
            timestampMs = 1_700_000_000_000L,
            merchant = "星巴克",
            amountCents = 1_200L,
            currency = "CNY",
            category = "FOOD",
        )
        val server = SyncConflictSide(
            timestampMs = 1_700_000_060_000L,
            merchant = "Starbucks",
            amountCents = 1_800L,
            currency = "CNY",
            category = "SHOPPING",
        )
        assertEquals(
            listOf(
                SyncConflictField.TIME,
                SyncConflictField.MERCHANT,
                SyncConflictField.AMOUNT,
                SyncConflictField.CATEGORY,
            ),
            SyncConflictDiff.differingFields(phone, server),
        )
    }

    @Test
    fun identicalContentIsNotPresentedAsDifference() {
        val side = SyncConflictSide(
            timestampMs = 1_700_000_000_000L,
            merchant = "星巴克",
            amountCents = 1_200L,
            currency = "CNY",
            category = "FOOD",
        )
        assertTrue(SyncConflictDiff.differingFields(side, side.copy()).isEmpty())
        // 金额相同但币种不同，仍然是金额项不一致。
        assertEquals(
            listOf(SyncConflictField.AMOUNT),
            SyncConflictDiff.differingFields(side, side.copy(currency = "USD")),
        )
    }

    @Test
    fun unknownTimestampDoesNotFakeADifference() {
        val phone = SyncConflictSide(timestampMs = null, merchant = "星巴克", amountCents = 1_200L)
        val server = SyncConflictSide(timestampMs = 1_700_000_000_000L, merchant = "星巴克", amountCents = 1_200L)
        assertFalse(SyncConflictDiff.differingFields(phone, server).contains(SyncConflictField.TIME))
    }

    @Test
    fun amountAndRelativeTimeUseFixedFormats() {
        assertEquals("CNY 12.00", formatConflictAmount(1_200L, "CNY"))
        assertEquals("CNY 3.00", formatConflictAmount(300L, "CNY"))
        assertEquals("—", formatConflictAmount(null, "CNY"))
        val now = 1_700_000_000_000L
        assertEquals("刚刚", relativeSyncTime(now - 5_000L, now))
        assertEquals("3 分钟前", relativeSyncTime(now - 3 * 60_000L, now))
        assertEquals("2 小时前", relativeSyncTime(now - 2 * 3_600_000L, now))
        assertEquals("尚未同步", relativeSyncTime(0L, now))
    }

    @Test
    fun everyNewSyncLabelHasEnglishText() {
        // 新增文案必须同时给英文，否则英文界面会漏出中文。
        val labels = listOf(
            "同步状态", "待处理", "操作", "重新连接", "最近一次结果", "展开", "复制", "已复制",
            "冲突 %d/%d", "本机", "服务器", "本机这笔记录已不在待上传列表",
            "服务器上找不到这条记录", "不一致", "内容相同，仅版本号不同",
            "日期时间不同：", "商户不同：", "金额不同：", "分类不同：",
            "稍后处理", "稍后处理，仍在待处理列表", "尚未成功同步",
            "%d 笔修改待上传", "%d 笔冲突", "%d 笔待上传",
            "%d 笔冲突待处理，每个按钮只影响对应的一笔", "没有待上传的修改",
            "没有需要逐笔核对的冲突", "无待上传", "逐笔核对后才能继续同步",
            "还有 %d 笔，处理完当前项目后继续查看", "待上传 ",
            "服务器地址、设备同步密钥、双向同步开关", "更换服务器",
            "换地址等于换账本，本地记录不会自动迁移。",
            "换地址等于换账本，本地记录不会自动迁移。请先在原服务器备份并迁移数据；已成功同步的手机不能直接换服务器。",
            "我已备份，继续更换", "已清空地址和密钥：填写新服务器地址和密钥后再保存",
            "短信与 ROM 设置可选",
            "需要重新认证", "同步凭据无法安全保存，请重新登录同步",
            "同步凭据无法解密，请重新登录同步",
            "同步凭据需要重新认证，请重新配对服务器",
        )
        labels.forEach { label ->
            assertTrue("Missing English UI label: $label", EnglishUiText.hasTranslation(label))
        }
        assertEquals("Sync status", EnglishUiText.translate("同步状态"))
        assertEquals("Amount differs: ", EnglishUiText.translate("金额不同："))
        assertEquals("Reconnect", EnglishUiText.translate("重新连接"))
    }

    @Test
    fun separatedPendingNumbersReadDifferently() {
        // 待上传和冲突是两件事，文案不能糊在一起。
        assertEquals(
            "Synced; 4 changes still to upload",
            EnglishUiText.translate("已同步；还有 4 笔修改待上传"),
        )
        assertEquals(
            "2 conflicts need review; other changes were uploaded",
            EnglishUiText.translate("有 2 笔冲突待处理；其余修改已上传"),
        )
    }

    @Test
    fun shortenedSettingsRowCopyHasEnglishText() {
        // 设置页标题/副标题都只允许一行，长句已缩短；缩短后的文案同样要双语。
        val labels = listOf(
            "未配置服务器", "微信 / 支付宝 CSV", "修改分类即记住", "通知栏显示采集状态",
            "入账后弹出提醒", "连接状态与通知排查", "自启动与省电策略", "常驻状态与提醒",
            "抓取支付通知", "识别支付页面", "转账与红包入账", "可选，银行短信",
        )
        labels.forEach { label ->
            assertTrue("Missing English UI label: $label", EnglishUiText.hasTranslation(label))
        }
    }

    @Test
    fun keepAliveDialogCopyHasEnglishText() {
        // 常驻运行状态弹窗重设计后的全部文案；英文界面不能漏出中文。
        val labels = listOf(
            "常驻运行状态", "常驻通知", "在通知栏显示采集状态", "已连接", "未连接", "正在确认",
            "去系统设置检查通知权限",
            "关闭后通知栏不再显示采集状态，采集本身不受影响。",
            "通知栏没有显示？",
            "允许「常驻 / 持续通知」",
            "小米 / Redmi / POCO：应用信息 → 通知 → 永久通知",
            "开启自启动，电池策略设为「无限制」",
            "打开系统通知设置", "%d 分钟", "%d 小时 %02d 分钟", "%d 天",
            "显示自动记账采集是否在运行",
        )
        labels.forEach { label ->
            assertTrue("Missing English UI label: $label", EnglishUiText.hasTranslation(label))
        }
    }

    @Test
    fun endpointHostKeepsOnlyTheHostName() {
        // 列表只显示主机名；完整地址留给同步设置页。
        assertEquals("zxyzx.bbroot.com", endpointHost("https://zxyzx.bbroot.com/finance"))
        assertEquals("192.168.1.5:8443", endpointHost("https://192.168.1.5:8443/finance"))
        assertEquals("", endpointHost(""))
        assertEquals("", endpointHost(null))
        assertEquals("zxyzx.bbroot.com", endpointHost("https://zxyzx.bbroot.com"))
    }
}
