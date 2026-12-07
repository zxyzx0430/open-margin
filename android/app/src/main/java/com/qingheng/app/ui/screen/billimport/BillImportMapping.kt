package com.qingheng.app.ui.screen.billimport

import com.qingheng.app.billimport.BillDirection
import com.qingheng.app.billimport.BillImportParser
import com.qingheng.app.billimport.BillImportPreview
import com.qingheng.app.billimport.BillImportRow
import com.qingheng.app.billimport.BillPreviewKind
import com.qingheng.app.billimport.BillSource
import com.qingheng.app.billimport.BillStatus
import com.qingheng.app.billimport.CsvReviewStatus
import com.qingheng.app.billimport.LedgerRowMatcher
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.merchant.MerchantIconCatalog
import com.qingheng.app.notification.CategoryClassifier
import com.qingheng.app.notification.ClassificationDirection
import com.qingheng.app.notification.ClassificationInput
import com.qingheng.app.notification.ClassificationKind
import com.qingheng.app.notification.ClassificationResult
import com.qingheng.app.notification.ClassificationSource
import com.qingheng.app.notification.ClassificationStatus
import java.util.Locale

/**
 * Pure mapping between official bill rows and the local ledger. The import
 * screen only writes rows after an explicit confirmation; duplicate keys use
 * the same normalized format as the parser.
 */
object BillImportMapping {
    private val TRANSFER_HINTS = listOf(
        "转账", "转入", "转出", "汇款", "提现", "发给", "微信红包", "信用卡还款",
    )
    private val STRONG_TRANSFER_HINTS = listOf(
        "转账", "转入", "转出", "汇款", "提现", "发给", "信用卡还款", "还款",
    )

    private val BOOKKEEPING_APP_SOURCES = setOf(
        BillSource.QIANJI,
        BillSource.YIMU,
        BillSource.SHARK,
    )
    private val BOOKKEEPING_CATEGORY_KEYWORDS: List<Pair<List<String>, TransactionCategory>> = listOf(
        listOf("餐饮", "三餐", "饮食", "吃饭", "美食", "外卖", "零食", "水果", "茶饮", "酒水", "买菜", "早餐", "午餐", "晚餐", "夜宵", "咖啡", "饮品") to TransactionCategory.FOOD,
        listOf("交通", "出行", "打车", "地铁", "公交", "火车", "机票", "汽车", "加油", "停车", "高速", "过路") to TransactionCategory.TRANSPORT,
        listOf("购物", "日用", "百货", "服饰", "衣服", "鞋帽", "美妆", "护肤", "数码", "家居", "网购", "宠物", "母婴", "烟酒") to TransactionCategory.SHOPPING,
        listOf("娱乐", "休闲", "旅游", "旅行", "度假", "游戏", "电影", "健身", "运动", "游玩") to TransactionCategory.ENTERTAINMENT,
        listOf("住房", "房租", "租房", "房贷", "物业", "装修", "住宿") to TransactionCategory.HOUSING,
        listOf("水电", "话费", "网费", "宽带", "通讯", "水费", "电费", "燃气", "暖气", "充值") to TransactionCategory.UTILITIES,
        listOf("医疗", "健康", "看病", "药品", "体检", "买药") to TransactionCategory.HEALTH,
        listOf("教育", "学习", "书籍", "培训", "学费", "书") to TransactionCategory.EDUCATION,
        listOf("工资", "薪资", "薪水", "兼职", "薪酬") to TransactionCategory.SALARY,
        listOf("奖金", "年终奖", "补贴", "报销", "福利") to TransactionCategory.BONUS,
        listOf("理财", "投资", "基金", "股票", "利息", "收益", "分红") to TransactionCategory.INVESTMENT,
        listOf("保险", "保费") to TransactionCategory.INSURANCE,
        listOf("红包", "礼金", "人情", "礼物", "送礼", "社交") to TransactionCategory.GIFT,
        listOf("转账", "还款", "借出", "借入") to TransactionCategory.TRANSFER,
    )

