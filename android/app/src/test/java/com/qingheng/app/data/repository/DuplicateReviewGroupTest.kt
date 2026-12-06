package com.qingheng.app.data.repository

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 1.49.3 / FB-1206-35CA：一笔真实支付在 8 分 25 秒内被记成 4 条，用户在复核页
 * 合并后仍剩两笔。
 *
 * 现状（修复前）：
 * - 每条新记录只和「3 分钟内时间最近的那一条」比较，`duplicateOfId` 形成
 *   1←2、3←4 两段互不相识的链；
 * - 复核页一次只能把候选并进它的直接原记录，并完两对后 r1、r3 仍是两条。
 *
 * 目标：
 * - 同金额、同方向、同币种、同平台，且商户信息不足以区分（空 / 占位名 / 页面
 *   导航文字）的采集，在一次支付会话（10 分钟）内归到同一个组根；
 * - 只影响复核分组，绝不自动合并；自动合并仍然只认两侧相同且非空的订单号；
 * - 不同金额、不同方向、时间明显无关、两侧都是不同真实商户的支付不归组。
 */
class DuplicateReviewGroupTest {

    private val t0 = 1_796_600_280_000L // 2026-12-06 10:58:00 Asia/Shanghai

    private fun capture(
        id: Long,
        at: Long,
        merchant: String,
        amountCents: Long = 2_850L,
        type: String = "EXPENSE",
        source: String = TransactionSource.WECHAT.name,
        orderId: String? = null,
        duplicateOfId: Long? = null,
        reviewStatus: String = "unverified",
        eventTimeNeedsConfirmation: Boolean = false,
    ) = TransactionEntity(
        id = id,
        amountCents = amountCents,
        type = type,
        category = TransactionCategory.OTHER.name,
        merchant = merchant,
        note = "[扫描] 微信",
        source = source,
        account = "微信",
        timestamp = at,
        currency = "CNY",
        sourceTransactionId = orderId,
        duplicateOfId = duplicateOfId,
        remoteReviewStatus = reviewStatus,
        captureObservedAtMs = at,
        eventTimeNeedsConfirmation = eventTimeNeedsConfirmation,
    )

    /** 复刻仓库插入路径：先自动合并（只认订单号），再找复核组根，最后仍然写入。 */
    private fun insertCapture(ledger: MutableList<TransactionEntity>, incoming: TransactionEntity) {
        val autoMergeTarget = CaptureMergePolicy.findMergeTarget(ledger, incoming)
        assertNull("没有订单号的采集不得自动合并", autoMergeTarget)
        val anchor = DuplicateReviewPolicy.findReviewAnchor(ledger, incoming)
        ledger += if (anchor == null) {
            incoming
        } else {
            incoming.copy(
                duplicateOfId = anchor.id,
                remoteReviewStatus = CaptureMergePolicy.STATUS_POSSIBLE_DUPLICATE,
            )
        }
    }

    /** 复刻复核卡片：只对「原记录仍在账本里」的候选提供「合并为一笔」。 */
    private fun mergeEveryReviewCard(ledger: MutableList<TransactionEntity>) {
        while (true) {
            val activeById = ledger.filter { !it.syncDeleted }.associateBy { it.id }
            val candidate = ledger.firstOrNull { row ->
                !row.syncDeleted &&
                    CaptureMergePolicy.needsManualReview(row) &&
                    row.duplicateOfId?.let(activeById::get) != null
            } ?: return
            val original = activeById.getValue(candidate.duplicateOfId!!)
            val plan = CaptureMergePolicy.mergePendingDuplicate(original, candidate)
            replaceById(ledger, plan.keep)
            replaceById(ledger, plan.absorbed)
        }
    }

    private fun replaceById(ledger: MutableList<TransactionEntity>, updated: TransactionEntity) {
        val index = ledger.indexOfFirst { it.id == updated.id }
        check(index >= 0) { "row #${updated.id} not found" }
        ledger[index] = updated
    }

