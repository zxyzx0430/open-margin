package com.qingheng.app.ui.screen.settings

/**
 * The single source of truth for how the raw-text switch is described.
 *
 * The export really does carry notification content, SMS bodies, on-screen
 * recognized text and voice transcripts unredacted unless the switch is off, so
 * every place that explains the upload must say exactly the same sentence. The
 * call sites (settings entry explanation, drawer feedback segment, drawer
 * diagnostics segment, privacy explanation paragraph) embed [LINE] verbatim;
 * RawTextPolicyTest pins that they stay character-identical. The screenshot
 * counterpart, [ScreenshotPrivacyPolicy.LINE], follows the same rule in its
 * four call sites.
 */
internal object RawTextPolicy {
    const val LINE =
        "原始文本（通知内容、短信、页面识别文字、语音转写，未脱敏）：默认包含，发送前可以关掉。"

    const val SWITCH_LABEL = "包含原始文本（未脱敏）"
    const val SWITCH_SUBTITLE = "含通知内容、短信、页面识别文字、语音转写"

    /** The settings entry explanation: what an active send really uploads. */
    const val UPLOAD_POLICY_PARAGRAPH =
        "只有你主动点「直接发送给开发者」时，才会把最近 7 天的诊断日志传到清衡的自托管服务器。内容包括：每笔账的处理步骤和失败原因；待确认账单的金额、商户名和疑似重复标记；设备型号、Android 版本、App 版本；你填写的问题描述和可选联系方式；程序崩溃时的错误堆栈（只在你遇到过崩溃时才有）；以及原始文本（通知内容、短信、页面识别文字、语音转写，未脱敏）：默认包含，发送前可以关掉。如果你在反馈里附了截图，会连同最近 7 天的截图一起发送，发送前可以逐张移除。如果你是在诊断页按筛选范围发送的，还会带上当时的筛选条件和你输入的搜索词。不会包含你的完整账本、账户密码或通讯录；" +
            ScreenshotPrivacyPolicy.LINE

    /** The privacy explanation paragraph shown in the about sheet. */
    const val ABOUT_PRIVACY_PARAGRAPH =
        "账本只存在本机，开启同步后保存在你自己的服务器；语音转写在手机本地完成。只有你主动发送诊断日志时才会上传，最长保留 7 天；原始文本（通知内容、短信、页面识别文字、语音转写，未脱敏）：默认包含，发送前可以关掉。完整账本和账户密码不上传；" +
            ScreenshotPrivacyPolicy.LINE +
            "关掉原始文本开关后，金额与商户仍会保留。"
}
