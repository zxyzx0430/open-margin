package com.bookkeeping.app.eval

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bookkeeping.app.notification.accessibility.AccessibilityExtractor
import com.bookkeeping.app.notification.accessibility.AlipayTransferExtractor
import com.bookkeeping.app.notification.accessibility.WechatRedPacketExtractor
import com.bookkeeping.app.notification.accessibility.WechatTransferExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The legacy service extractors consume Android-native accessibility nodes. */
@RunWith(AndroidJUnit4::class)
class LegacyCaptureEvalTest {
    @Test
    fun transferAndRedPacketFallbacks() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("openMarginLegacyEval") == "true")
        val fixtures = listOf(
            Fixture(WechatTransferExtractor(), "微信转账 老乔转给你 ￥81.20 已收钱",
                "微信转账 转账给老乔 ￥81.20 对方已收钱", 8120, "TRANSFER"),
            Fixture(WechatRedPacketExtractor(), "红包详情 乔乔的祝福 ￥6.35 已存入零钱",
                "红包详情 你发出红包 ￥6.35 对方待领取", 635, "GIFT"),
            Fixture(AlipayTransferExtractor(), "转账详情 来自钟阿姨  ￥58.29 已到账",
                "转账详情 转账给钟阿姨 ￥58.29 付款成功", 5829, "TRANSFER"),
        )
        for (fixture in fixtures) {
            val incoming = node(fixture.extractor, fixture.incoming)
            assertEquals(fixture.cents, incoming?.amountCents)
            assertEquals("INCOME", incoming?.type)
            assertEquals(fixture.category, incoming?.category)
            assertNull(node(fixture.extractor, fixture.otherSide))
        }
    }

    @Suppress("DEPRECATION")
    private fun node(extractor: AccessibilityExtractor, text: String) =
        AccessibilityNodeInfo.obtain().let { info ->
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            try {
                info.text = text
                info.packageName = extractor.packageName
                event.packageName = extractor.packageName
                extractor.extract(info, event)
            } finally {
                event.recycle()
                info.recycle()
            }
        }

    private data class Fixture(
        val extractor: AccessibilityExtractor,
        val incoming: String,
        val otherSide: String,
        val cents: Long,
        val category: String,
    )
}
