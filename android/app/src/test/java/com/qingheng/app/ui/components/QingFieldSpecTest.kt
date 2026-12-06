package com.qingheng.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 锁住账单表单字段的统一规格：标签在框外、实底无描边、聚焦 1dp 主色描边、
 * 备注空态一行高最多六行。AC-30 / AC-30b 的取值一旦被改动，这里先红。
 *
 * 纯 Kotlin 规格（[QingFieldSpec]）不依赖 Compose，本测试在 JVM 上直接跑；
 * 与主题 token 的对齐另见 QingV3TokensTest。
 */
class QingFieldSpecTest {
    @Test fun labelSitsOutsideTheControl() {
        assertEquals(12f, QingFieldSpec.LABEL_SIZE_SP, 0f)
        assertEquals(6f, QingFieldSpec.LABEL_GAP_DP, 0f)
    }

    @Test fun controlUsesTheCanonicalRadiusAndPadding() {
        assertEquals(14f, QingFieldSpec.CONTROL_RADIUS_DP, 0f)
        assertEquals(16f, QingFieldSpec.CONTROL_HORIZONTAL_PADDING_DP, 0f)
        assertEquals(14f, QingFieldSpec.CONTROL_VERTICAL_PADDING_DP, 0f)
        assertEquals(48f, QingFieldSpec.CONTROL_MIN_HEIGHT_DP, 0f)
    }

    @Test fun valuesUseBodyLargeAndAmountUsesRowAmount() {
        assertEquals(16f, QingFieldSpec.VALUE_SIZE_SP, 0f)
        assertEquals(16f, QingFieldSpec.AMOUNT_VALUE_SIZE_SP, 0f)
        assertEquals(16f, QingFieldSpec.valueSizeSp(isAmount = false), 0f)
        assertEquals(16f, QingFieldSpec.valueSizeSp(isAmount = true), 0f)
    }

    @Test fun focusBorderAppearsOnlyWhileFocused() {
        assertEquals(1f, QingFieldSpec.borderWidthDp(focused = true), 0f)
        assertEquals(0f, QingFieldSpec.borderWidthDp(focused = false), 0f)
        assertEquals(1f, QingFieldSpec.FOCUS_BORDER_WIDTH_DP, 0f)
        assertEquals(0f, QingFieldSpec.RESTING_BORDER_WIDTH_DP, 0f)
    }

    @Test fun noteStartsAtOneLineAndCapsAtSix() {
        assertEquals(1, QingFieldSpec.NOTE_MIN_LINES)
        assertEquals(6, QingFieldSpec.NOTE_MAX_LINES)
    }

    @Test fun formGridKeepsFourteenAndSixteen() {
        assertEquals(14f, QingFieldSpec.FIELD_GAP_DP, 0f)
        assertEquals(16f, QingFieldSpec.PAGE_HORIZONTAL_PADDING_DP, 0f)
    }
}
