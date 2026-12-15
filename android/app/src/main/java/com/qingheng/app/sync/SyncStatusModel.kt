package com.qingheng.app.sync

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.i18n.tr
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 同步状态与冲突对比的纯逻辑。
 *
 * 设置页原来把「状态」「冲突列表」「服务器地址/密钥/立即同步」塞进同一个弹窗，
 * 用户想看失败原因和想改密钥时进的是同一个地方，容易误改密钥。拆成状态页和设置页
 * 之后，「现在是什么状态」「这一笔哪几个字段不一致」必须先在这里算清楚，
 * 界面只负责排版，不靠字符串包含去猜。
 */

/** 状态页顶部唯一的状态词。只写状态，不写解释。 */
internal enum class SyncStateKind(val label: String) {
    NOT_ENABLED("同步未开启"),
    NOT_CONFIGURED("未配置"),
    NEVER_RUN("尚未同步"),
    OK("同步正常"),
    RETRY("同步异常"),
    BLOCKED("同步已阻断"),
    AUTH("授权失败"),
    REAUTH("需要重新认证");

    /**
     * 需要回同步设置页改地址/密钥的状态。网络类异常（RETRY）不在此列：
     * 那种情况点「立即同步」重试即可，去设置页没有可改的东西。
     */
    val needsReconnect: Boolean
        get() = this == NOT_ENABLED || this == NOT_CONFIGURED ||
            this == AUTH || this == BLOCKED || this == REAUTH

    /** 是否具备发起同步的前提（开关已开、地址和密钥有效），与成功与否无关。 */
    val syncAvailable: Boolean
        get() = this != NOT_ENABLED && this != NOT_CONFIGURED && this != REAUTH
}

internal object SyncState {
    /** 与 TransactionSyncWorker 的校验保持一致：HTTPS 地址 + 至少 16 位密钥。 */
    fun isConfigured(url: String?, token: String?): Boolean =
        !url.isNullOrBlank() &&
            url.trim().startsWith("https://") &&
            (token?.length ?: 0) >= MIN_TOKEN_LENGTH

    /**
     * 状态判定顺序：开关 → 配置 → 结构化结果码 → 历史记录。
     * 只有 CONFIG 需要结合开关才能区分「同步未开启」和「未配置」。
     */
    fun of(
        enabled: Boolean,
        configured: Boolean,
        code: SyncResultCode?,
        lastSuccessMs: Long,
        needsReauth: Boolean = false,
    ): SyncStateKind = when {
        !enabled -> SyncStateKind.NOT_ENABLED
        // 解密/迁移失败绝不能落进「未配置」：那会让用户以为从没配对过。
        needsReauth -> SyncStateKind.REAUTH
        !configured -> SyncStateKind.NOT_CONFIGURED
        code == SyncResultCode.OK -> SyncStateKind.OK
        code == SyncResultCode.RETRY -> SyncStateKind.RETRY
        code == SyncResultCode.BLOCKED -> SyncStateKind.BLOCKED
        code == SyncResultCode.AUTH -> SyncStateKind.AUTH
        code == SyncResultCode.CONFIG -> SyncStateKind.NOT_CONFIGURED
        lastSuccessMs > 0L -> SyncStateKind.OK
        else -> SyncStateKind.NEVER_RUN
    }

    /** 旧版本只写了 last_result，没有结构化结果码；关键词只用于回退。 */
    fun legacyFailed(message: String): Boolean =
        message.contains("失败") || message.contains("异常") ||
            message.contains("不可用") || message.contains("401") || message.contains("403")

    const val MIN_TOKEN_LENGTH = 16
}

/** 冲突一侧的展示字段；服务器侧从 conflict_server_preview 解析而来。 */
internal data class SyncConflictSide(
    val recordId: String = "",
    val timestampMs: Long? = null,
    val merchant: String? = null,
    val amountCents: Long? = null,
    val currency: String? = null,
    val category: String? = null,
    val direction: String? = null,
    val reviewStatus: String? = null,
    val source: String? = null,
    val needsTimeCheck: Boolean? = null,
    // Server: null preserves links, [] clears them. Phone: null means still loading.
    val tags: List<String>? = null,
    val usesDefaults: Boolean = false,
    val partialCatalog: Boolean = false,
    val invalid: Boolean = false,
)

internal enum class SyncConflictField(val label: String) {
    TIME("日期时间不同："),
    MERCHANT("商户不同："),
    AMOUNT("金额不同："),
    CATEGORY("分类不同："),
    DIRECTION("收支方向不同："),
    REVIEW("统计状态不同："),
    SOURCE("来源不同："),
    TIME_CHECK("时间确认状态不同："),
    TAGS("标签不同："),
}

internal object SyncConflictDiff {
    /** Only compare fields that sync actually applies. An empty diff is not proof of equality. */
    fun differingFields(
        phone: SyncConflictSide,
        server: SyncConflictSide,
    ): List<SyncConflictField> = buildList {
        if (phone.timestampMs != null && server.timestampMs != null &&
            phone.timestampMs != server.timestampMs
        ) {
            add(SyncConflictField.TIME)
        }
        if (phone.merchant.orEmpty().trim() != server.merchant.orEmpty().trim()) {
            add(SyncConflictField.MERCHANT)
        }
        if (phone.amountCents != server.amountCents ||
            phone.currency.orEmpty() != server.currency.orEmpty()
        ) {
            add(SyncConflictField.AMOUNT)
        }
        if (phone.category.orEmpty() != server.category.orEmpty()) {
            add(SyncConflictField.CATEGORY)
        }
        if (server.direction != null && phone.direction != server.direction) add(SyncConflictField.DIRECTION)
        if (server.reviewStatus != null && phone.reviewStatus != server.reviewStatus) add(SyncConflictField.REVIEW)
        if (server.source != null && phone.source != server.source) add(SyncConflictField.SOURCE)
        if (server.needsTimeCheck != null && phone.needsTimeCheck != server.needsTimeCheck) {
            add(SyncConflictField.TIME_CHECK)
        }
        if (server.tags != null && phone.tags != null && !SyncPayloadPolicy.sameTags(phone.tags, server.tags)) {
            add(SyncConflictField.TAGS)
        }
    }
}