    fun sourceLabel(source: BillSource): String = when (source) {
        BillSource.WECHAT -> "微信账单"
        BillSource.ALIPAY -> "支付宝账单"
        BillSource.QIANJI -> "钱迹账单"
        BillSource.YIMU -> "一木记账"
        BillSource.SHARK -> "鲨鱼记账"
        BillSource.UNKNOWN -> "账单"
    }

    fun ledgerRowKey(row: BillImportRow): String =
        BillImportParser.duplicateKey(row)

    fun existingFallbackKeys(transactions: List<TransactionEntity>): Set<String> =
        transactions.mapNotNull { transaction ->
            if (transaction.syncDeleted || !transaction.sourceTransactionId.isNullOrBlank()) {
                return@mapNotNull null
            }
            val type = when (transaction.type) {
                TransactionType.EXPENSE.name -> TransactionType.EXPENSE
                TransactionType.INCOME.name -> TransactionType.INCOME
                else -> return@mapNotNull null
            }
            val source = billSource(transaction.source) ?: return@mapNotNull null
            fallbackKey(
                source = source,
                type = type,
                amountCents = transaction.amountCents,
                merchant = transaction.merchant,
                occurredAtMs = transaction.timestamp,
            )
        }.toSet()

    fun rowFallbackKey(row: BillImportRow): String? {
        val type = when (row.direction) {
            BillDirection.EXPENSE -> TransactionType.EXPENSE
            BillDirection.INCOME -> TransactionType.INCOME
            BillDirection.NEUTRAL -> return null
        }
        return fallbackKey(
            source = row.source,
            type = type,
            amountCents = row.amountCents,
            merchant = row.merchant,
            occurredAtMs = row.occurredAtMs,
        )
    }

    private fun fallbackKey(
        source: BillSource,
        type: TransactionType,
        amountCents: Long,
        merchant: String,
        occurredAtMs: Long,
    ): String = listOf(
        source.name,
        type.name,
        occurredAtMs.toString(),
        amountCents.toString(),
        normalizeMerchant(merchant),
    ).joinToString("|")

    private fun billSource(source: String): BillSource? = when (source) {
        TransactionSource.WECHAT.name -> BillSource.WECHAT
        TransactionSource.ALIPAY.name -> BillSource.ALIPAY
        else -> null
    }

    fun existingRowKeys(transactions: List<TransactionEntity>): Set<String> =
        transactions.mapNotNull { transaction ->
            val direction = when (transaction.type) {
                TransactionType.EXPENSE.name -> BillDirection.EXPENSE
                TransactionType.INCOME.name -> BillDirection.INCOME
                else -> return@mapNotNull null
            }
            val source = when (transaction.source) {
                TransactionSource.WECHAT.name -> BillSource.WECHAT
                TransactionSource.ALIPAY.name -> BillSource.ALIPAY
                else -> BillSource.UNKNOWN
            }
            ledgerRowKey(
                BillImportRow(
                    source = source,
                    rowNumber = 0,
                    occurredAtMs = transaction.timestamp,
                    merchant = transaction.merchant,
                    amountCents = transaction.amountCents,
                    direction = direction,
                    currency = transaction.currency,
                    status = BillStatus.SUCCESS,
                    orderId = transaction.sourceTransactionId,
                ),
            )
        }.toSet()

    fun categoryFor(merchant: String, context: String = ""): TransactionCategory {
        // The official bill has a structured merchant column. Classify that
        // first; raw row fields often contain payment-method or order text
        // ("交通银行", "充值") that must not override a known merchant.
        val fromMerchant = CategoryClassifier.classify(merchant)
        if (fromMerchant != TransactionCategory.OTHER) return fromMerchant
        if (merchant.isBlank() || merchant in LedgerRowMatcher.GENERIC_PAYMENT_MERCHANTS) {
            val fromContext = CategoryClassifier.classify("", context)
            if (fromContext != TransactionCategory.OTHER) return fromContext
        }
        val icon = MerchantIconCatalog.forMerchant(merchant)?.systemIcon
        return when (icon) {
            "coffee", "restaurant" -> TransactionCategory.FOOD
            "store", "shopping" -> TransactionCategory.SHOPPING
            "transport" -> TransactionCategory.TRANSPORT
            "transfer" -> TransactionCategory.TRANSFER
            "salary" -> TransactionCategory.SALARY
            "home" -> TransactionCategory.HOUSING
            "bolt" -> TransactionCategory.UTILITIES
            "health" -> TransactionCategory.HEALTH
            "education" -> TransactionCategory.EDUCATION
            else -> TransactionCategory.OTHER
        }
    }

