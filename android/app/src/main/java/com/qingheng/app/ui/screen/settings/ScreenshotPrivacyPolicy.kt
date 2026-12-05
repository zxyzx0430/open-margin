package com.qingheng.app.ui.screen.settings

/**
 * The one sentence every place that mentions screenshots must carry.
 *
 * 1.49.2 lets a feedback send carry screenshots from the last 7 days, so the
 * old promise that originals never leave the phone is no longer true on its own.
 * The four sites (upload policy paragraph, about-sheet privacy paragraph, FAQ
 * privacy answer, FAQ screenshot answer) embed [LINE] and the English copy
 * embeds [ENGLISH_LINE] verbatim; ScreenshotPrivacyCopyTest pins that they
 * stay character-identical and that the old wording is gone.
 */
internal object ScreenshotPrivacyPolicy {
    const val LINE = "截图原图不上传，除非你在反馈里发送。"

    const val ENGLISH_LINE =
        "Original screenshots are not uploaded unless you send them with feedback."
}
