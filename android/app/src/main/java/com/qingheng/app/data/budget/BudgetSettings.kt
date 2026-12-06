package com.qingheng.app.data.budget

// 用户配置的预算（月维度）
data class BudgetSettings(
    val monthlyTotalCents: Long = 0L,   // 总月预算（0 = 未设置）
    /**
     * 各分类月预算（只含已设置的）。Key is the category catalog id — the same
     * namespace `transactions.category` uses, so a custom parent category can
     * hold a budget too. Built-in keys are the enum names, which keeps every
     * previously stored `cat_FOOD_2026-11` preference valid without migration.
     */
    val perCategory: Map<String, Long> = emptyMap(),
)