    @Test
    fun onePaymentCapturedFourTimesAcrossEightMinutesLeavesOneRowAfterReview() {
        val ledger = mutableListOf<TransactionEntity>()
        insertCapture(ledger, capture(1, t0, "未知商户"))
        insertCapture(ledger, capture(2, t0 + 5_000L, "回首页"))
        insertCapture(ledger, capture(3, t0 + 6 * 60_000L, "未知商户"))
        insertCapture(ledger, capture(4, t0 + 8 * 60_000L + 25_000L, "回首页"))

        // 四条都在账本里：复核之前没有一条被静默吞掉。
        assertEquals(4, ledger.size)
        assertEquals(4, ledger.map { it.id }.toSet().size)

        mergeEveryReviewCard(ledger)

        assertEquals(
            "一笔支付在复核页逐条合并后应只剩 1 条，而不是 2 条",
            1,
            ledger.count { !it.syncDeleted },
        )
    }

    @Test
    fun laterCapturesPointAtTheSameGroupRootInsteadOfAChain() {
        val ledger = mutableListOf<TransactionEntity>()
        insertCapture(ledger, capture(1, t0, "未知商户"))
        insertCapture(ledger, capture(2, t0 + 5_000L, "回首页"))
        insertCapture(ledger, capture(3, t0 + 6 * 60_000L, "未知商户"))
        insertCapture(ledger, capture(4, t0 + 8 * 60_000L + 25_000L, "回首页"))

        assertEquals(
            "后三条都必须直接指向组根 #1，而不是链式指向前一条",
            listOf(1L, 1L, 1L),
            ledger.drop(1).map { it.duplicateOfId },
        )
    }