internal fun conflictFieldLine(
    field: SyncConflictField,
    phone: SyncConflictSide,
    server: SyncConflictSide,
): String {
    fun value(side: SyncConflictSide): String = when (field) {
        SyncConflictField.TIME -> side.timestampMs?.let {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA).format(Date(it))
        } ?: "—"
        SyncConflictField.MERCHANT -> formatConflictMerchant(side.merchant)
        SyncConflictField.AMOUNT -> formatConflictAmount(side.amountCents, side.currency)
        SyncConflictField.CATEGORY -> formatConflictCategory(side.category)
        SyncConflictField.DIRECTION -> when (side.direction) {
            "EXPENSE" -> tr("支出")
            "INCOME" -> tr("收入")
            else -> "—"
        }
        SyncConflictField.REVIEW -> side.reviewLabel()
        SyncConflictField.SOURCE -> when (side.source) {
            "WECHAT" -> tr("微信")
            "ALIPAY" -> tr("支付宝")
            "BANK_SMS" -> tr("银行短信")
            "MANUAL" -> tr("手动")
            "OTHER" -> tr("其他")
            else -> "—"
        }
        SyncConflictField.TIME_CHECK -> when (side.needsTimeCheck) {
            true -> tr("时间待确认")
            false -> tr("时间无需确认")
            null -> "—"
        }
        SyncConflictField.TAGS -> side.tags?.joinToString("、")?.ifEmpty { tr("无标签") } ?: "—"
    }
    return tr(field.label) + tr("本机") + " " + value(phone) +
        " / " + tr("服务器") + " " + value(server)
}

private fun SyncConflictSide.reviewLabel(): String {
    val status = reviewStatus ?: return tr("状态未知")
    val label = when (status) {
        ReviewStatus.CONFIRMED -> tr("已确认")
        ReviewStatus.UNVERIFIED -> tr("未核实")
        ReviewStatus.TRANSFER -> tr("转账")
        ReviewStatus.REFUND -> tr("退款")
        ReviewStatus.EXCLUDED -> return tr("不计入统计")
        ReviewStatus.DUPLICATE -> tr("已确认重复")
        ReviewStatus.POSSIBLE_DUPLICATE -> tr("待确认重复")
        else -> return tr("状态未知")
    }
    val impact = when {
        status in ReviewStatus.NOT_COUNTED_IN_STATS -> tr("不计入统计")
        currency != "CNY" -> tr("不计入人民币合计")
        status in ReviewStatus.NOT_COUNTED_IN_BUDGET -> tr("不计入消费预算")
        else -> tr("计入统计")
    }
    return "$label · $impact"
}

internal fun formatConflictTime(timestampMs: Long?): String =
    timestampMs?.takeIf { it > 0L }?.let {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(it))
    } ?: "—"

internal fun formatConflictAmount(amountCents: Long?, currency: String?): String {
    val cents = amountCents ?: return "—"
    val unit = currency?.takeIf { it.isNotBlank() } ?: "CNY"
    return "$unit " + String.format(Locale.CHINA, "%.2f", cents / 100.0)
}

internal fun formatConflictCategory(raw: String?): String {
    val value = raw?.takeIf { it.isNotBlank() } ?: return "—"
    // Custom category keys are already human-readable; only built-in keys translate.
    val display = TransactionCategory.fromKeyOrNull(value)?.displayName ?: value
    return tr(display)
}

internal fun formatConflictMerchant(raw: String?): String =
    raw?.takeIf { it.isNotBlank() } ?: "—"

/** 一行写全一侧：来源 · 日期时间 · 商户 · 金额。 */
internal fun conflictSideLine(sourceLabel: String, side: SyncConflictSide): String = listOf(
    sourceLabel,
    formatConflictTime(side.timestampMs),
    formatConflictMerchant(side.merchant),
    formatConflictAmount(side.amountCents, side.currency),
).joinToString(" · ")

/** 列表里只显示主机名：完整 HTTPS 地址放同步设置页，列表不展示/不从中间断行。 */
internal fun endpointHost(url: String?): String {
    val raw = url?.trim().orEmpty()
    if (raw.isBlank()) return ""
    val withoutScheme = raw.substringAfter("://", raw)
    return withoutScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
}

/** 相对时间：状态页只关心「多久以前」，不关心秒。 */
internal fun relativeSyncTime(
    timestampMs: Long,
    nowMs: Long = System.currentTimeMillis(),
): String {
    if (timestampMs <= 0L) return tr("尚未同步")
    val diff = (nowMs - timestampMs).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> tr("刚刚")
        diff < 3_600_000L -> String.format(
            Locale.getDefault(),
            tr("%d 分钟前"),
            diff / 60_000L,
        )
        diff < 86_400_000L -> String.format(
            Locale.getDefault(),
            tr("%d 小时前"),
            diff / 3_600_000L,
        )
        else -> DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(timestampMs))
    }
}