    /** True when an import row is already represented by the local ledger. */
    fun isAlreadyPresent(
        row: BillImportRow,
        transactions: List<TransactionEntity>,
        existingKeys: Set<String> = existingRowKeys(transactions),
    ): Boolean = findExistingMatch(row, transactions, existingKeys) != null

    /**
     * Return the existing ledger row for an import row, using the shared
     * [LedgerRowMatcher] rule (order ID first, then amount/currency/source/type
     * with a time window and merchant check).
     */
    fun findExistingMatch(
        row: BillImportRow,
        transactions: List<TransactionEntity>,
        existingKeys: Set<String> = existingRowKeys(transactions),
    ): TransactionEntity? = LedgerRowMatcher.findMatch(LedgerRowMatcher.candidate(row), transactions)

    /**
     * Fill gaps on an auto-captured row from the official bill. Never touches
     * manual rows, never overwrites an existing merchant/category, and never
     * changes amount, timestamp or direction.
     */
    fun enrichExisting(
        transaction: TransactionEntity,
        row: BillImportRow,
    ): TransactionEntity? {
        if (row.isOpenMarginExport) return null
        if (transaction.syncDeleted) return null
        if (transaction.source == TransactionSource.MANUAL.name) return null
        if (transaction.duplicateOfId != null) return null

        val merchant = if (isWeakMerchant(transaction.merchant) && !isWeakMerchant(row.merchant)) {
            row.merchant
        } else {
            transaction.merchant
        }
        val orderId = transaction.sourceTransactionId?.trim()?.takeIf { it.isNotEmpty() }
            ?: row.orderId?.trim()?.takeIf { it.isNotEmpty() }
        val importedCategory = categoryFor(row.merchant, row.rawFields.joinToString(" "))
        val category = when {
            row.direction == BillDirection.NEUTRAL &&
                transaction.category == TransactionCategory.OTHER.name ->
                TransactionCategory.TRANSFER.name
            transaction.category == TransactionCategory.OTHER.name &&
                importedCategory != TransactionCategory.OTHER ->
                importedCategory.name
            else -> transaction.category
        }
        val note = enrichedNote(transaction.note, row)
        val icon = if (merchant != transaction.merchant) {
            MerchantIconCatalog.forMerchant(merchant)?.key ?: transaction.merchantIconKey
        } else {
            transaction.merchantIconKey
        }
        if (merchant == transaction.merchant &&
            orderId == transaction.sourceTransactionId &&
            category == transaction.category &&
            note == transaction.note &&
            icon == transaction.merchantIconKey
        ) {
            return null
        }
        return transaction.copy(
            merchant = merchant,
            sourceTransactionId = orderId,
            category = category,
            note = note,
            merchantIconKey = icon,
        )
    }

    private fun enrichedNote(existingNote: String, row: BillImportRow): String {
        if (existingNote.isBlank()) {
            return toTransactionEntity(row)?.note.orEmpty()
        }
        val additions = buildList {
            row.orderId?.trim()?.takeIf { it.isNotEmpty() && !existingNote.contains(it) }
                ?.let { add("单号 $it") }
            row.paymentMethod?.trim()?.takeIf { it.isNotEmpty() && !existingNote.contains(it) }
                ?.let(::add)
            row.sourceCategory?.trim()?.takeIf { it.isNotEmpty() && !existingNote.contains(it) }
                ?.let { add("分类 $it") }
        }
        if (additions.isEmpty()) return existingNote
        return (existingNote + " · 导入补齐：" + additions.joinToString(" · ")).take(500)
    }

