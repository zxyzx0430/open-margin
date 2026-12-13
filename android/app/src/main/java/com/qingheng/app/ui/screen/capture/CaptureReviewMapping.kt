package com.qingheng.app.ui.screen.capture

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.merchant.MerchantIconCatalog
import com.qingheng.app.i18n.tr
import com.qingheng.app.notification.CategoryClassifier
import com.qingheng.app.notification.ClassificationDirection
import com.qingheng.app.notification.ClassificationInput
import com.qingheng.app.notification.ClassificationKind
import com.qingheng.app.notification.ClassificationResult
import com.qingheng.app.notification.ClassificationSource
import com.qingheng.app.notification.ClassificationStatus
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.CaptureBookGate
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy
import java.math.BigDecimal
import com.qingheng.app.notification.capture.CaptureCandidateStore

object CaptureReviewMapping {
    const val CHOOSE_DIRECTION = "请先选择支出/收入"
    const val ENTER_AMOUNT = "请填写有效的正数金额（最多两位小数）"
    const val PREVIEW_ONLY = "仅预览，不能记入账本"
    const val NOT_SETTLED = "该笔交易尚未完成（待确认/待收款），暂不可记入账本"

    /** Exact integer cents; never round, accept signs, exponents or overflow. */
    fun parseManualAmount(text: String): Long? {
        val value = text.trim()
        if (value.length > 24 || !Regex("[0-9]+(?:[.][0-9]{1,2})?|[.][0-9]{1,2}").matches(value)) return null
        return runCatching { BigDecimal(value).movePointRight(2).longValueExact() }
            .getOrNull()?.takeIf { it in 1L..CaptureCandidate.MAX_CENTS }
    }

    fun transactionTime(candidate: CaptureCandidate): Long =
        candidate.eventTimeMs?.takeIf { it > 0L } ?: candidate.capturedAtMs

    fun canChooseCategory(candidate: CaptureCandidate): Boolean = when (candidate.kind) {
        CaptureCandidate.KIND_REFUND, CaptureCandidate.KIND_TRANSFER,
        CaptureCandidate.KIND_WITHDRAWAL, CaptureCandidate.KIND_RED_PACKET -> false
        else -> true
    }

    /** One decision for both the card and persisted row. Only normal purchases accept category edits. */
    fun transactionCategory(candidate: CaptureCandidate, categoryKey: String, reviewed: Boolean): String {
        if (reviewed && canChooseCategory(candidate)) return categoryKey
        return candidate.transactionCategory ?: when (candidate.kind) {
            CaptureCandidate.KIND_REFUND -> TransactionCategory.OTHER.name
            CaptureCandidate.KIND_TRANSFER, CaptureCandidate.KIND_WITHDRAWAL -> TransactionCategory.TRANSFER.name
            CaptureCandidate.KIND_RED_PACKET -> if (candidate.direction == CaptureCandidate.DIRECTION_INCOME) {
                TransactionCategory.GIFT.name
            } else TransactionCategory.TRANSFER.name
            else -> categoryKey
        }
    }

    fun resolveApproval(
        candidate: CaptureCandidate,
        direction: String?,
        amountText: String,
        editingAmount: Boolean = false,
        correctedTimeMs: Long? = null,
    ): CaptureCandidate {
        val directed = CaptureReviewDirection.resolve(candidate, direction)
        val priced = if (editingAmount || directed.amountCents == null) {
            directed.copy(amountCents = parseManualAmount(amountText))
        } else directed
        return if (correctedTimeMs != null && correctedTimeMs > 0) {
            priced.copy(
                eventTimeMs = correctedTimeMs,
                eventTimeSource = CaptureCandidate.TIME_SOURCE_USER_CORRECTED,
                eventTimeNeedsConfirmation = false,
            )
        } else priced
    }

    /** Same rule for the button and approval path; manual input cannot lift a safety gate. */
    fun approvalBlockReason(candidate: CaptureCandidate): String? = when {
        !candidate.ledgerWriteAllowed -> PREVIEW_ONLY
        candidate.completionStatus in ScreenshotCapturePolicy.NON_FINAL_STATUSES -> NOT_SETTLED
        !CaptureBookGate.mayConfirm(candidate) -> CHOOSE_DIRECTION
        (candidate.amountCents ?: 0L) !in 1L..CaptureCandidate.MAX_CENTS -> ENTER_AMOUNT
        else -> null
    }

