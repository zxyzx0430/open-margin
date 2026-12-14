package com.qingheng.app.data.repository

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import kotlin.math.abs

/**
 * Local-only rule for "similar money, but not enough evidence to auto-merge".
 * Similar amount, merchant and time never suppress a same-source ledger row;
 * when this rule matches, the new row is retained and marked for review.
 */
object DuplicateReviewPolicy {
    const val WINDOW_MS: Long = 3 * 60_000L

    /**
     * 一次支付会话内，同一个复核组允许的最大时间跨度（10 分钟）。
     *
     * 与 [CrossSourceDuplicatePolicy.SCREENSHOT_WINDOW_MS]、手工记账的短窗口
     * 同一量级。只决定「哪些记录一起交给用户复核」，不决定自动合并：真正的合并
     * 仍然只认两侧相同且非空的订单号（[CaptureMergePolicy.isSamePayment]）。
     */
    const val GROUP_WINDOW_MS: Long = 10 * 60_000L

    const val SAME_SOURCE_BURST_WINDOW_MS: Long = 15_000L

    fun shouldFlag(existing: TransactionEntity?, candidate: TransactionEntity): Boolean {
        if (existing == null) return false
        if (samePlatformDistinctOrders(existing, candidate)) return false
        return existing.amountCents == candidate.amountCents &&
            existing.type == candidate.type &&
            existing.currency == candidate.currency &&
            abs(existing.timestamp - candidate.timestamp) <= WINDOW_MS
    }

    /** Full IDs are comparable only within the same payment platform, never by their suffix. */
    internal fun matchingOrder(existing: TransactionEntity, candidate: TransactionEntity): Boolean? {
        if (existing.source != candidate.source || existing.source !in setOf("WECHAT", "ALIPAY")) return null
        val a = existing.sourceTransactionId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val b = candidate.sourceTransactionId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return a.equals(b, ignoreCase = true)
    }

    private fun samePlatformDistinctOrders(existing: TransactionEntity, candidate: TransactionEntity): Boolean =
        matchingOrder(existing, candidate) == false

    /** The preview and write use the very same transition, including server-only pending records. */
    internal fun confirmedSeparate(incoming: TransactionEntity): TransactionEntity {
        require(CaptureMergePolicy.needsManualReview(incoming))
        return incoming.copy(duplicateOfId = null, remoteReviewStatus = ReviewStatus.CONFIRMED)
    }

    /** Only an explicit user choice can resolve a weak match. Never merge a missing or changed pair. */
    internal fun canMergeReviewedPair(original: TransactionEntity, incoming: TransactionEntity): Boolean =
        original.id != incoming.id && incoming.duplicateOfId == original.id &&
            !CaptureMergePolicy.needsManualReview(original) &&
            CaptureMergePolicy.needsManualReview(incoming) &&
            CaptureMergePolicy.canReceiveMerge(original) && CaptureMergePolicy.canReceiveMerge(incoming) &&
            original.type == incoming.type && original.currency == incoming.currency &&
            original.amountCents == incoming.amountCents &&
            !samePlatformDistinctOrders(original, incoming)

