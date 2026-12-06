package com.qingheng.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index
import androidx.room.ColumnInfo

// 一笔交易在数据库里的"行"。
// @Entity 告诉 Room "这个类对应数据库表"，表名是 transactions。
@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["remoteEventId"], unique = true),
        Index(value = ["sourceTransactionId"]),
    ],
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    // 金额（以"分"为单位）。金融领域标准：避免 Double 精度问题。
    // 例：1234 = 12.34 元
    val amountCents: Long,

    // 支出 / 收入。值是 TransactionType.name（"EXPENSE" / "INCOME"）
    val type: String,

    // 分类。值是 TransactionCategory.name（"FOOD" / "TRANSPORT" / ...）
    val category: String,

    // 商户名（"星巴克"、"麦当劳"），或交易备注。
    val merchant: String = "",

    // 用户自己填的备注
    val note: String = "",

    // 来源。值是 TransactionSource.name（"MANUAL" / "ALIPAY" / ...）
    val source: String,

    // 账户（"现金"/"支付宝"/"招商银行储蓄卡"），可空
    val account: String? = null,

    // 时间戳（毫秒），用于排序、按月统计
    val timestamp: Long,

    // Original currency is retained for remote transactions. Do not sum
    // unconverted USD/EUR cents into the CNY budget or totals.
    @ColumnInfo(defaultValue = "'CNY'")
    val currency: String = "CNY",

    // Added in Room v2. Local rows retain their IDs; remote records have a
    // stable server event ID. Neither token nor raw SMS text is synchronized.
    val remoteEventId: String? = null,
    @ColumnInfo(defaultValue = "0")
    val remoteRevision: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val syncDirty: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val syncDeleted: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val syncModifiedMs: Long = 0,
    // Single vocabulary: see ReviewStatus. The column default stays
    // 'unverified' for databases created by older app versions.
    @ColumnInfo(defaultValue = "'unverified'")
    val remoteReviewStatus: String = ReviewStatus.UNVERIFIED,
    val syncMutationId: String? = null,

    // Local-only link to a suspected duplicate. Never uploaded. Cleared when
    // the user confirms both records are real, or the row is deleted.
    val duplicateOfId: Long? = null,

    // Local-only merchant presentation metadata. The key points at a catalog
    // entry; the path is reserved for a cropped local icon. Neither is uploaded.
    val merchantIconKey: String? = null,
    val merchantIconPath: String? = null,

    // Official bill order ID, kept as structured evidence for import dedup.
    // Namespaces differ per payment platform, so pair it with `source`.
    // Local-only; not part of the sync payload.
    val sourceTransactionId: String? = null,

    // Local-only capture metadata for scanned rows. These fields are shown in
    // the ledger but never uploaded or rewritten by sync.
    val captureConfidence: Float? = null,
    val captureKind: String? = null,
    val captureObservedAtMs: Long? = null,

    // Local-only archived screenshot evidence filename inside filesDir/receipt_evidence/.
    // Never uploaded or overwritten by sync.
    val evidenceImageName: String? = null,

    // Bill-level provenance marker; follows ledger sync, never screenshot evidence.
    @ColumnInfo(defaultValue = "0")
    val eventTimeNeedsConfirmation: Boolean = false,
)

// 收入还是支出
enum class TransactionType { EXPENSE, INCOME }

// 来源：手动 / 各种自动渠道
enum class TransactionSource { MANUAL, ALIPAY, WECHAT, BANK_SMS, OTHER }

// 分类。先列常用的，后面可以扩展
enum class TransactionCategory(val displayName: String) {
    FOOD("餐饮"),
    TRANSPORT("交通"),
    SHOPPING("购物"),
    ENTERTAINMENT("娱乐"),
    HOUSING("住房"),
    UTILITIES("水电"),
    HEALTH("医疗"),
    EDUCATION("教育"),
    SUBSCRIPTION("会员订阅"),
    SALARY("工资"),
    BONUS("奖金"),
    INVESTMENT("理财"),
    INSURANCE("保险"),
    GIFT("红包"),
    TRANSFER("转账"),
    OTHER("其他");

    companion object {
        /**
         * Resolve a built-in key for display/fallback purposes without throwing.
         * Category keys in the ledger are first-class strings (custom categories
         * are not enum members), so callers must treat null as "not built in".
         */
        fun fromKeyOrNull(key: String): TransactionCategory? =
            entries.firstOrNull { it.name == key }
    }
}