    private fun isWeakMerchant(value: String): Boolean = LedgerRowMatcher.isWeakMerchant(value)

    private fun normalizeMerchant(value: String): String = LedgerRowMatcher.normalizeMerchant(value)

    /**
     * Apply the same fuzzy duplicate rule used by confirm-time filtering to
     * the preview. Otherwise a notification without an order ID can show as
     * one importable row and then be dropped at confirm time.
     */
    fun markExistingRows(
        preview: BillImportPreview,
        transactions: List<TransactionEntity>,
        duplicateMessage: String,
    ): BillImportPreview {
        val existingKeys = existingRowKeys(transactions)
        return preview.copy(
            rows = preview.rows.map { row ->
                val value = row.parsed
                if (value == null ||
                    row.kind !in setOf(BillPreviewKind.VALID, BillPreviewKind.DUPLICATE) ||
                    row.duplicateOfRow != null
                ) {
                    return@map row
                }
                val existing = findExistingMatch(value, transactions, existingKeys)
                    ?: return@map row
                val enriched = enrichExisting(existing, value)
                row.copy(
                    kind = BillPreviewKind.DUPLICATE,
                    message = if (enriched != null) "$duplicateMessage，可补齐" else duplicateMessage,
                    enrichable = enriched != null,
                    matchedTransactionId = existing.id,
                )
            },
        )
    }

    fun classificationFor(row: BillImportRow): ClassificationResult {
        val merchantCategory = categoryFor(row.merchant)
        val direction = when (row.direction) {
            BillDirection.EXPENSE -> ClassificationDirection.EXPENSE
            BillDirection.INCOME -> ClassificationDirection.INCOME
            BillDirection.NEUTRAL -> ClassificationDirection.NEUTRAL
        }
        val kind = when {
            row.status == BillStatus.REFUND -> ClassificationKind.REFUND
            row.direction == BillDirection.NEUTRAL && isWithdrawal(row) -> ClassificationKind.WITHDRAWAL
            row.direction == BillDirection.NEUTRAL -> ClassificationKind.TRANSFER
            isStrongTransferRow(row) -> ClassificationKind.TRANSFER
            isRedPacketMention(row) &&
                (row.direction == BillDirection.INCOME ||
                    merchantCategory == TransactionCategory.OTHER) -> ClassificationKind.RED_PACKET
            else -> ClassificationKind.PAYMENT
        }
        val source = when (row.source) {
            BillSource.WECHAT -> ClassificationSource.WECHAT
            BillSource.ALIPAY -> ClassificationSource.ALIPAY
            BillSource.QIANJI, BillSource.YIMU, BillSource.SHARK, BillSource.UNKNOWN -> ClassificationSource.OTHER
        }
        val status = when (row.status) {
            BillStatus.SUCCESS -> ClassificationStatus.COMPLETED
            BillStatus.REFUND -> ClassificationStatus.COMPLETED
            BillStatus.PENDING -> ClassificationStatus.PENDING
            BillStatus.FAILED -> ClassificationStatus.FAILED
            BillStatus.UNKNOWN -> ClassificationStatus.UNKNOWN
        }
        val result = CategoryClassifier.classify(
            ClassificationInput(
                merchantRaw = row.merchant,
                contextText = row.rawFields.joinToString(" "),
                direction = direction,
                source = source,
                kind = kind,
                status = status,
                sourceCategory = row.sourceCategory,
                amountCents = row.amountCents,
            ),
        )
        if (row.source in BOOKKEEPING_APP_SOURCES &&
            !result.ruleId.startsWith("post:") &&
            !result.ruleId.startsWith("user:") &&
            !result.ruleId.startsWith("learned:")
        ) {
            val mapped = mapBookkeepingCategory(row.sourceCategory, row.description)
            if (mapped != null && mapped != TransactionCategory.OTHER) {
                return result.copy(
                    category = mapped,
                    confidence = 0.9f,
                    ruleId = "bookkeeping-category:${row.sourceCategory.orEmpty()}",
                    reason = "imported bookkeeping app category",
                )
            }
        }
        return result
    }

