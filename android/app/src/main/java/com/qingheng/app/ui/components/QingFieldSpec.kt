package com.qingheng.app.ui.components

/**
 * 账单表单字段的唯一规格：标签在框外，控件是浅灰实底 + 14dp 圆角 + 无描边，
 * 聚焦时才有 1dp 主色描边。编辑账单与新增账单共用同一套，不允许再出现
 * 第二种输入框实现。
 *
 * 纯 Kotlin、无 Compose / Android 依赖，JVM 单测可直接锁住取值
 * （见 QingFieldSpecTest）。
 */
object QingFieldSpec {
    /** 标签：labelMedium 12sp / Medium。 */
    const val LABEL_SIZE_SP = 12f

    /** 标签底边到控件顶边的距离。 */
    const val LABEL_GAP_DP = 6f

    /** 控件圆角，对应 QingRadiusTokens.radiusControl。 */
    const val CONTROL_RADIUS_DP = 14f

    /** 控件内边距：左右 16dp。 */
    const val CONTROL_HORIZONTAL_PADDING_DP = 16f

    /** 控件内边距：上下 14dp。 */
    const val CONTROL_VERTICAL_PADDING_DP = 14f

    /** 单行控件最小高度。 */
    const val CONTROL_MIN_HEIGHT_DP = 48f

    /** 普通值字号：bodyLarge 16sp。 */
    const val VALUE_SIZE_SP = 16f

    /** 金额值字号：QingTypeTokens.rowAmount 16sp / SemiBold / tnum。 */
    const val AMOUNT_VALUE_SIZE_SP = 16f

    /** 聚焦描边宽度；失焦为 0（无描边）。 */
    const val FOCUS_BORDER_WIDTH_DP = 1f
    const val RESTING_BORDER_WIDTH_DP = 0f

    /** 表单字段之间的垂直间距。 */
    const val FIELD_GAP_DP = 14f

    /** 表单页面左右留白。 */
    const val PAGE_HORIZONTAL_PADDING_DP = 16f

    /** 备注：空态一行高，最多 6 行，之后内部滚动。 */
    const val NOTE_MIN_LINES = 1
    const val NOTE_MAX_LINES = 6

    /** 纯映射：聚焦状态 → 描边宽度（dp）。 */
    fun borderWidthDp(focused: Boolean): Float =
        if (focused) FOCUS_BORDER_WIDTH_DP else RESTING_BORDER_WIDTH_DP

    /** 纯映射：是否为金额字段 → 值字号（sp）。 */
    fun valueSizeSp(isAmount: Boolean): Float =
        if (isAmount) AMOUNT_VALUE_SIZE_SP else VALUE_SIZE_SP
}