    /** Explain when a review card has no usable original image. */
    fun screenshotUnavailableNotice(candidate: CaptureCandidate): String? {
        candidate.screenshotUnavailableReason?.let { reason ->
            return when (reason) {
                CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_QUOTA ->
                    tr("截图未保留（空间不足）；释放空间后重新导入。")
                CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_IO ->
                    tr("截图保存失败；请重新选择图片后核对。")
                CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_INVALID ->
                    tr("图片无效，截图未保留；请换图重新导入。")
                CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_MISSING ->
                    tr("截图未提供或未保留；请重新导入原图。")
                else -> null
            }
        }
        return when {
            candidate.reason == CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_QUOTA ->
                tr("截图未保留（空间不足）；释放空间后重新导入。")
            candidate.reason == CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_IO ->
                tr("截图保存失败；请重新选择图片后核对。")
            candidate.reason == CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_INVALID ->
                tr("图片无效，截图未保留；请换图重新导入。")
            candidate.reason == CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_MISSING ->
                tr("截图未提供或未保留；请重新导入原图。")
            candidate.reason == "screenshot decode failed" ||
                candidate.reason == "screenshot start failed" ||
                candidate.reason.startsWith("screenshot error ") ->
                tr("截图无法读取；请重新选择图片。")
            candidate.reason == "screenshot unsupported" ->
                tr("图片格式不支持；请换一张截图。")
            candidate.reason.startsWith(CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_PREFIX) ->
                tr("截图未能保留；请重新导入原图。")
            else -> null
        }
    }

    fun classificationFor(
        candidate: CaptureCandidate,
        merchant: String,
        contextText: String = "",
    ): ClassificationResult {
        val kind = when (candidate.kind) {
            CaptureCandidate.KIND_REFUND -> ClassificationKind.REFUND
            CaptureCandidate.KIND_TRANSFER -> ClassificationKind.TRANSFER
            CaptureCandidate.KIND_WITHDRAWAL -> ClassificationKind.WITHDRAWAL
            CaptureCandidate.KIND_RED_PACKET -> ClassificationKind.RED_PACKET
            CaptureCandidate.KIND_AUTO_PAY -> ClassificationKind.PAY_AFTER_USE
            CaptureCandidate.KIND_BILL -> ClassificationKind.BILL
            else -> ClassificationKind.PAYMENT
        }
        val direction = when (candidate.direction) {
            CaptureCandidate.DIRECTION_INCOME -> ClassificationDirection.INCOME
            CaptureCandidate.DIRECTION_EXPENSE -> ClassificationDirection.EXPENSE
            else -> ClassificationDirection.NEUTRAL
        }
        val source = when (candidate.paymentPlatform) {
            CaptureCandidate.PLATFORM_WECHAT -> ClassificationSource.WECHAT
            CaptureCandidate.PLATFORM_ALIPAY -> ClassificationSource.ALIPAY
            else -> ClassificationSource.OTHER
        }
        return CategoryClassifier.classify(
            ClassificationInput(
                merchantRaw = merchant,
                contextText = contextText,
                direction = direction,
                source = source,
                kind = kind,
                status = ClassificationStatus.COMPLETED,
                amountCents = candidate.amountCents ?: 0L,
            ),
        )
    }

    /**
     * Default category key for the review card. The candidate's own key wins
     * when it has one (custom category keys included); the classifier's enum
     * name is only the fallback. Never coerces a stored key to `OTHER` (AC-35).
     */
    fun defaultCategoryKey(candidate: CaptureCandidate): String =
        candidate.transactionCategory?.takeIf { it.isNotBlank() }
            ?: classificationFor(
                candidate = candidate,
                merchant = candidate.merchantCandidates.firstOrNull().orEmpty(),
            ).category.name

