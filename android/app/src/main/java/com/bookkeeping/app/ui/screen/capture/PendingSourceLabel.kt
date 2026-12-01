package com.bookkeeping.app.ui.screen.capture

import com.bookkeeping.app.i18n.tr
import com.bookkeeping.app.notification.capture.CaptureCandidate

/**
 * 「这笔是怎么采到的」说明行：只陈述已经知道的事实，绝不根据金额或时间猜商户。
 *
 * 纯 Kotlin（不依赖 Compose / 视图），Compose 侧只把这个字符串放进 Text，
 * 这样判据可以在 JVM 单测里逐条覆盖。
 */
object PendingSourceLabel {

    /** 采集方式与「商户未识别」之间固定用中点分隔，中英文都读得通。 */
    private const val SECTION_SEPARATOR = " · "

    /**
     * @param platform 平台，对应 [CaptureCandidate.paymentPlatform]（WECHAT / ALIPAY / UNKNOWN）
     * @param intakeMethod 采集方式，对应 [CaptureCandidate.intakeMethod]
     * @param merchantBlank 商户输入框当前是否为空；只有为空才追加「商户未识别」
     */
    fun label(platform: String?, intakeMethod: String?, merchantBlank: Boolean): String = buildString {
        append(tr("来源："))
        append(source(platform, intakeMethod))
        if (merchantBlank) {
            append(SECTION_SEPARATOR)
            append(tr("商户未识别"))
        }
    }

    /** 平台已知就写平台，采集方式已知也写通道；两者都未知只写「未识别」，不编造。 */
    private fun source(platform: String?, intakeMethod: String?): String {
        val platformLabel = when (platform) {
            CaptureCandidate.PLATFORM_WECHAT -> tr("微信")
            CaptureCandidate.PLATFORM_ALIPAY -> tr("支付宝")
            else -> null
        }
        val intakeLabel = when (intakeMethod) {
            CaptureCandidate.INTAKE_NOTIFICATION -> tr("通知")
            CaptureCandidate.INTAKE_SMS -> tr("短信")
            CaptureCandidate.INTAKE_ACCESSIBILITY -> tr("页面识别")
            CaptureCandidate.INTAKE_MEDIASTORE,
            CaptureCandidate.INTAKE_SHARE,
            CaptureCandidate.INTAKE_PHOTO_PICKER -> tr("截图")
            else -> null
        }
        return when {
            platformLabel != null && intakeLabel != null -> platformWithIntake(platformLabel, intakeLabel)
            platformLabel != null -> platformLabel
            intakeLabel != null -> intakeLabel
            else -> tr("未识别")
        }
    }

    /**
     * 中文「微信页面识别」按短语连写；英文是两个独立名词（WeChat / Page recognition），
     * 直接相连会读成一个词，所以英文用中点分隔。
     * 判据取自渲染后的平台名是否含非 ASCII 字符，不依赖全局语言状态，单测结果稳定。
     */
    private fun platformWithIntake(platform: String, intake: String): String =
        if (platform.any { it.code > 0x7F }) platform + intake else "$platform$SECTION_SEPARATOR$intake"
}
