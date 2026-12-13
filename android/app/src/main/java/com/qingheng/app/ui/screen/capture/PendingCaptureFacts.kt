package com.qingheng.app.ui.screen.capture

import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.ui.components.formatCny
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 「这张待确认卡从哪来、为什么在这」两行文字的纯格式化逻辑。
 *
 * 这里只陈述已经读到的证据：
 * - 来源只认三种取值：相册截图 / 通知 / 手动导入；识别不了就不写「来自」。
 * - 判定依据只写真实存在的字段（金额、平台、页面上明确印出的状态），
 *   缺哪项就少哪项，绝不按金额或时间猜。
 *
 * 不依赖 Compose / Android 视图，JVM 单测可直接钉住这些行为。
 */
internal object PendingCaptureFacts {

    private const val SEPARATOR = " · "

    /**
     * 卡片顶部一行：`来自相册截图 · 12月8日 01:53`。
     *
     * 时间取交易/通知自身的时间 [CaptureCandidate.eventTimeMs]，没有时退回
     * 采集时间 [CaptureCandidate.capturedAtMs]，不使用入库时间。
     */
    fun sourceLine(
        candidate: CaptureCandidate,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val moment = formatMoment(candidate.eventTimeMs ?: candidate.capturedAtMs, timeZone)
        val source = sourceLabel(candidate.intakeMethod) ?: return moment
        return tr("来自%s · %s").format(source, moment)
    }

    /**
     * 判定依据：`金额 ¥36.50 · 微信 · 支付成功`。
     *
     * 一项证据都没读到就返回 null，调用方据此不显示这一行。
     */
    fun evidenceLine(candidate: CaptureCandidate): String? {
        val items = mutableListOf<String>()
        candidate.amountCents?.let { items += tr("金额") + " " + formatCny(it) }
        platformLabel(candidate.paymentPlatform)?.let(items::add)
        // completionExplicit 为 false 时状态是从账单列表推断的，不是页面印出来的词，
        // 不能当作「实际读到的证据」展示。
        if (candidate.completionExplicit) {
            completionLabel(candidate.completionStatus)?.let(items::add)
        }
        return items.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR)
    }

    internal fun sourceLabel(intakeMethod: String?): String? = when (intakeMethod) {
        CaptureCandidate.INTAKE_MEDIASTORE -> tr("相册截图")
        CaptureCandidate.INTAKE_SHARE,
        CaptureCandidate.INTAKE_PHOTO_PICKER -> tr("手动导入")
        CaptureCandidate.INTAKE_NOTIFICATION,
        CaptureCandidate.INTAKE_SMS -> tr("通知")
        // ACCESSIBILITY 等旧通道不在三种来源内：宁可不写来源，也不编一个。
        else -> null
    }

    internal fun platformLabel(platform: String?): String? = when (platform) {
        CaptureCandidate.PLATFORM_WECHAT -> tr("微信")
        CaptureCandidate.PLATFORM_ALIPAY -> tr("支付宝")
        else -> null
    }

    internal fun completionLabel(status: String?): String? = when (status) {
        CaptureCandidate.COMPLETION_COMPLETED -> tr("支付成功")
        CaptureCandidate.COMPLETION_PENDING -> tr("交易处理中")
        CaptureCandidate.COMPLETION_CREATED -> tr("尚未扣款")
        CaptureCandidate.COMPLETION_CANCELLED -> tr("交易已取消")
        CaptureCandidate.COMPLETION_FAILED -> tr("交易失败")
        else -> null
    }

    internal fun formatMoment(epochMs: Long, timeZone: TimeZone): String =
        SimpleDateFormat("M月d日 HH:mm", Locale.CHINA)
            .apply { this.timeZone = timeZone }
            .format(Date(epochMs))
}