    @Test
    fun differentAmountsAreNeverGroupedEvenWithNoisyMerchants() {
        val earlier = capture(1, t0, "未知商户", amountCents = 2_850L)
        val later = capture(0, t0 + 60_000L, "回首页", amountCents = 2_849L)

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later))
    }

    @Test
    fun differentDirectionsAreNeverGrouped() {
        val earlier = capture(1, t0, "未知商户", type = "EXPENSE")
        val later = capture(0, t0 + 60_000L, "回首页", type = "INCOME")

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later))
    }

    @Test
    fun clearlyUnrelatedTimeIsNeverGrouped() {
        val earlier = capture(1, t0, "未知商户")
        val later = capture(0, t0 + 30 * 60_000L, "回首页")

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later))
    }

    @Test
    fun differentRealMerchantsBeyondTheShortWindowStaySeparate() {
        val earlier = capture(1, t0, "瑞幸咖啡")
        val later = capture(0, t0 + 6 * 60_000L, "麦当劳")

        assertNull(
            "两侧都有真实商户且明显不同，不能靠加宽窗口把它们并进一个复核组",
            DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later),
        )
    }

    @Test
    fun sameRealMerchantBeyondTheShortWindowStaysSeparate() {
        val earlier = capture(1, t0, "瑞幸咖啡(国贸店)")
        val later = capture(0, t0 + 8 * 60_000L, "瑞幸咖啡")

        // 两侧都有真实商户时不靠加宽窗口归组：同一家店 8 分钟内两笔同额真实消费
        // 比「同一笔被扫两次」更需要留在账本里。多留一行用户能自己删。
        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later))
    }

    @Test
    fun aGroupDoesNotGrowPastThePaymentSessionWindow() {
        val root = capture(1, t0, "未知商户")
        val later = capture(
            2,
            t0 + 9 * 60_000L,
            "回首页",
            duplicateOfId = 1L,
            reviewStatus = CaptureMergePolicy.STATUS_POSSIBLE_DUPLICATE,
        )
        // 离最近一条只有 2 分钟，但离组根已 11 分钟：超过一次支付会话的跨度。
        val candidate = capture(0, t0 + 11 * 60_000L, "未知商户")

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(root, later), candidate))
    }

    @Test
    fun distinctPlatformOrderIdsKeepTwoPaymentsInSeparateGroups() {
        val first = capture(1, t0, "未知商户", orderId = "420000000000000001")
        val second = capture(0, t0 + 60_000L, "回首页", orderId = "420000000000000002")

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(first), second))
    }

    @Test
    fun bridgeWithoutOrderIdCannotAttachADistinctPaymentToTheGroupRoot() {
        // A 有订单号；B 没有订单号，1 分钟后并到 A；C 六分钟后带另一个订单号。
        // C 不能经由 B 挂到 A 上：A 和 C 是两笔已能证明身份不同的支付，合并会
        // 把 C 那笔钱从统计里静默吞掉。
        val a = capture(1, t0, "未知商户", orderId = "order-A")
        val b = capture(
            2,
            t0 + 60_000L,
            "回首页",
            duplicateOfId = 1L,
            reviewStatus = CaptureMergePolicy.STATUS_POSSIBLE_DUPLICATE,
        )
        val c = capture(0, t0 + 6 * 60_000L, "未知商户", orderId = "order-B")

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(a, b), c))
    }

    @Test
    fun knownOrderInsideTheGroupAlsoBlocksADistinctPayment() {
        // 组根没有订单号，但组内成员有；新记录带另一个订单号时同样不能进组，
        // 否则逐条合并会把两个订单号并成一条。
        val root = capture(1, t0, "未知商户")
        val member = capture(
            2,
            t0 + 60_000L,
            "回首页",
            orderId = "order-A",
            duplicateOfId = 1L,
            reviewStatus = CaptureMergePolicy.STATUS_POSSIBLE_DUPLICATE,
        )
        val incoming = capture(0, t0 + 6 * 60_000L, "未知商户", orderId = "order-B")

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(root, member), incoming))
    }

    @Test
    fun theSameOrderIdCanStillJoinAcrossTheWideWindow() {
        val earlier = capture(1, t0, "未知商户", orderId = "order-A")
        val later = capture(0, t0 + 6 * 60_000L, "回首页", orderId = "order-A")

        assertEquals(
            1L,
            DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later)?.id,
        )
    }

    @Test
    fun captureWithoutOrderIdCanStillJoinAGroupWithOneKnownOrder() {
        // 只有一侧有订单号不构成冲突：新记录可能就是那笔支付，仍交用户确认。
        val earlier = capture(1, t0, "未知商户", orderId = "order-A")
        val later = capture(0, t0 + 6 * 60_000L, "回首页")

        assertEquals(
            1L,
            DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later)?.id,
        )
    }

    @Test
    fun aWideWindowNeverAttachesToADifferentPaymentPlatform() {
        // 3 分钟内允许跨来源标记是既有语义；加宽窗口不跨平台。支付宝的中转行
        // 不能把一笔支付宝采集接到 6 分钟外的微信组根上——那会并掉一笔钱。
        val wechat = capture(1, t0, "未知商户", source = TransactionSource.WECHAT.name)
        val alipayBridge = capture(
            2,
            t0 + 2 * 60_000L,
            "回首页",
            source = TransactionSource.ALIPAY.name,
            duplicateOfId = 1L,
            reviewStatus = CaptureMergePolicy.STATUS_POSSIBLE_DUPLICATE,
        )
        val incoming = capture(
            0,
            t0 + 6 * 60_000L,
            "未知商户",
            source = TransactionSource.ALIPAY.name,
        )

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(wechat, alipayBridge), incoming))
    }

    @Test
    fun rowsAlreadyMergedAwayAreNotUsedAsGroupRoots() {
        val mergedAway = capture(
            1,
            t0,
            "未知商户",
            duplicateOfId = 9L,
            reviewStatus = CaptureMergePolicy.STATUS_MERGED_DUPLICATE,
        )
        val candidate = capture(0, t0 + 60_000L, "回首页")

        assertNull(DuplicateReviewPolicy.findReviewAnchor(listOf(mergedAway), candidate))
    }

    @Test
    fun captureTimeFallbackStillGroupsTheSamePendingPayment() {
        // 无障碍页面没解析到交易时间时，账本时间戳就是采集时刻；它仍然可以用于
        // 判断「这几次采集属于同一次支付会话」。
        val earlier = capture(1, t0, "未知商户", eventTimeNeedsConfirmation = true)
        val later = capture(0, t0 + 6 * 60_000L, "回首页", eventTimeNeedsConfirmation = true)

        assertEquals(1L, DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later)?.id)
    }

    @Test
    fun legacyShortWindowStillFlagsDifferentRealMerchantsWithinThreeMinutes() {
        val earlier = capture(1, t0, "瑞幸咖啡")
        val later = capture(0, t0 + 2 * 60_000L, "麦当劳")

        assertNotNull(
            "3 分钟内的既有疑似重复语义保持不变，仍交用户确认",
            DuplicateReviewPolicy.findReviewAnchor(listOf(earlier), later),
        )
    }
}
