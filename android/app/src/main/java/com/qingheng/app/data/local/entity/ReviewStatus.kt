package com.qingheng.app.data.local.entity

/**
 * 审核状态（review status）的唯一词表。
 *
 * 数据库默认值、编辑页校验、上传白名单、备份恢复、同步拉取和统计/预算过滤
 * 都必须引用这里的常量或集合，不允许再写裸字符串。新增状态时先改这里，
 * 再同步修改 `backend/review_status.py` 与协议测试。
 *
 * 词表本身包含全部历史值：
 * - [REFUND] 由采集/导入/用户选择产生，服务端也接受（2026-12 之前的客户端
 *   会把它改写成 excluded 或直接丢掉，这是被修复的数据改写）；
 * - [DUPLICATE] 是旧账本/备份里可能出现的「已确认重复」，读和上传必须原样保留；
 * - [POSSIBLE_DUPLICATE] 是采集链路自动写入的待复核状态，不出现在下拉框里。
 */
object ReviewStatus {
    const val UNVERIFIED = "unverified"
    const val CONFIRMED = "confirmed"
    const val EXCLUDED = "excluded"
    const val TRANSFER = "transfer"
    const val REFUND = "refund"
    const val POSSIBLE_DUPLICATE = "possible_duplicate"
    const val DUPLICATE = "duplicate"

    /** 全部合法值：本地可存、可上传、可备份恢复的集合。 */
    val ALL: List<String> = listOf(
        UNVERIFIED,
        CONFIRMED,
        EXCLUDED,
        TRANSFER,
        REFUND,
        POSSIBLE_DUPLICATE,
        DUPLICATE,
    )

    /** 数据库/备份/同步能够识别的值。 */
    val STORED: Set<String> = ALL.toSet()

    /** 上传协议接受的值：与 [STORED] 相同，不允许上传层再做裁剪。 */
    val UPLOADABLE: Set<String> = STORED

    /** 用户可以在编辑页主动选择的状态；自动状态不在下拉框里。 */
    val USER_SELECTABLE: List<String> = listOf(
        UNVERIFIED,
        CONFIRMED,
        EXCLUDED,
        TRANSFER,
        REFUND,
    )

    /** 统计页口径：确认重复和待复核重复都不计入。 */
    val NOT_COUNTED_IN_STATS: Set<String> = setOf(
        EXCLUDED,
        POSSIBLE_DUPLICATE,
        DUPLICATE,
    )

    /**
     * 预算/订阅/日历口径：转账与退款也不计入实际消费。
     * 旧实现漏掉了 [DUPLICATE]，导致已确认重复的旧记录被重复计入预算。
     */
    val NOT_COUNTED_IN_BUDGET: Set<String> = setOf(
        EXCLUDED,
        TRANSFER,
        REFUND,
        POSSIBLE_DUPLICATE,
        DUPLICATE,
    )

    /** 账单页顶部合计口径：现金流合计包含转账，但排除退款和重复。 */
    val NOT_COUNTED_IN_LEDGER_TOTALS: Set<String> = setOf(
        EXCLUDED,
        REFUND,
        POSSIBLE_DUPLICATE,
        DUPLICATE,
    )

    /** 拉到这些状态说明服务器已经对重复做出决定，本地 duplicateOfId 标记应清除。 */
    val CLEARS_LOCAL_DUPLICATE_MARKER: Set<String> = setOf(
        CONFIRMED,
        EXCLUDED,
        TRANSFER,
        REFUND,
        DUPLICATE,
    )

    /** 不允许作为自动合并目标、也不允许被合并掉的状态。 */
    val NON_MERGEABLE: Set<String> = setOf(
        EXCLUDED,
        TRANSFER,
        REFUND,
        DUPLICATE,
    )

    /** 跨通道匹配时不能当作「另一条通道的原始记录」的状态。 */
    val SKIPPED_IN_CAPTURE_MATCH: Set<String> = setOf(
        EXCLUDED,
        POSSIBLE_DUPLICATE,
        DUPLICATE,
    )

    fun isKnown(value: String): Boolean = value in STORED
}