    fun toTransactionEntity(
        candidate: CaptureCandidate,
        merchant: String,
        categoryKey: String,
        evidenceImageName: String? = null,
        reviewed: Boolean = false,
    ): TransactionEntity {
        val source = candidate.transactionSource
            ?.let { runCatching { TransactionSource.valueOf(it) }.getOrNull() }
            ?: when (candidate.paymentPlatform) {
            CaptureCandidate.PLATFORM_WECHAT -> TransactionSource.WECHAT
            CaptureCandidate.PLATFORM_ALIPAY -> TransactionSource.ALIPAY
            else -> TransactionSource.OTHER
        }
        val sourceLabel = when (source) {
            TransactionSource.BANK_SMS -> "银行短信"
            TransactionSource.WECHAT -> "微信"
            TransactionSource.ALIPAY -> "支付宝"
            TransactionSource.MANUAL -> "手动"
            TransactionSource.OTHER -> "其他来源"
        }
        val platformLabel = when (candidate.paymentPlatform) {
            CaptureCandidate.PLATFORM_WECHAT -> "微信"
            CaptureCandidate.PLATFORM_ALIPAY -> "支付宝"
            else -> "页面"
        }
        val refund = candidate.kind == CaptureCandidate.KIND_REFUND
        val income = refund || candidate.direction == CaptureCandidate.DIRECTION_INCOME
        val transferLike = candidate.kind == CaptureCandidate.KIND_TRANSFER ||
            candidate.kind == CaptureCandidate.KIND_WITHDRAWAL ||
            (candidate.kind == CaptureCandidate.KIND_RED_PACKET && !income)
        val name = merchant.trim().ifBlank {
            when (candidate.kind) {
                CaptureCandidate.KIND_REFUND -> "${sourceLabel}退款"
                CaptureCandidate.KIND_TRANSFER -> "${sourceLabel}转账"
                CaptureCandidate.KIND_RED_PACKET -> "${sourceLabel}红包"
                CaptureCandidate.KIND_WITHDRAWAL -> "${sourceLabel}提现"
                else -> "未知商户"
            }
        }
        val note = if (candidate.intakeMethod == CaptureCandidate.INTAKE_SMS) {
            "[银行短信待确认]"
        } else if (candidate.intakeMethod == CaptureCandidate.INTAKE_NOTIFICATION) {
            "[支付通知待确认] $sourceLabel"
        } else if (candidate.kind == CaptureCandidate.KIND_PAYMENT && candidate.orderId.isNullOrBlank()) {
            // 普通扫描付款已有 captureKind + 来源 + 扫描原图，不再重复塞入「[扫描] 微信」备注。
            ""
        } else buildString {
            append(
                when (candidate.kind) {
                    CaptureCandidate.KIND_REFUND -> "[退款] "
                    CaptureCandidate.KIND_TRANSFER -> "[转账] "
                    CaptureCandidate.KIND_RED_PACKET -> "[红包] "
                    CaptureCandidate.KIND_WITHDRAWAL -> "[提现] "
                    CaptureCandidate.KIND_AUTO_PAY -> "[自动支付] "
                    CaptureCandidate.KIND_BILL -> "[账单] "
                    else -> "[扫描] "
                },
            )
            append(platformLabel)
            when (candidate.kind) {
                CaptureCandidate.KIND_TRANSFER,
                CaptureCandidate.KIND_RED_PACKET -> append(if (income) " · 收入" else " · 支出")
                else -> Unit
            }
            candidate.orderId?.let { append(" · 单号 ").append(it) }
        }
        return TransactionEntity(
            amountCents = requireNotNull(candidate.amountCents) {
                "A transaction cannot be created without a verified amount"
            },
            currency = candidate.transactionCurrency ?: "CNY",
            type = if (income) TransactionType.INCOME.name else TransactionType.EXPENSE.name,
            category = transactionCategory(candidate, categoryKey, reviewed),
            merchant = name,
            note = note,
            source = source.name,
            timestamp = transactionTime(candidate),
            merchantIconKey = MerchantIconCatalog.forMerchant(name)?.key,
            account = candidate.transactionAccount,
            remoteReviewStatus = when {
                refund -> ReviewStatus.REFUND
                transferLike -> ReviewStatus.TRANSFER
                else -> ReviewStatus.UNVERIFIED
            },
            sourceTransactionId = candidate.orderId,
            captureConfidence = candidate.confidence,
            captureKind = candidate.kind,
            captureObservedAtMs = candidate.capturedAtMs,
            evidenceImageName = evidenceImageName,
            eventTimeNeedsConfirmation = candidate.eventTimeNeedsConfirmation,
        )
    }
}