    fun toTransactionEntity(
        row: BillImportRow,
        categories: List<CategoryDefinition> = emptyList(),
    ): TransactionEntity? {
        if (row.amountCents <= 0L) return null
        if (row.status !in setOf(BillStatus.SUCCESS, BillStatus.REFUND)) return null
        if (row.isOpenMarginExport) {
            val type = when (row.direction) {
                BillDirection.INCOME -> TransactionType.INCOME
                BillDirection.EXPENSE, BillDirection.NEUTRAL -> TransactionType.EXPENSE
            }
            val source = parseLedgerSource(row.ledgerSource) ?: when (row.source) {
                BillSource.WECHAT -> TransactionSource.WECHAT
                BillSource.ALIPAY -> TransactionSource.ALIPAY
                BillSource.QIANJI, BillSource.YIMU, BillSource.SHARK, BillSource.UNKNOWN -> TransactionSource.OTHER
            }
            val categoryKey = resolveCategory(row, categories)?.categoryKey
                ?: classificationFor(row).category.name
            return TransactionEntity(
                amountCents = row.amountCents,
                type = type.name,
                category = categoryKey,
                merchant = row.merchant,
                note = row.note.orEmpty(),
                source = source.name,
                account = row.account?.trim()?.takeIf { it.isNotEmpty() },
                timestamp = row.occurredAtMs,
                currency = row.currency,
                merchantIconKey = MerchantIconCatalog.forMerchant(row.merchant)?.key,
                remoteReviewStatus = CsvReviewStatus.toRemote(row.reviewStatusRaw)
                    ?: if (categoryKey == TransactionCategory.TRANSFER.name) {
                        ReviewStatus.TRANSFER
                    } else {
                        ReviewStatus.UNVERIFIED
                    },
                sourceTransactionId = row.orderId?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        val neutral = row.direction == BillDirection.NEUTRAL
        val refund = row.status == BillStatus.REFUND
        val type = when {
            neutral && refund -> TransactionType.INCOME
            row.direction == BillDirection.INCOME -> TransactionType.INCOME
            row.direction == BillDirection.EXPENSE -> TransactionType.EXPENSE
            neutral -> TransactionType.EXPENSE
            else -> TransactionType.EXPENSE
        }
        val withdrawal = neutral && isWithdrawal(row)
        val transferRow = isTransferRow(row)
        val strongTransfer = isStrongTransferRow(row)
        val redPacketIncome = isRedPacketIncome(row)
        val redPacketExpense = row.direction == BillDirection.EXPENSE && isRedPacketMention(row)
        val source = when (row.source) {
            BillSource.WECHAT -> TransactionSource.WECHAT
            BillSource.ALIPAY -> TransactionSource.ALIPAY
            BillSource.QIANJI, BillSource.YIMU, BillSource.SHARK, BillSource.UNKNOWN -> TransactionSource.OTHER
        }
        val merchantCategory = categoryFor(row.merchant)
        val category = when {
            // Alipay "不计收支" is an account-to-account move (investment,
            // repayment, withdrawal, red packet, ...). Keep it visible but out
            // of spending/income totals; do not guess a consumption category.
            neutral -> TransactionCategory.TRANSFER
            redPacketIncome -> TransactionCategory.GIFT
            withdrawal || strongTransfer -> TransactionCategory.TRANSFER
            (redPacketExpense || transferRow) &&
                merchantCategory == TransactionCategory.OTHER -> TransactionCategory.TRANSFER
            else -> classificationFor(row).category
        }
        val transfer = category == TransactionCategory.TRANSFER
        val note = buildString {
            append("[导入] ")
            append(sourceLabel(row.source))
            if (refund) append(" · 退款")
            if (neutral) append(" · 不计收支")
            if (withdrawal) append(" · 提现")
            if (redPacketIncome) append(" · 红包")
            append(" 第")
            append(row.rowNumber)
            append("行")
            row.orderId?.let { append(" · 单号 ").append(it) }
            row.paymentMethod?.let { append(" · ").append(it) }
            row.sourceCategory?.let { cat ->
                append(" · 分类 ").append(cat)
                val sub = row.description?.trim()?.takeIf {
                    it.isNotEmpty() && it != cat && it != row.note
                }
                if (sub != null && row.source in BOOKKEEPING_APP_SOURCES) {
                    append("/").append(sub)
                }
            }
            row.note?.trim()?.takeIf { it.isNotEmpty() && it != "/" }?.let {
                append(" · ").append(it)
            }
        }
        return TransactionEntity(
            amountCents = row.amountCents,
            type = type.name,
            category = category.name,
            merchant = row.merchant,
            note = note,
            source = source.name,
            account = row.account?.trim()?.takeIf { it.isNotEmpty() },
            timestamp = row.occurredAtMs,
            currency = row.currency,
            merchantIconKey = MerchantIconCatalog.forMerchant(row.merchant)?.key,
            remoteReviewStatus = CsvReviewStatus.toRemote(row.reviewStatusRaw) ?: when {
                refund -> ReviewStatus.REFUND
                redPacketIncome -> ReviewStatus.UNVERIFIED
                transfer -> ReviewStatus.TRANSFER
                else -> ReviewStatus.UNVERIFIED
            },
            sourceTransactionId = row.orderId?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    /** A received red packet is real income, not an account-to-account move. */
    fun isRedPacketIncome(row: BillImportRow): Boolean =
        row.direction == BillDirection.INCOME && isRedPacketMention(row)

    private fun isWithdrawal(row: BillImportRow): Boolean =
        (row.rawFields + row.merchant + row.paymentMethod.orEmpty())
            .any { it.contains("提现") }

    private fun isRedPacketMention(row: BillImportRow): Boolean {
        val text = (row.rawFields + row.merchant + row.paymentMethod.orEmpty()).joinToString(" ")
        return text.contains("红包") &&
            !text.contains("抵扣") &&
            !text.contains("优惠") &&
            !text.contains("封面")
    }

    private fun isTransferRow(row: BillImportRow): Boolean {
        val text = (row.rawFields + row.merchant + row.paymentMethod.orEmpty()).joinToString(" ")
        if (TRANSFER_HINTS.any { text.contains(it) }) return true
        return isRedPacketMention(row)
    }

    private fun isStrongTransferRow(row: BillImportRow): Boolean {
        val text = (row.rawFields + row.merchant + row.paymentMethod.orEmpty()).joinToString(" ")
        return STRONG_TRANSFER_HINTS.any { text.contains(it) }
    }

    private fun parseLedgerSource(raw: String?): TransactionSource? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return when (text.uppercase(Locale.ROOT)) {
            "手动", "手动录入", "MANUAL" -> TransactionSource.MANUAL
            "支付宝", "自动采集·支付宝", "ALIPAY" -> TransactionSource.ALIPAY
            "微信", "自动采集·微信", "WECHAT" -> TransactionSource.WECHAT
            "银行短信", "自动采集·银行短信", "BANK_SMS" -> TransactionSource.BANK_SMS
            "其他来源", "其他", "OTHER" -> TransactionSource.OTHER
            else -> null
        }
    }

    private fun parseLedgerCategory(raw: String?): TransactionCategory? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return TransactionCategory.entries.firstOrNull { category ->
            category.displayName == text || category.name.equals(text, ignoreCase = true)
        }
    }

    data class CategoryResolution(
        /** Category key stored on the transaction: enum name or custom category id. */
        val categoryKey: String,
        /** Non-fatal note when the parent/child pair did not match exactly. */
        val warning: String? = null,
    )

    /**
     * Resolve the CSV `分类` / `父分类` pair against the live catalog.
     *
     * Order (plan 2.4): child under the listed parent, then the parent itself,
     * then a top-level match, then any same-named category, and finally the
     * legacy built-in enum match. An unresolved value returns null so the
     * caller keeps the existing auto-classification fallback.
     */
    fun resolveCategory(
        row: BillImportRow,
        categories: List<CategoryDefinition> = emptyList(),
    ): CategoryResolution? {
        val raw = row.sourceCategory?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val active = categories.filter { !it.isDeleted }
        if (active.isEmpty()) return parseLedgerCategory(raw)?.let { CategoryResolution(it.name) }

        val parentRaw = row.parentCategory?.trim().orEmpty()
        if (parentRaw.isNotEmpty()) {
            val parentMatches = active.filter { matchesCategory(it, parentRaw) }
            val parent = parentMatches.firstOrNull { it.parentId == null } ?: parentMatches.firstOrNull()
            if (parent == null) {
                val global = active.firstOrNull { matchesCategory(it, raw) }
                    ?: return parseLedgerCategory(raw)?.let { CategoryResolution(it.name) }
                return CategoryResolution(
                    categoryKey = global.id,
                    warning = "父分类“$parentRaw”不存在，已按“${global.name}”导入",
                )
            }
            val child = active.firstOrNull { it.parentId == parent.id && matchesCategory(it, raw) }
            if (child != null) return CategoryResolution(child.id)
            if (matchesCategory(parent, raw)) return CategoryResolution(parent.id)
            val topLevel = active.firstOrNull { it.parentId == null && matchesCategory(it, raw) }
            if (topLevel != null) {
                return CategoryResolution(
                    categoryKey = topLevel.id,
                    warning = "“$raw”不在父分类“${parent.name}”下，已按顶级分类导入",
                )
            }
            val global = active.firstOrNull { matchesCategory(it, raw) }
            if (global != null) {
                return CategoryResolution(
                    categoryKey = global.id,
                    warning = "“$raw”不在父分类“${parent.name}”下，已按“${global.name}”导入",
                )
            }
            return parseLedgerCategory(raw)?.let { CategoryResolution(it.name) }
        }

        val topLevelMatches = active.filter { it.parentId == null && matchesCategory(it, raw) }
        if (topLevelMatches.size == 1) return CategoryResolution(topLevelMatches.first().id)
        if (topLevelMatches.size > 1) {
            return CategoryResolution(
                categoryKey = topLevelMatches.first().id,
                warning = "分类“$raw”存在多个同名项，已按“${topLevelMatches.first().name}”导入",
            )
        }
        val allMatches = active.filter { matchesCategory(it, raw) }
        return when {
            allMatches.isEmpty() -> parseLedgerCategory(raw)?.let { CategoryResolution(it.name) }
            allMatches.size == 1 -> CategoryResolution(allMatches.first().id)
            else -> CategoryResolution(
                categoryKey = allMatches.first().id,
                warning = "分类“$raw”存在多个同名项，已按“${allMatches.first().name}”导入",
            )
        }
    }

    private fun matchesCategory(definition: CategoryDefinition, raw: String): Boolean =
        definition.id.equals(raw, ignoreCase = true) ||
            definition.name.equals(raw, ignoreCase = true)

    /**
     * Attaches the resolved category to Open Margin preview rows so the UI can
     * show both the raw CSV cell and the category that will actually be stored.
     */
    fun annotateCategories(
        preview: BillImportPreview,
        categories: List<CategoryDefinition>,
    ): BillImportPreview = preview.copy(
        rows = preview.rows.map { row ->
            val parsed = row.parsed
            if (parsed == null || !parsed.isOpenMarginExport) return@map row
            val resolution = resolveCategory(parsed, categories)
            row.copy(
                resolvedCategoryKey = resolution?.categoryKey,
                categoryWarning = resolution?.warning,
            )
        },
    )

    private fun mapBookkeepingCategory(
        sourceCategory: String?,
        subCategory: String?,
    ): TransactionCategory? {
        for (candidate in listOfNotNull(sourceCategory, subCategory)) {
            val text = candidate.trim()
            if (text.isEmpty() || text == "其他" || text.equals("OTHER", ignoreCase = true)) {
                continue
            }
            parseLedgerCategory(text)?.takeIf { it != TransactionCategory.OTHER }?.let { return it }
            BOOKKEEPING_CATEGORY_KEYWORDS.firstOrNull { (keywords, _) ->
                keywords.any { text.contains(it, ignoreCase = true) }
            }?.let { return it.second }
        }
        return null
    }
}