    /**
     * 一条新采集记录要挂到哪条已有记录上，作为复核卡片里的「疑似原记录」。
     *
     * 与 [shouldFlag] 的分工：`shouldFlag` 只回答「两条像不像」，这里回答「这一批
     * 已有记录里，新记录应该指向哪一条」。仓库在插入前用 [GROUP_WINDOW_MS] 粗筛
     * 同金额/方向/币种的近期行，再交给这里选组根。
     *
     * 组根是整组里最早的那条尚未被合并掉的记录，而不是「时间最近的那一条」：
     * 后者会形成 1←2←3←4 的链，用户把中间一条并掉后，后面的候选就失去了可合并
     * 的原记录（线上表现：4 条合并后仍剩 2 条）。所有后到记录都直接指向组根，
     * 复核页逐条合并即可收敛成一条。
     *
     * 归组需要满足下列之一：
     * - 与组内某条记录相距 ≤ [WINDOW_MS]（既有 3 分钟语义，不看商户）；
     * - 相距 ≤ [GROUP_WINDOW_MS]，且同支付平台、商户信息不足以区分（任一侧是
     *   空 / 占位名 / 页面导航文字）。两侧都是真实商户时——即使同名——不靠加宽
     *   窗口归组：那可能是同一家店连续两笔真实消费，多留一行用户能自己删，
     *   藏进复核组的那笔用户看不见。
     *
     * 组根到新记录的总跨度不得超过 [GROUP_WINDOW_MS]；超过就另起一组，避免同额
     * 消费链无限延长。返回的组根必须仍可接收合并（未删除、未排除、非转账退款），
     * 并且能沿着 `duplicateOfId` 链在本次取得的快照里找到——找不到就不猜。
     *
     * 订单号冲突按**整组**检查，而不是只比对中转行：一条没有订单号的记录可以把
     * 新记录接到组根上，但组根（或组内任何一条）如果已经写明了另一个订单号，
     * 这就是两笔能证明不同的支付，不能进同一个复核组。新记录没有订单号时，
     * 组内已有两个不同的同平台订单号同样拒绝——这个组本身已经不该再接收新记录。
     *
     * 返回值只会被写成 `duplicateOfId`，不会抑制写入，也不允许自动合并；账本仍然
     * 保留新行，等用户在复核页确认。
     */
    fun findReviewAnchor(
        existing: List<TransactionEntity>,
        candidate: TransactionEntity,
    ): TransactionEntity? {
        val byId = existing.associateBy { it.id }
        val groups = LinkedHashMap<Long, ReviewGroup>()
        for (row in existing) {
            if (row.id <= 0L || row.id == candidate.id) continue
            if (row.amountCents != candidate.amountCents) continue
            if (row.type != candidate.type) continue
            if (!row.currency.equals(candidate.currency, ignoreCase = true)) continue
            val root = rootOf(row, byId) ?: continue
            if (root.id == candidate.id) continue
            // 组的跨度按「组根到新记录」计算，而不是按相邻两条计算。
            if (abs(root.timestamp - candidate.timestamp) > GROUP_WINDOW_MS) continue
            // 3 分钟内保留既有语义（不比较平台）；加宽窗口不跨支付平台，即使组根
            // 是通过一条同平台的中转行接上的——把支付宝的采集并进微信行会丢钱。
            if (abs(root.timestamp - candidate.timestamp) > WINDOW_MS &&
                !samePaymentPlatform(root.source, candidate.source)
            ) {
                continue
            }
            val group = groups.getOrPut(root.id) { ReviewGroup(root) }
            group.members += row
            if (CaptureMergePolicy.canReceiveMerge(row) && canJoinReviewGroup(row, candidate)) {
                group.reachable = true
            }
        }
        return groups.values.asSequence()
            .filter { it.reachable }
            .filterNot { hasOrderIdConflict(it.members, candidate) }
            .map { it.root }
            .minWithOrNull(compareBy({ it.timestamp }, { it.id }))
    }

    /** 解析到同一个组根的记录集合；[reachable] 表示其中至少一条能与新记录归组。 */
    private class ReviewGroup(val root: TransactionEntity) {
        val members = mutableListOf(root)
        var reachable = false
    }

    /**
     * 组内订单号一致性。`canJoinReviewGroup` 只比较「某一条已有记录 vs 新记录」，
     * 发现不了「中转行没有订单号、组根却有另一个订单号」的组合，因此冲突检查
     * 必须放在解析出组根之后、对整组做。
     */
    private fun hasOrderIdConflict(
        members: List<TransactionEntity>,
        candidate: TransactionEntity,
    ): Boolean {
        if (members.any { samePlatformDistinctOrders(it, candidate) }) return true
        if (!candidate.sourceTransactionId.isNullOrBlank()) return false
        val distinctOrders = members.asSequence()
            .filter { it.source == candidate.source }
            .mapNotNull { it.sourceTransactionId?.trim()?.takeIf(String::isNotEmpty) }
            .map { it.lowercase() }
            .distinct()
            .take(2)
            .count()
        return distinctOrders > 1
    }

