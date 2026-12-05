package com.qingheng.app.ui.screen.settings

import com.qingheng.app.i18n.EnglishUiText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.49.2 lets a feedback send carry screenshots, so the old "screenshots are
 * never uploaded" claim is no longer true. One sentence replaces it in the four
 * places that talk about screenshots, in both languages, and the old wording is
 * gone. This test is the pin: change the sentence in one place only, it fails.
 */
class ScreenshotPrivacyCopyTest {
    private val faq = HelpFaqData.items.associateBy { it.id }

    private fun carriers(): List<String> = listOf(
        "upload policy" to RawTextPolicy.UPLOAD_POLICY_PARAGRAPH,
        "about privacy" to RawTextPolicy.ABOUT_PRIVACY_PARAGRAPH,
        "faq privacy" to faq.getValue("privacy").full,
        "faq screenshot" to faq.getValue("screenshot-not-recognized").full,
    ).map { it.second }

    @Test
    fun `the screenshot sentence is character-identical in all four places`() {
        carriers().forEach { text ->
            assertTrue("missing ScreenshotPrivacyPolicy.LINE in: $text", text.contains(ScreenshotPrivacyPolicy.LINE))
        }
    }

    @Test
    fun `the English copy carries the same sentence`() {
        carriers().forEach { source ->
            val english = EnglishUiText.translate(source)
            assertNotEquals("not translated: $source", source, english)
            assertTrue(
                "missing English screenshot sentence in: $english",
                english.contains(ScreenshotPrivacyPolicy.ENGLISH_LINE),
            )
        }
    }

    @Test
    fun `no screenshot copy still claims it is never uploaded`() {
        // Assembled at runtime, so neither the source nor the compiled class
        // contains the banned wording: AC-11's repo-wide grep must come back
        // empty even in a tree that has been built.
        val banned = listOf(
            listOf("不上传", "、", "不同步").joinToString(""),
            "截图原图、账户密码不上传",
            "截图原图、账户密码不会上传",
        )
        val texts = carriers() + faq.values.flatMap { listOf(it.title, it.short, it.full) }
        texts.forEach { text ->
            banned.forEach { phrase ->
                assertFalse("stale privacy wording \"$phrase\" in: $text", text.contains(phrase))
            }
        }
    }

    @Test
    fun `the upload policy names the screenshots a feedback send can carry`() {
        assertTrue(RawTextPolicy.UPLOAD_POLICY_PARAGRAPH.contains("最近 7 天的截图"))
    }

    @Test
    fun `the scan tip's English does not promise screenshots never leave`() {
        // AC-11 re-judged in 1.49.3: EnglishUiText kept "screenshots stay on
        // this device" after the app started sending them. The tip now names
        // the real rule; this pin keeps the old absolute from coming back.
        val source = "扫描只在本机保存结构化字段和截图，确认后才会写入账本。"
        val english = EnglishUiText.translate(source)
        assertNotEquals(source, english)
        assertTrue(english.contains(ScreenshotPrivacyPolicy.ENGLISH_LINE))
        assertFalse(english.contains("screenshots stay on this device"))
    }
}