    private fun canJoinReviewGroup(existing: TransactionEntity, candidate: TransactionEntity): Boolean {
        val distance = abs(existing.timestamp - candidate.timestamp)
        return when {
            distance <= WINDOW_MS -> shouldFlag(existing, candidate)
            distance <= GROUP_WINDOW_MS -> canBridgeWideWindow(existing, candidate)
            else -> false
        }
    }

    /**
     * 加宽窗口只在「商户信息不足以区分」时启用：任一侧是空/占位名/页面导航文字。
     *
     * 页面导航文字（「回首页」等）被 OCR 读成商户名时，不能当成「另一家店」来
     * 阻断同一笔支付的归组；反过来，两侧都有真实商户时也不加宽——同名同额的两笔
     * 真实消费比「同一笔被扫两次」更需要保留在账本里。
     *
     * `eventTimeNeedsConfirmation` 不参与判断：无障碍页面没有解析到交易时间时，
     * 时间戳就是采集时刻（`TIME_SOURCE_CAPTURE`），它仍然准确描述「这次采集发生在
     * 什么时候」，正是分组要用的轴；这个标记只说明「付款时间还需用户确认」。
     */
    private fun canBridgeWideWindow(existing: TransactionEntity, candidate: TransactionEntity): Boolean {
        if (!samePaymentPlatform(existing.source, candidate.source)) return false
        if (samePlatformDistinctOrders(existing, candidate)) return false
        return !CaptureMergePolicy.hasMerchantInfo(existing.merchant) ||
            !CaptureMergePolicy.hasMerchantInfo(candidate.merchant)
    }

    /**
     * 沿 `duplicateOfId` 找到组根。链断了（原记录不在本次快照里、已不可合并、
     * 或数据成环）就返回 null：宁可让新记录另起一组，也不把 `duplicateOfId`
     * 指向一条复核页合并不掉的行。
     */
    private fun rootOf(
        row: TransactionEntity,
        byId: Map<Long, TransactionEntity>,
    ): TransactionEntity? {
        var current = row
        val visited = mutableSetOf<Long>()
        while (true) {
            if (!visited.add(current.id)) return null
            val parentId = current.duplicateOfId ?: return current
            val parent = byId[parentId] ?: return null
            if (!CaptureMergePolicy.canReceiveMerge(parent)) return null
            current = parent
        }
    }

    /** 微信和支付宝同额同方也是两笔钱：加宽窗口只在同一支付平台内成立。 */
    private fun samePaymentPlatform(first: String, second: String): Boolean =
        paymentPlatformOf(first) == paymentPlatformOf(second)

    private fun paymentPlatformOf(source: String): String = when (source) {
        TransactionSource.WECHAT.name -> TransactionSource.WECHAT.name
        TransactionSource.ALIPAY.name -> TransactionSource.ALIPAY.name
        else -> TransactionSource.OTHER.name
    }

    /**
     * Same-source, same-merchant, same-amount burst within seconds without an order ID
     * (e.g. accessibility window-content events re-firing while staying on one bill page).
     * Suppresses duplicate insertion instead of stacking identical `possible_duplicate` rows.
     */
    fun isSameSourceBurstDuplicate(
        existing: TransactionEntity?,
        candidate: TransactionEntity,
    ): Boolean {
        if (existing == null) return false
        if (candidate.source == "MANUAL") return false
        if (existing.source != candidate.source) return false
        if (!candidate.sourceTransactionId.isNullOrBlank()) return false
        return existing.amountCents == candidate.amountCents &&
            existing.type == candidate.type &&
            existing.currency == candidate.currency &&
            existing.merchant.trim().equals(candidate.merchant.trim(), ignoreCase = true) &&
            abs(existing.timestamp - candidate.timestamp) <= SAME_SOURCE_BURST_WINDOW_MS
    }
}
