package com.qingheng.app.capture.screenshot

import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.ReceiptAmountField
import com.qingheng.app.notification.ReceiptAmountRole
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max

/**
 * Deterministic page understanding for WeChat / Alipay transaction screenshots.
 *
 * OCR gives text plus positions; this object only applies explainable rules.
 * "No failure marker found" is never treated as proof of success: a completed
 * transaction needs an explicit completion marker on the page.
 *
 * Three page shapes need more than one-amount-one-draft handling:
 *  - future debit pages (支付分 / 先用后付) describe money that has not moved yet;
 *    the page keeps one expected-deduction amount and waits for evidence;
 *  - refund arrival pages describe one incoming refund, so an amount repeated in
 *    the header and in the "退款金额" row stays one refund draft;
 *  - a bill list shows several settled rows at once. Its rows carry no status
 *    word, because a list only prints money that already moved: a row with no
 *    unfinished word is finished. That completion is inferred from the list,
 *    which is enough for an ordinary payment but never for a transfer — a list
 *    never prints 已被接收 / 已收款, so the transfer keeps asking. A
 *    single-amount page is a detail page and keeps asking too, so the rule can
 *    never relax a real detail screenshot;
 *  - app chrome (记账日报 / 本月统计) and narration ("充电订单-预付4元") are not
 *    transactions at all.
 */
object ScreenshotPageInterpreter {

    const val PAGE_SUCCESS = "SUCCESS_PAGE"
    const val PAGE_DETAIL = "DETAIL_PAGE"
    const val PAGE_CHECKOUT = "CHECKOUT_PAGE"
    const val PAGE_LIST = "BILL_LIST"
    const val PAGE_UNKNOWN = "UNKNOWN"

    /**
     * File names are unreliable on ColorOS, HarmonyOS and OriginOS.
     * Recognize the app shell by two independent UI clues, not a payment word.
     */
    internal fun isOwnAppPageText(lines: List<String>): Boolean {
        val full = lines.joinToString(" ").lowercase()
        val appName = full.contains("清衡") || full.contains("open margin")
        val chrome = listOf(
            "自动记账向导", "记账与采集", "数据与同步", "账单诊断日志",
            "商户分类记忆", "常驻运行状态", "待核对", "记一笔",
            "同步冲突", "偏好设置", "截图识别待确认", "自动记账服务正常运行中",
            "待确认扫描结果", "去核对", "应用信息", "卸载",
            "原图留证", "记为退款", "编辑账单", "删除账单", "批量整理其他分类",
        )
        val navTabs = listOf("账单", "统计", "预算", "订阅", "设置")
        val navMatches = navTabs.count { tab -> lines.any { it.trim() == tab } }
        val homeMatches = listOf("本月支出", "本月收入", "搜索账单", "结余").count { full.contains(it) }
        val found = chrome.count { full.contains(it) }
        return (appName && (found >= 1 || navMatches >= 3 || homeMatches >= 2)) ||
            found >= 3 ||
            navMatches >= 4 ||
            (navMatches >= 3 && homeMatches >= 2)
    }

    private val WECHAT_MARKERS = listOf(
        "微信支付", "微信", "零钱", "转账给", "收款方", "付款给", "当前状态", "支付分",
    )
    private val ALIPAY_MARKERS = listOf(
        "支付宝", "账单详情", "交易成功", "付款方式", "订单号", "花呗", "余额宝",
        "Payment successful", "Payment method", "Trading partner",
    )
    private val LIST_MARKERS = listOf("全部账单", "账单明细", "收支明细", "账单记录")
    private val CHECKOUT_MARKERS = listOf("立即支付", "确认付款", "确认转账", "请输入金额")

    private val COMPLETED_MARKERS = listOf(
        "交易成功", "支付成功", "付款成功", "转账成功", "交易完成", "已到账",
        "已存入零钱", "已收款", "收款成功", "支付完成", "自动扣款成功", "扣款成功", "Payment successful",
        "零钱提现已到账", "缴费成功", "已缴清", "免密支付扣款成功", "扣费成功", "自动续费扣费成功",
    )
    /** A refund that arrived is finished money, even though 已退回 reads like a cancellation. */
    private val REFUND_COMPLETED_MARKERS = listOf(
        "退款成功", "退款到账", "退款到账通知", "退款完成", "退款已到账", "退款已原路退回", "已全额退款",
    )
    private val PENDING_MARKERS = listOf(
        "等待对方确认", "待收款", "待领取", "待对方接收", "处理中", "支付处理中", "退款处理中", "转账处理中", "对方未领取", "待对方收款", "等待领取", "预计明天到账",
    )
    /**
     * 主语是对方的收款措辞。它们出现在付款方的结果页上：钱是我付出去的。
     * 单独一条「收款」只说明页面在讲收款，方向由谁收款决定，所以这一组必须先于
     * 裸「收款」判断生效。
     */
    private val COUNTERPARTY_RECEIVED_MARKERS = listOf(
        "对方已收款", "对方已收到", "对方已领取", "已收款方",
    )
    private val CREATED_MARKERS = listOf(
        "待付款", "等待付款", "已创建", "待支付", "订单已生成", "预计扣费", "先用后付",
    )
    private val CANCELLED_MARKERS = listOf("已取消", "已关闭", "交易关闭", "已过期", "已退还", "已退回")
    private val FAILED_MARKERS = listOf("支付失败", "转账失败", "交易失败", "提现失败")

    /** Login / security notices are not payments, even when they carry the app name. */
    private val NOTICE_MARKERS = listOf(
        "登录通知", "新设备登录", "异地登录", "登录保护", "验证码", "微信团队",
    )

    /** 微信支付分 / 先用后付: the order exists but nothing has been charged. */
    private val FUTURE_DEBIT_MARKERS = listOf(
        "订单已生成", "预计扣费", "先用后付", "自动确认收货", "确认收货后扣款",
    )
    private val DEDUCTION_LABELS = listOf("预计扣费金额", "扣费金额", "预计扣款", "扣款金额", "待扣金额")

    /** A generic order total that may merely repeat the card's expected debit. */
    private const val ORDER_TOTAL_LABEL = "订单金额"

    /** The labelled refund row that carries the amount a refund page repeats. */
    private const val REFUND_AMOUNT_LABEL = "退款金额"

    /** Refund arrival pages: one incoming refund, never the surrounding statistics. */
    private val REFUND_PAGE_MARKERS = listOf(
        "退款金额", "退款成功", "退款到账", "退款详情", "退款已原路退回", "已全额退款",
    )

    /** Footer / app-chrome statistics and promo banners that sit under a payment page and are not transactions. */
    private val NOISE_LINE_MARKERS = listOf(
        "记账日报", "昨日支出", "昨日收入", "今日支出", "本周支出",
        "本月统计", "本月支出", "上月支出", "收支分析", "账单分析", "消费报表",
        "支付奖励", "签到金", "攒满可提现", "无门槛到店红包", "碰一下券包",
        "神奇物种抽卡", "提现免费券", "提现笔笔省", "分分捐计划进行中",
        "领小红花状态", "可给对方留言", "如有银行入账结果等疑问",
        "可查看详情和联系银行客服", "查看此银行卡余额",
        "管理当前自动扣款服务", "管理自动扣款服务",
    )

    /** Field labels and chrome that must never be read as a merchant name. */
    private val MERCHANT_STOPWORDS = listOf(
        "金额", "时间", "单号", "状态", "方式", "备注", "说明", "详情", "统计", "日报",
        "支付", "收款", "转账", "退款", "订单", "零钱", "钱包", "账单",
        "商户名称", "商品详情", "支付服务", "服务消息", "支付消息", "我的账单", "优惠",
        "Payment successful", "Payment method", "Debit amount", "Total debit", "Trading partner",
    )

    private val REAL_SHOU_FU_PREFIXES = listOf(
        "收款", "收益", "收入", "收费", "收银", "收藏", "收货", "收购", "收据", "收条", "收件",
        "付款", "付费", "付清",
    )

    /**
     * Rows that surround a bill-list card and can never be a shop name: the
     * payment-method sentence (使用…支付 / 零钱 / 储蓄卡 / 信用卡 / 余额), the
     * 账单详情 row and the 分分捐 / 领小红花 footer. On these cards the shop
     * header itself sits two to seven rows above the amount.
     */
    private val MERCHANT_INTERFERENCE = listOf(
        "使用", "支付方式", "付款方式", "Payment method", "Debit amount", "Total debit",
        "Trading partner", "零钱", "储蓄卡", "信用卡", "余额", "花呗", "Huabei",
        "账单详情", "交易详情", "查看详情", "查看退款详情", "查看交易详情",
        "分分捐", "领小红花", "支付服务", "我的账单", "服务消息", "支付消息",
    )

    /** How many rows above the amount a shop name may sit on a bill-list card. */
    private const val MERCHANT_LOOKUP_LINES = 7

    /**
     * Product cap (ZXY-21): a single receipt / detail page describes exactly one
     * transaction, so it may contribute at most one candidate.
     */
    internal const val MAX_SINGLE_PAGE_CANDIDATES = 1

    /** Product cap (ZXY-21): a settled bill list may contribute at most ten rows. */
    internal const val MAX_BILL_LIST_ROWS = 10

    /**
     * The footer a bill-list card prints under its amount. A detail page is
     * already open, so it never prints one below the amount.
     */
    private val BILL_ROW_FOOTERS = listOf("账单详情", "交易详情")

    /** The payment-method sentence every bill-list card carries. */
    private fun isPaymentMethodRow(line: String): Boolean {
        val text = line.trim()
        if (text.contains("支付方式") || text.contains("付款方式") || text.contains("Payment method")) return true
        return text.startsWith("使用") && text.contains("支付")
    }

    /** Any of these words means the row's money has not settled. */
    private val NON_FINAL_MARKERS =
        PENDING_MARKERS + CREATED_MARKERS + CANCELLED_MARKERS + FAILED_MARKERS

    /**
     * WeChat chat transfer bubbles: the amount, the counterparty's action and
     * the word 转账. Settled state words establish completion; when readable
     * geometry is available, direction uses the combination of state and side.
     * 待接收 is drawn on both sides and alone proves neither direction nor completion.
     */
    private val TRANSFER_BUBBLE_STATES = listOf("已被接收", "已接收", "已收款", "待接收")

    /** A page span narrower than this cannot prove which side a bubble sits on. */
    private const val MIN_BUBBLE_SPAN = 240

    private val ORDER_ID_REGEX =
        Regex("(?:订单号|交易单号|交易号|订单编号)\\s*[:：]?\\s*([A-Za-z0-9][A-Za-z0-9_-]{7,79})(?![A-Za-z0-9_-])")

    /**
     * A line that starts with a currency amount: `¥48.00`, `-¥36.50`, `¥ 1.85 元`.
     * Without an amount label this is the only accepted shape.
     */
    private val CURRENCY_LINE_REGEX = Regex(
        "^\\s*([-+])?\\s*[¥￥]\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)(?![0-9.,])\\s*元?",
    )

    /** A whole line that is only a number with the 元 suffix: `48.00元`. */
    private val YUAN_LINE_REGEX = Regex(
        "^\\s*([-+])?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*元\\s*$",
    )

    /**
     * A labelled amount: `退款金额 ¥1.85`, `预计扣费金额 9.65元`, `合计 48.00元`.
     * The number still has to carry 元 or a currency sign, otherwise narration
     * such as "充电订单-预付4元" would count as money.
     */
    private val LABELLED_AMOUNT_REGEX = Regex(
        "(金额|实付|实收|应付|合计|支付|收款|退款|退回|扣费|扣款|付款|转账|收入|支出|缴费)" +
            "[^0-9¥￥\\n]{0,6}([¥￥])?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)(?![0-9.,])\\s*(元)?",
    )

    private val DATE_TIME_REGEX = Regex(
        "(\\d{4})[-/年](\\d{1,2})[-/月](\\d{1,2})日?\\s*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?",
    )

    /** `11月19日 20:10`: a real date that carries no year; resolved to the nearest year. */
    private val MONTH_DAY_TIME_REGEX = Regex(
        "(?:^|[^0-9])(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日\\s*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?",
    )
    /** A date-shaped token: `11月19日` / `11月`, not `每日优鲜` or `月饼`; also `2026-11`, `11/19`. */
    private val DATE_TOKEN_REGEX = Regex("(\\d{1,2})\\s*[月日]|\\d{1,4}\\s*[-/]\\s*\\d{1,2}")
    private val TIME_ONLY_REGEX = Regex("(\\d{1,2}):(\\d{2})(?::(\\d{2}))?")
    private val RELATIVE_DAY_REGEX = Regex("大前天|前天|昨天|昨日|今天|今日")
    /** `周一` / `星期天`: a weekday label is date evidence, not merchant text. */
    private val WEEKDAY_REGEX = Regex("(?:^|[\\s:：])(?:星期|周)([一二三四五六日天])")
    private val WALLET_LEDGER_AMOUNT_REGEX = Regex("^([-+])([0-9][0-9,]*(?:\\.[0-9]{1,2})?)$")
    private val BARE_DECIMAL_AMOUNT_REGEX = Regex("^\\s*([-+])?\\s*([0-9][0-9,]*\\.[0-9]{2})\\s*$")
    private val EMBEDDED_PARTIAL_REFUND_BADGE_REGEX =
        Regex("已退款\\s*[（(]\\s*[¥￥]?\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?\\s*[)）]")
    private val ALIPAY_DETAIL_FIELD_ANCHORS = listOf(
        "付款方式", "支付方式", "创建时间", "支付时间", "付款时间", "订单号", "商品说明", "退款方式",
    )
    private val YEAR_MONTH_HEADER_REGEX = Regex("(\\d{4})年(\\d{1,2})月")
    private val STATUS_BAR_CLOCK_REGEX = Regex("^\\d{1,2}:\\d{2}[….•·\\s]+$")
    private val STATUS_BAR_BACK_BADGE_REGEX = Regex("^<\\d+$")
    private val APP_HEADER_MARKERS = listOf("微信支付", "支付消息", "服务消息", "零钱明细")

    fun interpret(
        blocks: List<TextBlock>,
        capturedAtMs: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): ScreenshotPageEvidence {
        val ordered = blocks.filter { it.text.isNotBlank() }.sortedWith(
            compareBy({ it.top }, { it.left }),
        )
        if (ordered.isEmpty()) {
            return ScreenshotPageEvidence(
                platform = CaptureCandidate.PLATFORM_UNKNOWN,
                pageType = PAGE_UNKNOWN,
                transactionLike = false,
                drafts = emptyList(),
                reason = "no text recognised",
            )
        }
        if (isOwnAppPageText(ordered.map { it.text })) {
            return ScreenshotPageEvidence(
                platform = CaptureCandidate.PLATFORM_UNKNOWN,
                pageType = PAGE_UNKNOWN,
                transactionLike = false,
                drafts = emptyList(),
                reason = "own app chrome, not a payment page",
            )
        }
        // Non-payment application chrome must not be promoted to a receipt just
        // because an embedded banner happens to display a payment term.
        val shellWords = setOf("开始游戏", "继续游戏", "跳过广告", "观看广告", "横屏模式", "立即下载", "打开应用")
        val nonPaymentShell = ordered.count { it.text.trim() in shellWords } >= 2
        val hasReceiptIdentity = ordered.any { block ->
            ORDER_ID_REGEX.containsMatchIn(block.text) ||
                listOf("收款方", "付款给", "商户全称", "交易对方").any(block.text::contains)
        }
        if (nonPaymentShell && !hasReceiptIdentity) {
            return ScreenshotPageEvidence(
                platform = CaptureCandidate.PLATFORM_UNKNOWN,
                pageType = PAGE_UNKNOWN,
                transactionLike = false,
                drafts = emptyList(),
                reason = "non-payment application chrome",
            )
        }
        // Footer statistics, promo banners and phone status-bar chrome belong to the shell, not to the transaction.
        val chromeStripped = stripStatusBarChrome(ordered)
        val serviceStream = isWechatServiceStream(chromeStripped)
        val rawContent = (if (serviceStream) stripDailyReportCards(chromeStripped) else chromeStripped)
            .filterNot { isNoiseLine(it.text) }
        val allText = rawContent.joinToString("\n") { it.text }
        val normalizedContent = normalizeAlipayDetailContent(
            platform = detectPlatform(allText),
            blocks = rawContent,
        )
        val content = if (serviceStream) normalizedContent else reconcileRefundReceipt(reconcileReceiptBreakdown(reconcileExplicitReceipt(bindSplitAmountLabels(normalizedContent))))
        val effectiveAllText = content.joinToString("\n") { it.text }
        if (isOwnAppUiPage(effectiveAllText)) {
            return ScreenshotPageEvidence(
                platform = CaptureCandidate.PLATFORM_UNKNOWN,
                pageType = PAGE_UNKNOWN,
                transactionLike = false,
                drafts = emptyList(),
                reason = "own app screenshot",
            )
        }
        if (allText.contains("零钱明细") &&
            content.any { WALLET_LEDGER_AMOUNT_REGEX.matchEntire(it.text.trim()) != null }
        ) {
            parseWechatWalletLedger(content, capturedAtMs, timeZone)?.let { return it }
        }
        val platform = detectPlatform(allText).let { detected ->
            // A chat screenshot often carries no app name at all. The transfer
            // bubble itself (amount + 已被接收/已收款/待接收 + 转账) is then the
            // only proof that this is a WeChat payment page.
            if (detected == CaptureCandidate.PLATFORM_UNKNOWN && isTransferBubbleText(allText)) {
                CaptureCandidate.PLATFORM_WECHAT
            } else {
                detected
            }
        }
        // A quoted or embedded bill-list label inside a chat bubble is not the page title.
        val chatShell = content.any { it.text.trim().replace(" ", "") == "按住说话" } &&
            isTransferBubbleText(allText)
        val classificationText = if (chatShell) {
            content.filterNot { LIST_MARKERS.any(it.text::contains) }.joinToString("\n") { it.text }
        } else allText
        // Home conversation-list previews and monthly history aggregates are
        // not individual receipts. Require multiple independent navigation
        // labels, not a lone keyword that may occur on an actual payment.
        val labels = ordered.map { it.text.trim().replace(" ", "") }.toSet()
        val homeTitle = labels.any { Regex("微信(?:[（(]\\d+[）)])?").matches(it) }
        val homeNavigation = listOf("通讯录", "发现", "我").all { it in labels }
        val croppedHome = listOf("公众号", "服务号", "微信支付").all { it in labels } &&
            labels.count { Regex("""^[\[【（(]?\d+条(?:通知)?[\]】）)]?.*""").matches(it) } >= 1
        val wechatHome = homeTitle && (homeNavigation || croppedHome)
        val alipayHistory = labels.any { it.contains("搜索交易记录") } &&
            listOf("全部", "支出", "转账", "退款", "订单", "筛选").count { it in labels } >= 4 &&
            labels.any { it.contains("收支分析") || it == "列表" || it == "分析" }
        // A transfer detail page must be recognised BEFORE the list-page gate. Its
        // top-right chrome reads 全部账单, which is also a LIST_MARKER, so the old
        // order threw away a settled transfer that printed its own 转账单号 and
        // 转账时间 (feedback FB-1203-8336: five identical captures, every one
        // rejected as "bill list pages belong to the import flow"). A real bill list
        // stacks several signed amounts and carries no 转账单号 field block, so the
        // parser's one-amount + order-number requirement keeps them apart.
        parseWechatTransferDetail(content, platform, capturedAtMs, timeZone)?.let { return it }

        val pageType = if (wechatHome || alipayHistory) PAGE_LIST else
            detectPageType(classificationText, content.any { amountOf(it.text) != null })
        if (pageType == PAGE_LIST) {
            return ScreenshotPageEvidence(
                platform = platform,
                pageType = pageType,
                transactionLike = false,
                drafts = emptyList(),
                reason = "bill list pages belong to the import flow",
            )
        }
        // An explicitly closed checkout with a zero actual debit is not
        // money movement. Preserve prior waiting behavior without that proof.
        if (COMPLETED_MARKERS.none(allText::contains) &&
            listOf("订单已关闭", "交易关闭", "已取消").any(allText::contains) &&
            content.any { Regex("""^实际(?:扣款|支付|付款)\s*[:：]?\s*[¥￥]?\s*0(?:\.0{1,2})?\s*元?$""").matches(it.text.trim()) }) {
            return ScreenshotPageEvidence(platform, pageType, false, emptyList(), reason = "closed checkout with zero debit")
        }
        if (isNoticePage(allText)) {
            return ScreenshotPageEvidence(
                platform = platform,
                pageType = pageType,
                transactionLike = false,
                drafts = emptyList(),
                reason = "login or security notice, not a payment",
            )
        }
        // A created-but-not-charged page still needs a supported transaction
        // source, but its marker is later attached to only the matching segment.
        val hasFutureDebitMarker = FUTURE_DEBIT_MARKERS.any(allText::contains)
        // Only WeChat / Alipay result pages are interpreted. An unknown app is
        // ignored instead of being turned into a guessed draft.
        if (platform == CaptureCandidate.PLATFORM_UNKNOWN && !hasFutureDebitMarker) {
            return ScreenshotPageEvidence(
                platform = platform,
                pageType = pageType,
                transactionLike = false,
                drafts = emptyList(),
                reason = "not a WeChat or Alipay payment page",
            )
        }

        tryConsolidateChatTransfer(content, platform, pageType, capturedAtMs, timeZone)?.let {
            return it
        }

        // A transfer opened from the chat bubble becomes a full detail page with a
        // close button and back arrow, which is not a page shape the chat-bubble
        // consolidator can read: it needs two opposite-side bubbles that a detail
        // page does not have. The page itself prints the settled facts (amount,
        // 转账时间 / 收款时间, 转账单号), so it is parsed on its own terms instead of
        // being dropped as "no transaction fields".
        parseWechatTransferDetail(content, platform, capturedAtMs, timeZone)?.let { return it }

        val segments = if (serviceStream) splitServiceStream(content) else splitSegments(content)
        if (segments.isEmpty()) {
            return ScreenshotPageEvidence(
                platform = platform,
                pageType = pageType,
                transactionLike = false,
                drafts = emptyList(),
                reason = "no transaction fields",
            )
        }
        // Horizontal page span, used only to tell which side a chat bubble is
        // drawn on. Without real boxes there is no side and no guess.
        val boxedContent = content.filter { hasGeometry(it) }
        val pageLeft = boxedContent.minOfOrNull { it.left } ?: 0
        val pageRight = boxedContent.maxOfOrNull { it.right } ?: 0
        // Status evidence belongs to the card that carries it. A refund marker on
        // one card must not retype, complete or suppress another payment card on
        // the same page, and a future-debit marker must not hide its neighbour.
        val cards = mergeWithdrawalProgressCards(mergeRepeatedRefundCards(segments))
        // A bill list prints only money that already moved, so a row with no
        // unfinished word is settled. Card-level, because one list screenshot
        // can hold several rows and one unfinished row must not stop the rest.
        val settledRowCards = settledBillRowCards(cards) + if (serviceStream) {
            cards.filter { isProvenServicePayment(it.blocks) }.map { it.index }
        } else emptyList()
        val refundCard = cards.associate { card -> card.index to carriesAny(card.blocks, REFUND_PAGE_MARKERS) }
        val futureDebitCard = cards.associate { card ->
            card.index to carriesAny(card.blocks, FUTURE_DEBIT_MARKERS)
        }
        val deductionCard = cards.associate { card -> card.index to carriesAny(card.blocks, DEDUCTION_LABELS) }
        // A generic 订单金额 that repeats the expected debit is the same card's
        // total, not a second transaction. Only those repeats are dropped.
        val repeatedOrderTotals = if (deductionCard.containsValue(true)) {
            duplicateOrderTotals(cards, deductionCard)
        } else {
            emptySet()
        }
        var drafts = cards.mapNotNull { card ->
            if (card.index in repeatedOrderTotals) return@mapNotNull null
            buildDraft(
                card.index,
                card.blocks,
                platform,
                pageType,
                capturedAtMs,
                timeZone,
                pageLeft,
                pageRight,
            )
        }
        if (drafts.isEmpty()) {
            return ScreenshotPageEvidence(
                platform = platform,
                pageType = pageType,
                transactionLike = false,
                drafts = emptyList(),
                reason = "no transaction fields",
            )
        }
        if (settledRowCards.isNotEmpty()) {
            drafts = drafts.map { draft ->
                if (draft.index !in settledRowCards) return@map draft
                val row = draft.copy(settledBillRow = true)
                // An explicit status word always wins; only a row that said
                // nothing at all is read as settled — and that completion is
                // then inferred from the list, not stated by the page.
                if (draft.completionStatus != CaptureCandidate.COMPLETION_UNKNOWN) return@map row
                row.copy(
                    completionStatus = CaptureCandidate.COMPLETION_COMPLETED,
                    completionExplicit = true,
                    completionInferredFromList = true,
                    reason = "settled bill list row",
                )
            }
        }
        if (futureDebitCard.containsValue(true) || deductionCard.containsValue(true)) {
            val anyFutureDebit = futureDebitCard.containsValue(true)
            drafts = drafts.map { draft ->
                val ownFutureDebit = futureDebitCard[draft.index] == true
                val expectedDebit = deductionCard[draft.index] == true && anyFutureDebit
                val card = cards.first { it.index == draft.index }
                val amountBlock = card.blocks.firstOrNull { amountOf(it.text) != null }
                val charged = card.blocks.any { block ->
                    isCompletionMarker(block.text) && isBoundStatus(block, amountBlock) &&
                        listOf("扣款成功", "自动扣款成功", "支付成功", "付款成功", "支付完成").any(block.text::contains)
                }
                if (ownFutureDebit && charged && draft.completionStatus == CaptureCandidate.COMPLETION_COMPLETED) {
                    draft.copy(reason = "settled future debit; needs confirmation",
                        reviewRequirement = ReviewRequirement.SETTLED_FUTURE_DEBIT)
                } else if ((ownFutureDebit || expectedDebit) && !charged &&
                    draft.completionStatus !in setOf(CaptureCandidate.COMPLETION_CANCELLED, CaptureCandidate.COMPLETION_FAILED)
                ) {
                    draft.copy(
                        completionStatus = CaptureCandidate.COMPLETION_CREATED,
                        completionExplicit = true,
                        reason = "future debit; nothing charged yet",
                    )
                } else {
                    draft
                }
            }
        }
        if (refundCard.containsValue(true)) {
            drafts = drafts.map { draft ->
                if (refundCard[draft.index] != true) return@map draft
                val card = cards.first { it.index == draft.index }
                val amountBlock = card.blocks.firstOrNull { amountOf(it.text) != null }
                val refundCompleted = card.blocks.any { block ->
                    REFUND_COMPLETED_MARKERS.any(block.text::contains) &&
                        isCompletionMarker(block.text) && (isBoundStatus(block, amountBlock) ||
                        (serviceStream && isDatedSingleAmountCard(card.blocks) &&
                            block.text.trim() == "退款到账通知"))
                }
                val ambiguousCompletion = !refundCompleted &&
                    draft.completionStatus == CaptureCandidate.COMPLETION_COMPLETED
                draft.copy(
                    kind = CaptureCandidate.KIND_REFUND,
                    direction = CaptureCandidate.DIRECTION_INCOME,
                    directionExplicit = true,
                    completionStatus = if (refundCompleted) {
                        CaptureCandidate.COMPLETION_COMPLETED
                    } else if (ambiguousCompletion) {
                        CaptureCandidate.COMPLETION_UNKNOWN
                    } else {
                        draft.completionStatus
                    },
                    completionExplicit = !ambiguousCompletion && (draft.completionExplicit || refundCompleted),
                    reason = "incoming refund",
                )
            }
        }
        // A refund page repeats the amount once in the header and once in the
        // 退款金额 row. Which card the status line lands in depends on OCR
        // geometry, so the duplicate is dropped page-wide: any other draft with
        // the labelled refund amount in refund/income shape is the same money,
        // never a second incoming payment to confirm.
        val labelledRefundAmounts = cards
            .flatMap { card -> card.blocks }
            .filter { block -> block.text.contains(REFUND_AMOUNT_LABEL) }
            .mapNotNull { block -> amountOf(block.text) }
            .toSet()
        if (labelledRefundAmounts.isNotEmpty()) {
            drafts = drafts.filterNot { draft ->
                val card = cards.first { it.index == draft.index }
                draft.amountCents?.let { it in labelledRefundAmounts } == true &&
                    !carriesAny(card.blocks, listOf(REFUND_AMOUNT_LABEL)) &&
                    (
                        draft.kind == CaptureCandidate.KIND_REFUND ||
                            (draft.direction == CaptureCandidate.DIRECTION_INCOME &&
                                draft.merchantCandidates.isEmpty())
                        )
            }
        }
        val reconciled = futureDebitCard.containsValue(true) ||
            deductionCard.containsValue(true) || refundCard.containsValue(true)
        // ZXY-21 root fix: an amount region must prove a completed transaction
        // before it may become a candidate. A product page, a tier price list or
        // a checkout total carries money but no completion evidence; the old
        // code turned every such amount line into a "please confirm" card.
        // Evidence is read per card, so a status word or order number printed
        // elsewhere on the page can never borrow another region's amount.
        val noEvidenceDropped = mutableSetOf<Int>()
        drafts = drafts.filter { draft ->
            val blocks = cards.firstOrNull { it.index == draft.index }?.blocks.orEmpty()
            val keep = hasTransactionEvidence(draft, blocks)
            if (!keep) noEvidenceDropped += draft.index
            keep
        }
        if (drafts.isEmpty()) {
            return ScreenshotPageEvidence(
                platform = platform,
                pageType = pageType,
                transactionLike = false,
                drafts = emptyList(),
                reason = "no completion evidence",
            )
        }
        // Every evidenced region is kept for the ambiguity checks below, even
        // when the product cap will drop some of them. A second completed amount
        // is still proof that the page is ambiguous: silently keeping only the
        // first one would turn a conflicting page into a confidently booked row.
        val evidenceDrafts = drafts
        // Product caps (ZXY-21): a structurally settled bill list may print up
        // to ten rows; every other page shape is one transaction. When the cap
        // forces a choice, a settled transaction wins over a not-yet-settled
        // placeholder (待付款 / 处理中 / 先用后付); equal states keep page order.
        val billListPage = settledRowCards.isNotEmpty() || pageType == PAGE_LIST
        val cap = if (billListPage) MAX_BILL_LIST_ROWS else MAX_SINGLE_PAGE_CANDIDATES
        if (evidenceDrafts.size > cap) {
            val orderedForCap = evidenceDrafts.sortedByDescending {
                it.completionStatus == CaptureCandidate.COMPLETION_COMPLETED
            }
            drafts = orderedForCap.take(cap)
        }
        // Conflict detection must not be polluted by amount regions that carried
        // no transaction evidence at all (a price list's decoy ¥). Over-cap rows
        // are different: they still count as competing evidence. When nothing was
        // dropped the old page-wide content is used unchanged, so every
        // pre-existing page keeps its previous answer.
        val conflictContent = if (noEvidenceDropped.isEmpty()) {
            content
        } else {
            cards.filter { it.index !in noEvidenceDropped }.flatMap { it.blocks }
        }
        // A single receipt can contain several numeric fields; OCR geometry alone
        // cannot turn each number into a separate settled transaction. Mixed
        // polarity or competing payment/refund labels require independent card
        // evidence, not just proximity to a shared page status.
        val mixedDirections = evidenceDrafts.map { it.direction }.filter {
            it != CaptureCandidate.DIRECTION_UNKNOWN
        }.distinct().size > 1
        // Competing role labels and refund/reversal words are ambiguity signals
        // even when the competing amount region itself had no bound status.
        // They are read from the whole page; only the generic "two different
        // amounts" check below uses [conflictContent], so a price decoy cannot
        // turn a single real receipt into a conflict.
        val mixedRefundAndPayment = content.any { it.text.contains("退款") } &&
            content.any { block -> COMPLETED_MARKERS.any(block.text::contains) }
        val incomingRole = Regex("""(?:收入|实收|收款金额)\s*[:：]?\s*[¥￥]?\s*[0-9]""")
        val outgoingRole = Regex("""(?:支出|实付|应付|付款金额)\s*[:：]?\s*[¥￥]?\s*[0-9]""")
        val opposingAmountLabels = content.any { incomingRole.containsMatchIn(it.text) } &&
            content.any { outgoingRole.containsMatchIn(it.text) }
        val currencyFields = Regex("""[¥￥]\s*([0-9,]+(?:\.[0-9]{1,2})?)""")
        val rawDistinctAmounts = content.flatMap { block ->
            currencyFields.findAll(block.text).mapNotNull { centsOf(it.groupValues[1]) }.toList()
        }.distinct().size
        val positiveSettlement = content.any { block -> COMPLETED_MARKERS.any(block.text::contains) }
        val refundOrReversal = content.any { block ->
            listOf("退款", "退还", "退回", "撤销").any(block.text::contains)
        }
        fun hasIndependentIdentity(draft: TransactionDraft): Boolean =
            draft.index in settledRowCards || !draft.orderId.isNullOrBlank() ||
                draft.merchantCandidates.any { name ->
                    listOf("收入", "支出", "实收", "实付", "应付", "订单信息", "交易信息", "已退款")
                        .none { name.trim() == it }
                }
        val independentlyIdentified = evidenceDrafts.all { draft ->
            hasIndependentIdentity(draft) ||
                (draft.kind == CaptureCandidate.KIND_REFUND &&
                    cards.first { it.index == draft.index }.blocks.any { it.text.contains(REFUND_AMOUNT_LABEL) })
        }
        val distinctAmounts = countDistinctAmounts(conflictContent) > 1
        val roleConflict = opposingAmountLabels && rawDistinctAmounts > 1 &&
            (evidenceDrafts.size < 2 || !independentlyIdentified)
        // Reversal and settlement words may coexist in a genuine multi-card
        // page, but not establish two amounts without independently bound identities.
        val unresolvedReversal = positiveSettlement && refundOrReversal && rawDistinctAmounts > 1 &&
            (evidenceDrafts.size < 2 || !independentlyIdentified) &&
            labelledRefundAmounts.isEmpty()
        val conflicting = roleConflict || unresolvedReversal || (distinctAmounts && (
            (!reconciled && evidenceDrafts.size == 1) ||
                (evidenceDrafts.size > 1 &&
                    (mixedDirections || mixedRefundAndPayment || opposingAmountLabels) &&
                    !independentlyIdentified) ||
                (evidenceDrafts.size > 1 && !reconciled && evidenceDrafts.none {
                    hasIndependentIdentity(it)
                } && conflictContent.all { hasGeometry(it) })
            ))
        return ScreenshotPageEvidence(
            platform = platform,
            pageType = pageType,
            transactionLike = pageType != PAGE_CHECKOUT,
            drafts = drafts.map { if (conflicting) it.copy(reason = "conflicting amounts") else it },
            conflictingFields = conflicting,
            reason = if (conflicting) "conflicting amounts" else "parsed",
        )
    }

    // A platform name in an explicit contact phrase is not a payment-source
    // signal. Remove only that phrase from platform scoring, not from OCR,
    // page classification, or transaction parsing. Do not consume payment
    // words such as "contact WeChat Pay support" or standalone platform names.
    private val CONTACT_PLATFORM_MENTION = Regex(
        """(?:微信|支付宝)[ \t]*(?:同号|号[ \t]*[:：]|联系方式)|(?:联系|添加|加)[ \t]*(?:微信|支付宝)(?![ \t]*(?:支付|账单|转账|收款|付款|零钱|客服))"""
    )

    private fun detectPlatform(text: String): String {
        val platformText = CONTACT_PLATFORM_MENTION.replace(text, " ")
        val wechat = WECHAT_MARKERS.count { platformText.contains(it) }
        val alipay = ALIPAY_MARKERS.count { platformText.contains(it) }
        return when {
            wechat == 0 && alipay == 0 -> CaptureCandidate.PLATFORM_UNKNOWN
            wechat >= alipay -> CaptureCandidate.PLATFORM_WECHAT
            else -> CaptureCandidate.PLATFORM_ALIPAY
        }
    }

    private fun detectPageType(text: String, hasAmountLine: Boolean): String {
        if (LIST_MARKERS.any(text::contains) || text.lineSequence().any { it.trim() == "全部交易" }) return PAGE_LIST
        if (CHECKOUT_MARKERS.any(text::contains) &&
            COMPLETED_MARKERS.none(text::contains)
        ) {
            return PAGE_CHECKOUT
        }
        if (COMPLETED_MARKERS.any(text::contains)) return PAGE_SUCCESS
        if (PENDING_MARKERS.any(text::contains) ||
            CREATED_MARKERS.any(text::contains) ||
            CANCELLED_MARKERS.any(text::contains) ||
            FAILED_MARKERS.any(text::contains)
        ) {
            return PAGE_DETAIL
        }
        if (text.contains("账单详情") || text.contains("交易详情")) return PAGE_DETAIL
        return if (hasAmountLine) PAGE_DETAIL else PAGE_UNKNOWN
    }

    private fun isNoticePage(text: String): Boolean =
        COMPLETED_MARKERS.none(text::contains) && NOTICE_MARKERS.any(text::contains)

    // Only the WeChat Pay message stream has this exact header and bottom navigation.
    // Do not relax detail-page or actual bill-list gates just because a page has money.
    private fun isWechatServiceStream(blocks: List<TextBlock>): Boolean {
        val labels = blocks.map { it.text.trim() }.toSet()
        return "微信支付" in labels && listOf("我的账单", "支付服务", "优惠").count { it in labels } >= 2
    }

    private val SERVICE_DIVIDER = Regex(
        "^(?:(?:今天|昨天|昨日|前天|(?:周|星期)[一二三四五六日天]|\\d{1,2}月\\d{1,2}日)\\s*)?\\d{1,2}:\\d{2}$",
    )

    private fun isServiceDivider(block: TextBlock): Boolean =
        hasGeometry(block) && SERVICE_DIVIDER.matches(block.text.trim())

    // Remove an entire statistics card before amount anchoring and page classification.
    // Never strip a real list title globally; this rule is scoped to the report block.
    private fun stripDailyReportCards(blocks: List<TextBlock>): List<TextBlock> {
        val result = mutableListOf<TextBlock>()
        var inReport = false
        for (block in blocks) {
            val line = block.text.trim()
            if (line == "记账日报") {
                inReport = true
                continue
            }
            if (inReport) {
                if (isServiceDivider(block)) inReport = false
                else continue
            }
            result += block
        }
        return result
    }

    // Date dividers are card boundaries, not fields of the previous nearest amount.
    // Inside a region with multiple amounts retain the existing conservative splitter.
    private fun splitServiceStream(blocks: List<TextBlock>): List<List<TextBlock>> {
        if (blocks.none(::isServiceDivider)) return splitSegments(blocks)
        val groups = mutableListOf<MutableList<TextBlock>>()
        var group = mutableListOf<TextBlock>()
        for (block in blocks) {
            if (isServiceDivider(block) && group.isNotEmpty()) {
                groups += group
                group = mutableListOf()
            }
            group += block
        }
        if (group.isNotEmpty()) groups += group
        return groups.filter { group -> group.any { amountOf(it.text) != null } }
            .flatMap { group -> splitSegments(group) }
    }

    private fun isDatedSingleAmountCard(blocks: List<TextBlock>): Boolean =
        blocks.count { amountOf(it.text) != null } == 1 &&
            blocks.any(::isServiceDivider)

    private fun isProvenServicePayment(blocks: List<TextBlock>): Boolean {
        if (!isDatedSingleAmountCard(blocks)) return false
        val amount = blocks.single { amountOf(it.text) != null }
        if (!isPlainCurrencyLine(amount.text) || !hasGeometry(amount)) return false
        if (carriesAny(blocks, NON_FINAL_MARKERS + listOf("零钱提现发起", "待接收"))) return false
        if (carriesAny(blocks, REFUND_PAGE_MARKERS + listOf("转账", "红包", "提现"))) return false
        // A clipped footer is okay only when the same dated card has the full
        // payment sentence and a usable merchant above its amount.
        return blocks.any { isPaymentMethodRow(it.text) && it.text.trim().startsWith("使用") } &&
            merchantOf(blocks, amount).isNotEmpty()
    }

    private fun isNoiseLine(line: String): Boolean {
        val text = line.trim()
        return NOISE_LINE_MARKERS.any(text::contains)
    }

    /**
     * Alipay bill-detail pages print the header amount without a currency sign
     * (e.g. `-71.60` or `5.70`), and may show an inline `已退款(¥35.30)>` badge
     * under a negative payment amount. Normalize the single header amount block
     * so it anchors the bill, and suppress the inline partial-refund badge when
     * a negative header amount is already present so it is not parsed as a
     * standalone refund.
     */
    private fun normalizeAlipayDetailContent(
        platform: String,
        blocks: List<TextBlock>,
    ): List<TextBlock> {
        if (platform != CaptureCandidate.PLATFORM_ALIPAY) return blocks
        if (blocks.none { it.text.contains("账单详情") }) return blocks
        val firstFieldIndex = blocks.indexOfFirst { block ->
            ALIPAY_DETAIL_FIELD_ANCHORS.any { block.text.contains(it) }
        }.let { if (it < 0) blocks.size else it }
        var normalizedHeaderNegative = false
        var headerNormalized = false
        val normalized = blocks.mapIndexed { index, block ->
            if (!headerNormalized && index < firstFieldIndex && amountOf(block.text) == null) {
                val match = BARE_DECIMAL_AMOUNT_REGEX.matchEntire(block.text)
                if (match != null) {
                    val sign = match.groupValues[1]
                    val number = match.groupValues[2]
                    if (centsOf(number) != null) {
                        headerNormalized = true
                        if (sign == "-") normalizedHeaderNegative = true
                        return@mapIndexed block.copy(text = "${sign}¥$number")
                    }
                }
            }
            if (block.text.trim().startsWith("-") && amountOf(block.text) != null && index < firstFieldIndex) {
                normalizedHeaderNegative = true
            }
            block
        }
        return if (normalizedHeaderNegative) {
            normalized.filterNot { EMBEDDED_PARTIAL_REFUND_BADGE_REGEX.containsMatchIn(it.text) }
        } else {
            normalized
        }
    }

    /**
     * Reconcile a single receipt's explicitly labelled gross, discount and net.
     * Never infer an arithmetic relation across cards or discard an unknown amount.
     * A matching unlabelled receipt header may repeat net; distinct extra money
     * preserves the original interpreter and its conflict checks.
     */
    /**
     * An explicit net field is settlement evidence, not merely another amount
     * anchor. Reconcile only one completed receipt with no unknown money fields.
     * Never infer a direction from a balance, and never collapse multiple receipts.
     */
    /** The original purchase on a refund receipt is context, not new money. */
    private fun reconcileRefundReceipt(blocks: List<TextBlock>): List<TextBlock> {
        val text = blocks.joinToString("\n") { it.text }
        if (!text.contains("退款详情") || carriesAny(blocks, PENDING_MARKERS + FAILED_MARKERS) ||
            detectPlatform(text) == CaptureCandidate.PLATFORM_UNKNOWN ||
            ORDER_ID_REGEX.findAll(text).map { it.groupValues[1] }.distinct().count() > 1) return blocks
        val fields = blocks.mapNotNull { b -> ReceiptAmountField.parse(b.text)?.let { b to it } }
        val original = fields.filter { it.second.role == ReceiptAmountRole.ORIGINAL_PAYMENT }.singleOrNull() ?: return blocks
        val refund = fields.filter { it.second.role == ReceiptAmountRole.REFUNDED }.singleOrNull() ?: return blocks
        if (fields.size != 2 || refund.second.cents > original.second.cents ||
            !hasGeometry(original.first) || !hasGeometry(refund.first) ||
            isDetachedFromAmount(original.first, refund.first)) return blocks
        val statuses = blocks.filter { b -> REFUND_COMPLETED_MARKERS.any(b.text::contains) && isCompletionMarker(b.text) }
        if (statuses.size != 1 || !isBoundStatus(statuses.single(), refund.first)) return blocks
        if (blocks.any { it != original.first && it != refund.first && amountOf(it.text) != null }) return blocks
        return blocks.filterNot { it == original.first }
    }

    private fun bindSplitAmountLabels(blocks: List<TextBlock>): List<TextBlock> {
        val result = mutableListOf<TextBlock>()
        var i = 0
        while (i < blocks.size) {
            val label = blocks[i]
            val amount = blocks.getOrNull(i + 1)
            if (ReceiptAmountField.labelRole(label.text) != null && amount != null &&
                hasGeometry(label) && hasGeometry(amount) && isAttachedToAmount(label, amount) &&
                !isDetachedFromAmount(label, amount) && isPlainCurrencyLine(amount.text) &&
                ReceiptAmountField.parse(label.text.trim().trimEnd('：', ':') + " " + amount.text.trim()) != null) {
                result += amount.copy(text = label.text.trim().trimEnd('：', ':') + " " + amount.text.trim())
                i += 2
            } else {
                result += label
                i++
            }
        }
        return result
    }

    private fun reconcileExplicitReceipt(blocks: List<TextBlock>): List<TextBlock> {
        val text = blocks.joinToString("\n") { it.text }
        if (detectPlatform(text) == CaptureCandidate.PLATFORM_UNKNOWN ||
            detectPageType(text, true) !in setOf(PAGE_SUCCESS, PAGE_DETAIL) ||
            carriesAny(blocks, REFUND_PAGE_MARKERS + FUTURE_DEBIT_MARKERS +
                NON_FINAL_MARKERS + listOf("转账", "红包", "提现")) ||
            ORDER_ID_REGEX.findAll(text).map { it.groupValues[1] }.distinct().count() > 1) return blocks
        val status = blocks.filter { isCompletionMarker(it.text) && COMPLETED_MARKERS.any(it.text::contains) }
        if (status.isEmpty()) return blocks
        val fields = blocks.mapNotNull { b -> ReceiptAmountField.parse(b.text)?.let { b to it } }
        if (fields.any { it.second.role in setOf(ReceiptAmountRole.ORIGINAL_PAYMENT, ReceiptAmountRole.REFUNDED) }) return blocks
        val netFields = fields.filter { it.second.role in setOf(ReceiptAmountRole.PAID, ReceiptAmountRole.RECEIVED) }
        val net = netFields.singleOrNull() ?: return blocks
        if (fields.size < 2) return blocks
        // A receipt heading is commonly bound to the gross row, with the
        // actual settled amount farther down the same contiguous breakdown.
        // Allow that relation only when every monetary role is explicit, the
        // arithmetic reconciles, and there is no other independent receipt.
        // Repeated status headings/fields on a single receipt are corroboration,
        // not extra receipts. Multiple status rows require a full arithmetic
        // breakdown and a unique net, rather than allowing a generic merge.
        if (status.size > 1) {
            val gross = fields.filter { it.second.role == ReceiptAmountRole.GROSS }.singleOrNull() ?: return blocks
            val discount = fields.filter { it.second.role == ReceiptAmountRole.DISCOUNT }.singleOrNull() ?: return blocks
            if (gross.second.cents - discount.second.cents != net.second.cents ||
                status.any { st -> fields.none { isBoundStatus(st, it.first) } }) return blocks
        }
        val anchor = if (status.any { isBoundStatus(it, net.first) }) net.first else {
            val gross = fields.filter { it.second.role == ReceiptAmountRole.GROSS }.singleOrNull() ?: return blocks
            val discount = fields.filter { it.second.role == ReceiptAmountRole.DISCOUNT }.singleOrNull() ?: return blocks
            if (gross.second.cents - discount.second.cents != net.second.cents ||
                status.none { isBoundStatus(it, gross.first) } ||
                fields.any { !hasGeometry(it.first) || isDetachedFromAmount(it.first, gross.first) }) return blocks
            gross.first
        }
        val outgoing = net.second.role == ReceiptAmountRole.PAID
        val statusText = status.joinToString("\n") { it.text }
        if (outgoing && listOf("收款成功", "已收款", "已到账", "已存入零钱").any(statusText::contains)) return blocks
        if (!outgoing && listOf("支付成功", "付款成功", "支付完成", "扣款成功").any(statusText::contains)) return blocks
        val gross = fields.filter { it.second.role == ReceiptAmountRole.GROSS }
        val discounts = fields.filter { it.second.role == ReceiptAmountRole.DISCOUNT }
        if (gross.size > 1 || discounts.size > 1) return blocks
        val amount = net.second.cents
        if (gross.singleOrNull()?.second?.cents?.let { it < amount } == true) return blocks
        if (gross.size == 1 && discounts.size == 1 &&
            gross.single().second.cents - discounts.single().second.cents != amount) return blocks
        val consumed = fields.map { it.first }.toSet()
        val others = blocks.filterNot { it in consumed }.filter { amountOf(it.text) != null }
        if (others.size > 1 || others.any { amountOf(it.text) != amount ||
                !isAttachedToAmount(it, net.first) || isDetachedFromAmount(it, net.first) ||
                !isPlainCurrencyLine(it.text) || (outgoing && it.text.trim().startsWith("+")) ||
                (!outgoing && it.text.trim().startsWith("-")) }) return blocks
        if (blocks.filterNot { it in consumed || it in others }.any {
                Regex("""[¥￥]\s*\d|\d\s*元""").containsMatchIn(it.text)
            }) return blocks
        // Preserve all non-money identity, status and time rows. Only explicitly
        // labelled ancillary values and an equal header are removed.
        val sign = if (outgoing) "-" else "+"
        val canonical = "$sign¥${amount / 100}.${(amount % 100).toString().padStart(2, '0')}"
        return blocks.filterNot { (it in consumed && it != anchor) || it in others }
            .map { if (it == anchor) it.copy(text = canonical) else it }
    }

    private fun reconcileReceiptBreakdown(blocks: List<TextBlock>): List<TextBlock> {
        val text = blocks.joinToString("\n") { it.text }
        if (detectPlatform(text) == CaptureCandidate.PLATFORM_UNKNOWN ||
            detectPageType(text, true) !in setOf(PAGE_SUCCESS, PAGE_DETAIL) ||
            carriesAny(blocks, REFUND_PAGE_MARKERS + FUTURE_DEBIT_MARKERS +
                NON_FINAL_MARKERS + listOf("转账", "红包", "提现"))) return blocks
        val completed = blocks.filter { isCompletionMarker(it.text) && COMPLETED_MARKERS.any(it.text::contains) }
        if (completed.size != 1) return blocks
        val fields = blocks.mapNotNull { block ->
            val field = ReceiptAmountField.parse(block.text) ?: return@mapNotNull null
            block to field
        }
        val gross = fields.filter { it.second.role == ReceiptAmountRole.GROSS }.singleOrNull() ?: return blocks
        val discount = fields.filter { it.second.role == ReceiptAmountRole.DISCOUNT }.singleOrNull() ?: return blocks
        val net = fields.filter { it.second.role == ReceiptAmountRole.PAID }.singleOrNull() ?: return blocks
        if (gross.second.cents - discount.second.cents != net.second.cents ||
            !isBoundStatus(completed.single(), net.first)) return blocks
        val labelled = setOf(gross.first, discount.first, net.first)
        val other = blocks.filterNot { it in labelled }.filter { amountOf(it.text) != null }
        if (other.size > 1 || other.any { amountOf(it.text) != net.second.cents || !isPlainCurrencyLine(it.text) ||
                !isAttachedToAmount(it, net.first) || isDetachedFromAmount(it, net.first) }) return blocks
        // Raw currency-shaped tokens that were not recognized as amount fields
        // are also evidence; do not accidentally hide a second transaction.
        if (blocks.filterNot { it in labelled || it in other }.any {
                Regex("""[¥￥]\s*\d|\d\s*元""").containsMatchIn(it.text)
            }) return blocks
        val cents = net.second.cents
        val normalized = "-¥${cents / 100}.${(cents % 100).toString().padStart(2, '0')}"
        return blocks.filterNot { it == gross.first || it == discount.first || it in other }
            .map { if (it == net.first) it.copy(text = normalized) else it }
    }

    /**
     * Each amount-bearing line anchors one transaction. Every other line joins
     * the vertically nearest anchor, so the merchant header above the *next*
     * amount is not appended to the previous card.
     *
     * OCR boxes are optional, and a missing box must never delete money. Only a
     * line with real geometry may be placed by distance, and only against an
     * anchor that also has one: an all-zero placeholder box would make every
     * line equidistant, and a zero-height box is not a row. An amount line
     * anchors its own card whether or not it has a box — dropping the unboxed
     * ones used to delete a whole transaction from a page that happened to have
     * a boxed amount too.
     *
     * Unboxed text keeps its OCR reading order, but it may only join a card that
     * is itself unboxed: geometry is the only proof that a word belongs to a
     * positioned card, so an unboxed 支付成功 must never rewrite the status of a
     * boxed card. Unboxed lines that follow no unboxed amount stay unplaced,
     * exactly as before.
     *
     * A page with no box at all stays one page-level card: nothing can be
     * attributed, so the amount is not unambiguous and the policy refuses to
     * auto book it. The same holds when the only amount on the page has no box:
     * one amount cannot be confused with another, and its status words belong to
     * it. Several unboxed amounts are split one card each, so none disappears,
     * and they carry no status evidence at all.
     */
    private fun splitSegments(blocks: List<TextBlock>): List<List<TextBlock>> {
        val anchors = blocks.filter { amountOf(it.text) != null }
        // Nothing to split, or no position anywhere: one page-level card.
        if (anchors.isEmpty() || blocks.none { hasGeometry(it) }) return listOf(blocks)
        val boxedAnchors = anchors.indices.filter { hasGeometry(anchors[it]) }
        // One amount and no boxed amount of its own: the page still describes
        // exactly that one transaction, so its status words belong to it.
        if (boxedAnchors.isEmpty() && anchors.size == 1) return listOf(blocks)
        val segments = anchors.map { mutableListOf<TextBlock>() }
        var anchorIndex = 0
        // Index of the last card opened by an amount line without a box, or -1.
        var unboxedCard = -1
        blocks.forEach { block ->
            when {
                // Every amount keeps its own card, boxed or not.
                amountOf(block.text) != null -> {
                    unboxedCard = if (hasGeometry(block)) -1 else anchorIndex
                    segments[anchorIndex] += block
                    anchorIndex += 1
                }
                // Missing geometry is not a position: the line keeps its OCR
                // reading order inside the unboxed card it follows.
                !hasGeometry(block) -> {
                    if (unboxedCard >= 0) segments[unboxedCard] += block
                }
                // A boxed line needs a boxed amount to be measured against;
                // without one there is no row it could be proven to belong to.
                boxedAnchors.isEmpty() -> Unit
                else -> {
                    var best = boxedAnchors.first()
                    var bestDistance = Long.MAX_VALUE
                    boxedAnchors.forEach { index ->
                        val distance = abs((block.top - anchors[index].top).toLong())
                        if (distance <= bestDistance) {
                            bestDistance = distance
                            best = index
                        }
                    }
                    // In WeChat Pay chat streams, a standalone time divider ("22:09") sits
                    // below card i's footer ("账单详情 >") and above card i+1's header.
                    // If there is a card i+1 below, assign it to i+1; if there is NO card i+1
                    // (e.g. a clipped peeked card at the bottom whose amount was cut off),
                    // drop trailing blocks below the footer + time divider / new card start
                    // so they never pollute card i above.
                    val bestPos = boxedAnchors.indexOf(best)
                    val nextAnchorIdx = boxedAnchors.getOrNull(bestPos + 1)
                    val footerBelowBest = blocks.firstOrNull { candidate ->
                        hasGeometry(candidate) &&
                            candidate.top >= anchors[best].top &&
                            candidate.top < block.top &&
                            BILL_ROW_FOOTERS.any(candidate.text::contains)
                    }
                    if (isTimeOrDateLine(block.text.trim()) && boxedAnchors.size >= 2) {
                        if (nextAnchorIdx != null &&
                            block.top > anchors[best].top &&
                            block.top < anchors[nextAnchorIdx].top &&
                            footerBelowBest != null
                        ) {
                            best = nextAnchorIdx
                        }
                    } else if (nextAnchorIdx == null && footerBelowBest != null && block.top > footerBelowBest.top) {
                        val hasTrailingDivider = blocks.any { candidate ->
                            hasGeometry(candidate) &&
                                candidate.top > footerBelowBest.top &&
                                candidate.top <= block.top &&
                                (isTimeOrDateLine(candidate.text.trim()) || candidate.text.contains("提现"))
                        }
                        if (hasTrailingDivider) {
                            return@forEach
                        }
                    }
                    if (nextAnchorIdx == null && footerBelowBest != null &&
                        block.top > footerBelowBest.top &&
                        isTimeOrDateLine(block.text.trim())
                    ) {
                        return@forEach
                    }
                    segments[best] += block
                }
            }
        }
        return segments
    }

    /** One transaction card: its own amount anchor plus the text around it. */
    private data class Card(val index: Int, val blocks: List<TextBlock>)

    private fun carriesAny(blocks: List<TextBlock>, markers: List<String>): Boolean =
        blocks.any { block -> markers.any { block.text.contains(it) } }

    /**
     * Rows of a settled bill list, by card index.
     *
     * A list is several amount cards on one page, each printing a bare amount
     * plus its own `账单详情 >` footer or payment-method sentence. A detail page
     * prints labelled sub-totals (订单金额 / 商品金额 / 实付金额) instead, so a
     * labelled amount disqualifies the whole page: those cards are parts of one
     * transaction, not separate rows.
     *
     * A single-amount page is a detail page and is never upgraded here: without
     * a visible 支付成功 it still has to ask.
     */
    private fun settledBillRowCards(cards: List<Card>): Set<Int> {
        if (cards.size < 2) return emptySet()
        val amounts = cards.flatMap { card -> card.blocks.filter { amountOf(it.text) != null } }
        if (amounts.isEmpty()) return emptySet()
        if (amounts.any { block -> !isPlainCurrencyLine(block.text) }) return emptySet()
        return cards
            .filter { card -> isSettledBillRow(card.blocks) }
            .map { card -> card.index }
            .toSet()
    }

    private fun isSettledBillRow(blocks: List<TextBlock>): Boolean {
        val amount = blocks.singleOrNull { amountOf(it.text) != null } ?: return false
        // 待收款 / 已取消 / 支付失败 / 待付款 all mean the money has not settled.
        // The word is read anywhere in the card, bound to the amount or not.
        if (carriesAny(blocks, NON_FINAL_MARKERS)) return false
        val footer = blocks.any { block ->
            BILL_ROW_FOOTERS.any(block.text::contains) &&
                hasGeometry(block) && hasGeometry(amount) && block.top >= amount.top
        }
        if (footer) return true
        return blocks.any { block -> isPaymentMethodRow(block.text) }
    }

    /** A bare `¥8.00` / `-¥8.00` / `8.00元` line, the shape a list row prints. */
    private fun isPlainCurrencyLine(line: String): Boolean {
        val text = line.trim()
        return CURRENCY_LINE_REGEX.find(text) != null || YUAN_LINE_REGEX.matchEntire(text) != null
    }

    /**
     * A refund page repeats the same money twice: once as the header amount and
     * once as the labelled `退款金额` row. Those are one refund, so the header
     * card's status text is folded into the labelled card and its duplicate
     * amount line dropped. Refunds with different amounts stay separate cards.
     */
    private fun mergeRepeatedRefundCards(segments: List<List<TextBlock>>): List<Card> {
        val labelled = segments.indices.filter { index ->
            segments[index].any { block -> block.text.contains(REFUND_AMOUNT_LABEL) }
        }
        if (labelled.isEmpty()) return segments.mapIndexed { index, blocks -> Card(index, blocks) }

        val merged = segments.map { it.toMutableList() }
        val dropped = mutableSetOf<Int>()
        segments.forEachIndexed { index, segment ->
            if (index in labelled) return@forEachIndexed
            if (!carriesAny(segment, REFUND_PAGE_MARKERS)) return@forEachIndexed
            val amount = segment.firstNotNullOfOrNull { amountOf(it.text) } ?: return@forEachIndexed
            val target = labelled.firstOrNull { other ->
                segments[other].firstNotNullOfOrNull { amountOf(it.text) } == amount
            } ?: return@forEachIndexed
            merged[target] += segment.filterNot { amountOf(it.text) != null }
            dropped += index
        }
        if (dropped.isEmpty()) return segments.mapIndexed { index, blocks -> Card(index, blocks) }
        return segments.indices.filterNot { it in dropped }.map { Card(it, merged[it]) }
    }

    /**
     * Generic `订单金额` cards that only repeat the expected debit of a future-debit
     * card. A card that confirms its own payment, or sits next to no labelled
     * expected debit, is a real transaction and stays.
     */
    private fun duplicateOrderTotals(cards: List<Card>, deductionCard: Map<Int, Boolean>): Set<Int> {
        val deductionIndices = cards.map { it.index }.filter { deductionCard[it] == true }
        val deductionAmounts = deductionIndices.mapNotNull { index ->
            cards.first { it.index == index }.blocks.firstNotNullOfOrNull { amountOf(it.text) }
        }.toSet()
        val duplicates = mutableSetOf<Int>()
        cards.forEach { card ->
            if (card.blocks.none { it.text.contains(ORDER_TOTAL_LABEL) }) return@forEach
            if (carriesAny(card.blocks, COMPLETED_MARKERS)) return@forEach
            val ownFutureDebit = carriesAny(card.blocks, FUTURE_DEBIT_MARKERS)
            val amount = card.blocks.firstNotNullOfOrNull { amountOf(it.text) }
            val nextToExpectedDebit = deductionIndices.any { it == card.index - 1 || it == card.index + 1 }
            if (ownFutureDebit || nextToExpectedDebit || (amount != null && amount in deductionAmounts)) {
                duplicates += card.index
            }
        }
        return duplicates
    }

    private fun buildDraft(
        index: Int,
        segment: List<TextBlock>,
        platform: String,
        pageType: String,
        capturedAtMs: Long,
        timeZone: TimeZone,
        pageLeft: Int,
        pageRight: Int,
    ): TransactionDraft? {
        val amountBlock = segment.firstOrNull { amountOf(it.text) != null } ?: return null
        val segmentText = segment.joinToString("\n") { it.text }
        val amount = amountOf(amountBlock.text)
        val amountUnambiguous = segment.count { amountOf(it.text) != null } == 1
        // A result/detail receipt with a named counterparty or signed amount is
        // not a chat bubble. Explicit payer/payee and sign must win over the
        // chat-only fallback for bare 已收款.
        val receiptDirection = segmentText.contains("转账给") ||
            segmentText.contains("转入自") || segmentText.contains("收到转账") ||
            segmentText.contains("付款给") || segmentText.contains("收款方") ||
            ORDER_ID_REGEX.containsMatchIn(segmentText)
        val bubble = if (receiptDirection) null else transferBubbleOf(segmentText)
        val side = if (bubble == null) null else bubbleSideOf(amountBlock, pageLeft, pageRight)
        val direction = if (bubble == null) {
            directionOf(segmentText, amountBlock.text, pageType)
        } else {
            // The state word and the bubble's own position are independent
            // evidence. Left 已被接收 = INCOME, Right 已被接收 = EXPENSE.
            bubbleDirectionOf(segmentText, bubble.direction, side)
        }
        // A transfer bubble is itself explicit evidence of a transfer. A nearby
        // red-packet greeting/claim without its own amount cannot retype it.
        val kind = if (bubble != null && segmentText.contains("转账"))
            CaptureCandidate.KIND_TRANSFER else kindOf(segmentText, direction)
        val coherentReceipt = bubble == null && supportedReceiptStructure(segment, amountBlock)
        val completion = if (bubble != null) {
            bubble.completionStatus to bubble.completionExplicit
        } else {
            val nearby = completionOf(segment)
            if (nearby.first == CaptureCandidate.COMPLETION_UNKNOWN && coherentReceipt)
                CaptureCandidate.COMPLETION_COMPLETED to true else nearby
        }
        val merchant = merchantOf(segment, amountBlock)
        val account = accountOf(segment)
        val orderId = ORDER_ID_REGEX.find(segmentText)?.groupValues?.get(1)
        val eventTime = eventTimeOf(segmentText, capturedAtMs, timeZone)
        val supported = platform != CaptureCandidate.PLATFORM_UNKNOWN &&
            pageType in setOf(PAGE_SUCCESS, PAGE_DETAIL)
        // A waiting bubble whose own word proves no direction must not claim one
        // in its reason either: the card has to say the direction is still open.
        val directionUnproven = bubble != null && bubble.direction == null &&
            direction == CaptureCandidate.DIRECTION_UNKNOWN
        return TransactionDraft(
            index = index,
            amountCents = amount,
            amountUnambiguous = amountUnambiguous,
            direction = direction,
            directionExplicit = direction != CaptureCandidate.DIRECTION_UNKNOWN,
            kind = kind,
            completionStatus = completion.first,
            completionExplicit = completion.second,
            merchantCandidates = merchant,
            account = account,
            orderId = orderId,
            eventTimeMs = eventTime,
            pageIdentity = "${platform.lowercase(Locale.ROOT)}:$pageType:${amount ?: 0}:${noiseKey(merchant.firstOrNull())}",
            supportedPaymentPage = supported,
            receiptEvidence = ReceiptEvidence(
                boundCompletedStatus = completion.first == CaptureCandidate.COMPLETION_COMPLETED &&
                    segment.any { block -> isCompletionMarker(block.text) &&
                        (isBoundStatus(block, amountBlock) || coherentReceipt) && COMPLETED_MARKERS.any(block.text::contains) },
                explicitTransactionTime = eventTime != null && segment.any { block ->
                    listOf("交易时间", "支付时间", "付款时间", "扣款时间", "收款时间", "缴费完成时间").any(block.text::startsWith)
                },
                structuredPaymentAccount = !account.isNullOrBlank() && segment.any { block ->
                    listOf("付款方式", "支付方式", "扣款方式", "扣款账户", "Payment method").any(block.text::startsWith) ||
                        isPaymentMethodRow(block.text)
                },
            ),
            reason = when {
                !supported -> "page not recognised as a payment result"
                directionUnproven -> "waiting transfer; direction needs a user pick"
                else -> "supported payment page"
            },
        )
    }

    /**
     * Does this amount region prove it is a transaction record at all?
     *
     * This is the ZXY-21 gate: a product page, a price tier or a checkout total
     * carries money but no transaction state, and must not become a candidate.
     *
     * The card (not the page) is the semantic region: both the amount and the
     * evidence come from the same card, so a `¥` printed in a banner cannot
     * pick up an unrelated status word. Accepted evidence:
     *  - any explicit status word read on the card. Completed states book;
     *    pending / created / cancelled / failed states keep the pre-existing
     *    WAIT_FOR_EVIDENCE route (waiting correlation), not a confirmation tap;
     *  - an order / transaction reference on the card;
     *  - a settled bill-list row, whose completion is inferred from the list
     *    structure itself (per-row 账单详情 footer or payment sentence);
     *  - a chat transfer bubble, where 待接收 is an explicit state even though
     *    it is not a COMPLETED marker. That flow is a direction pick /
     *    waiting-correlation feature, not a detail receipt.
     */
    private fun hasTransactionEvidence(
        draft: TransactionDraft,
        blocks: List<TextBlock>,
    ): Boolean {
        if (draft.completionStatus != CaptureCandidate.COMPLETION_UNKNOWN) return true
        if (!draft.orderId.isNullOrBlank()) return true
        if (draft.settledBillRow || draft.completionInferredFromList) return true
        return transferBubbleOf(blocks.joinToString("\n") { it.text }) != null
    }

    private fun supportedReceiptStructure(segment: List<TextBlock>, amount: TextBlock): Boolean {
        if (!ReceiptAmountField.isSettled(ReceiptAmountField.parse(amount.text)?.role)) return false
        if (segment.count { amountOf(it.text) != null } != 1) return false
        if (carriesAny(segment, NON_FINAL_MARKERS + listOf("退款", "转账", "提现"))) return false
        val status = segment.filter { isCompletionMarker(it.text) && COMPLETED_MARKERS.any(it.text::contains) }
        if (status.size != 1 || !hasGeometry(amount) || !hasGeometry(status.single()) ||
            isDetachedFromAmount(status.single(), amount)) return false
        val hasCounterparty = segment.any {
            Regex("^(?:商户(?:名称|全称)?|收款(?:单位|商户|方)|缴费单位)(?:\\s*[:：]\\s*|\\s+).+").matches(it.text.trim())
        }
        val hasAccount = accountOf(segment) != null
        val hasTime = segment.any { Regex("^(?:交易|支付|付款|扣款|缴费完成)时间\\s*[:：]?\\s*\\d").containsMatchIn(it.text.trim()) }
        val orders = ORDER_ID_REGEX.findAll(segment.joinToString("\n") { it.text })
            .map { it.groupValues[1] }.distinct().toList()
        // An explicit order reference plus payee and account identifies the
        // same single receipt even if the paid label occupies a separate OCR row.
        // Bound the fallback to a short contiguous receipt, not a distant page header.
        val verticalSpan = kotlin.math.abs(status.single().top.toLong() - amount.top.toLong())
        val rowHeight = maxOf(status.single().bottom - status.single().top, amount.bottom - amount.top)
        val orderBacked = orders.size == 1 && verticalSpan <= maxOf(160L, rowHeight * 7L)
        return hasCounterparty && hasAccount && (hasTime || orderBacked)
    }

    private fun directionOf(text: String, amountLine: String, pageType: String): String {
        if (text.contains("转账给") || text.contains("付款给")) return CaptureCandidate.DIRECTION_EXPENSE
        if (text.contains("收到转账") || text.contains("转入自")) return CaptureCandidate.DIRECTION_INCOME
        if (text.contains("退款") || text.contains("已退还") || text.contains("已退回")) {
            return CaptureCandidate.DIRECTION_INCOME
        }
        if (amountLine.contains("-") || text.contains("支出") || text.contains("付款给") ||
            text.contains("收款方") || text.contains("商户全称")
        ) {
            return CaptureCandidate.DIRECTION_EXPENSE
        }
        if (listOf("收款商户", "收款单位", "缴费单位").any(text::contains) ||
            ReceiptAmountField.parse(amountLine)?.role == ReceiptAmountRole.PAID ||
            text.contains("缴费成功")) return CaptureCandidate.DIRECTION_EXPENSE
        // 「对方已收款」的主语是对方，不是我：这是付款方看到的结果页，钱已经从我这里
        // 付出去，必须记支出。裸的「收款」只能说明页面在讲一笔收款，只有对方做主语时
        // 才反过来说明了我的方向；先判这一组，否则每一张支付成功页都会被记成收入。
        if (COUNTERPARTY_RECEIVED_MARKERS.any(text::contains)) {
            return CaptureCandidate.DIRECTION_EXPENSE
        }
        // "支付宝" / "微信支付" contain 支付 but say nothing about direction.
        val cleaned = text.replace("支付宝", "").replace("微信支付", "")
        if (amountLine.contains("+") || cleaned.contains("收款") ||
            cleaned.contains("已存入零钱") || cleaned.contains("收入")
        ) {
            return CaptureCandidate.DIRECTION_INCOME
        }
        return when {
            cleaned.contains("支付") || text.contains("转账给") || text.contains("付款") ||
                text.contains("自动扣款成功") || text.contains("Payment successful") ||
                text.contains("Payment method") || text.contains("Trading partner") ||
                pageType == PAGE_CHECKOUT -> CaptureCandidate.DIRECTION_EXPENSE
            else -> CaptureCandidate.DIRECTION_UNKNOWN
        }
    }

    private fun kindOf(text: String, direction: String): String = when {
        text.contains("退款") || text.contains("已退还") || text.contains("已退回") ->
            CaptureCandidate.KIND_REFUND
        text.contains("红包") -> CaptureCandidate.KIND_RED_PACKET
        text.contains("提现") -> CaptureCandidate.KIND_WITHDRAWAL
        text.contains("转账") -> CaptureCandidate.KIND_TRANSFER
        text.contains("花呗") || text.contains("Huabei") ||
            text.contains("自动扣款") || text.contains("先用后付") ->
            CaptureCandidate.KIND_AUTO_PAY
        direction == CaptureCandidate.DIRECTION_UNKNOWN -> CaptureCandidate.KIND_PAYMENT
        else -> CaptureCandidate.KIND_PAYMENT
    }

    /**
     * A WeChat chat transfer bubble: amount + state + 转账.
     *
     * [direction] is the text-only fallback when a bubble's side cannot be read.
     * 已被接收 / 已接收 and 已收款 establish settlement, but readable geometry
     * also participates in direction selection (see bubbleDirectionOf).
     * 待接收 does not establish settlement or a text-only direction; without
     * readable geometry its direction stays UNKNOWN and requires a user pick.
     */
    private data class TransferBubble(
        val direction: String?,
        val completionStatus: String,
        val completionExplicit: Boolean,
    )

    private fun transferBubbleOf(text: String): TransferBubble? {
        if (!text.contains("转账")) return null
        return when {
            // The counterparty accepted: the money has left this account and the
            // transfer is final. This is the sender-side completion, not a wait.
            text.contains("已被接收") || text.contains("已接收") -> TransferBubble(
                direction = CaptureCandidate.DIRECTION_EXPENSE,
                completionStatus = CaptureCandidate.COMPLETION_COMPLETED,
                completionExplicit = true,
            )
            // 待接收 appears on both sides of the chat, so it cannot prove a
            // direction. Keep the unfinished meaning only; the bubble's side or
            // the user decides who paid whom.
            text.contains("待接收") -> TransferBubble(
                direction = null,
                completionStatus = CaptureCandidate.COMPLETION_UNKNOWN,
                completionExplicit = false,
            )
            text.contains("已收款") -> TransferBubble(
                direction = CaptureCandidate.DIRECTION_INCOME,
                completionStatus = CaptureCandidate.COMPLETION_COMPLETED,
                completionExplicit = true,
            )
            else -> null
        }
    }

    /**
     * Direction for a chat transfer bubble.
     *
     * With readable geometry, apply the state-specific left/right mapping.
     * Without a readable side, use the settled state's text-only fallback.
     * 待接收 has no text-only direction and therefore stays UNKNOWN without geometry.
     */
    private fun bubbleDirectionOf(
        text: String,
        textDirection: String?,
        side: String?,
    ): String {
        return when (side) {
            "LEFT" -> when {
                text.contains("已被接收") || text.contains("已接收") || text.contains("待接收") ->
                    CaptureCandidate.DIRECTION_INCOME
                text.contains("已收款") -> CaptureCandidate.DIRECTION_EXPENSE
                else -> CaptureCandidate.DIRECTION_UNKNOWN
            }
            "RIGHT" -> when {
                text.contains("已被接收") || text.contains("已接收") || text.contains("待接收") ->
                    CaptureCandidate.DIRECTION_EXPENSE
                text.contains("已收款") -> CaptureCandidate.DIRECTION_INCOME
                else -> CaptureCandidate.DIRECTION_UNKNOWN
            }
            else -> textDirection ?: CaptureCandidate.DIRECTION_UNKNOWN
        }
    }

    private fun isTransferBubbleText(text: String): Boolean =
        text.contains("转账") && TRANSFER_BUBBLE_STATES.any(text::contains)

    /**
     * Which side of the page a chat bubble is drawn on ("LEFT" or "RIGHT").
     */
    private fun bubbleSideOf(amount: TextBlock, pageLeft: Int, pageRight: Int): String? {
        if (!hasGeometry(amount)) return null
        val span = pageRight - pageLeft
        if (span < MIN_BUBBLE_SPAN) return null
        val center = (amount.left + amount.right) / 2
        val ratio = (center - pageLeft).toFloat() / span
        return when {
            ratio <= 0.40f -> "LEFT"
            ratio >= 0.60f -> "RIGHT"
            else -> null
        }
    }

    /**
     * Status evidence is read for this card only, and a bare cancellation is the
     * weakest signal on a page: apps print 已取消 for unrelated cards, and OCR may
     * return no boxes at all. A cancellation therefore only wins when it is
     * attached to this card's amount and nothing confirmed the transaction —
     * a completed confirmation of the same transaction always beats a stray
     * 已取消.
     */
    private fun completionOf(segment: List<TextBlock>): Pair<String, Boolean> {
        val amount = segment.firstOrNull { amountOf(it.text) != null }
        val statusBlocks = segment
            .filter { block -> isCompletionMarker(block.text) }
            .filterNot { block -> isNonPaymentCallCancellation(block.text) }
            .filter { block -> isBoundStatus(block, amount) }
        val confirmedText = statusBlocks
            .filterNot { block -> isBareCancellation(block.text) }
            .joinToString("\n") { it.text }
        return when {
            FAILED_MARKERS.any(confirmedText::contains) -> CaptureCandidate.COMPLETION_FAILED to true
            PENDING_MARKERS.any(confirmedText::contains) -> CaptureCandidate.COMPLETION_PENDING to true
            listOf("扣款成功", "自动扣款成功").any(confirmedText::contains) ->
                CaptureCandidate.COMPLETION_COMPLETED to true
            CREATED_MARKERS.any(confirmedText::contains) -> CaptureCandidate.COMPLETION_CREATED to true
            // Checked before CANCELLED: "退款已原路退回" means the refund landed.
            REFUND_COMPLETED_MARKERS.any(confirmedText::contains) ->
                CaptureCandidate.COMPLETION_COMPLETED to true
            COMPLETED_MARKERS.any(confirmedText::contains) -> CaptureCandidate.COMPLETION_COMPLETED to true
            statusBlocks.any { block ->
                isBareCancellation(block.text) && isAttachedToAmount(block, amount)
            } -> CaptureCandidate.COMPLETION_CANCELLED to true
            else -> CaptureCandidate.COMPLETION_UNKNOWN to false
        }
    }

    private fun isBoundStatus(block: TextBlock, amount: TextBlock?): Boolean =
        !isDetachedFromAmount(block, amount) &&
            (amount == null || !hasGeometry(block) || !hasGeometry(amount) || isAttachedToAmount(block, amount))

    /** A complete status-and-money OCR row, not an arbitrary mention of a status. */
    private val inlineStatusAmount = Regex(
        "^(?:" + (COMPLETED_MARKERS + REFUND_COMPLETED_MARKERS + PENDING_MARKERS +
            CREATED_MARKERS + CANCELLED_MARKERS + FAILED_MARKERS).distinct().joinToString("|", transform = Regex::escape) +
            """)\s*[:：]?\s*[-+]?\s*(?:[¥￥]\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?\s*元?|[0-9][0-9,]*(?:\.[0-9]{1,2})?\s*元)$"""
    )

    private fun isCompletionMarker(text: String): Boolean {
        val value = text.trim()
        val markers = COMPLETED_MARKERS + REFUND_COMPLETED_MARKERS + PENDING_MARKERS +
            CREATED_MARKERS + CANCELLED_MARKERS + FAILED_MARKERS
        if (inlineStatusAmount.matches(value) && amountOf(value) != null) return true
        // `交易处理中` / `支付状态 处理中` print the same state word as `处理中`.
        // The prefix carries no extra meaning; dropping it here keeps a pending
        // transaction recognisable without loosening any other status word.
        val statusValue = value.replace(Regex("^(?:交易|支付|缴费|到账)(?:状态)?\\s*[:：]?\\s*"), "")
        if (statusValue != value && statusValue in markers) return true
        // OCR may merge the result and the counterparty's receipt into one row:
        // `交易状态 支付成功，对方已收款`. The success word is still this card's
        // own status, not a question or a help sentence.
        if (COUNTERPARTY_RECEIVED_MARKERS.any(value::contains) &&
            listOf("支付成功", "付款成功", "交易成功", "转账成功").any(value::contains) &&
            listOf("？", "?", "未收到", "未到账", "未成功", "失败").none(value::contains)
        ) return true
        if (Regex("^[\\p{L}]{1,16}(?:自动扣款|免密支付扣款|缴费)成功$").matches(value) &&
            listOf("预计", "等待", "如", "若", "点击", "查看", "模拟", "未").none(value::contains)) return true
        return markers.any { marker ->
            value == marker || value == "对方$marker" ||
                value == "状态 $marker" || value == "状态：$marker" || value == "状态:$marker" ||
                value == "当前状态 $marker" || value == "当前状态：$marker" || value == "当前状态:$marker" ||
                (amountOf(value) != null && value.endsWith(" $marker"))
        }
    }

    private fun isNonPaymentCallCancellation(text: String): Boolean =
        text.contains("已取消") && listOf("通话", "语音", "视频", "电话", "呼叫").any(text::contains)

    /** A cancellation with no stronger status word in the same line. */
    private fun isBareCancellation(text: String): Boolean {
        if (CANCELLED_MARKERS.none(text::contains)) return false
        val stronger = COMPLETED_MARKERS + REFUND_COMPLETED_MARKERS + PENDING_MARKERS +
            CREATED_MARKERS + FAILED_MARKERS
        return stronger.none(text::contains)
    }

    /**
     * A box with a real vertical span. OCR may return no box at all, and the
     * zeroed placeholder must never be read as "same row" or "same card";
     * width alone is not required because the card split is vertical.
     */
    private fun hasGeometry(block: TextBlock): Boolean =
        block.hasBounds && block.bottom > block.top

    private fun horizontalGap(a: TextBlock, b: TextBlock): Int = when {
        a.right < b.left -> b.left - a.right
        b.right < a.left -> a.left - b.right
        else -> 0
    }

    /** A status line that real geometry places far away from the amount. */
    private fun isDetachedFromAmount(block: TextBlock, amount: TextBlock?): Boolean {
        if (amount == null) return false
        if (!hasGeometry(block) || !hasGeometry(amount)) return false
        return horizontalGap(block, amount) > statusHorizontalGapLimit(block, amount)
    }

    /**
     * Same card, or a real overlapping/nearby box. Without OCR boxes there is
     * no evidence at all: unknown geometry must never be read as "attached",
     * or a bare 已取消 would cancel whichever amount it happens to follow.
     */
    private fun isAttachedToAmount(block: TextBlock, amount: TextBlock?): Boolean {
        if (amount == null) return false
        if (!hasGeometry(block) || !hasGeometry(amount)) return false
        val verticalOverlap = block.bottom >= amount.top && amount.bottom >= block.top
        if (verticalOverlap) return true
        val verticalGap = when {
            block.bottom < amount.top -> amount.top - block.bottom
            amount.bottom < block.top -> block.top - amount.bottom
            else -> 0
        }
        return verticalGap <= statusHorizontalGapLimit(block, amount)
    }

    private fun statusHorizontalGapLimit(a: TextBlock, b: TextBlock): Int =
        max(MIN_STATUS_HORIZONTAL_GAP, max(a.bottom - a.top, b.bottom - b.top) * 4)

    private fun merchantOf(segment: List<TextBlock>, amountBlock: TextBlock): List<String> {
        val labels = listOf("收款商户", "收款单位", "缴费单位", "商户全称", "商户名称", "收款方", "付款给", "转账给", "对方", "收款人")
        segment.forEachIndexed { index, block ->
            // The generic label must have an explicit delimiter: a merchant
            // whose actual name starts with 商户 is not a field label.
            Regex("^商户(?:\\s*[:：]\\s*|\\s+)(.+)$").matchEntire(block.text.trim())
                ?.groupValues?.get(1)?.let { merchantName(it, allowDigit = true) }
                ?.let { return listOf(it) }
            labels.forEach { label ->
                if (block.text.startsWith(label) || block.text.contains("$label：") ||
                    block.text.contains("$label:")
                ) {
                    val inline = block.text.substringAfter(label).trimStart('：', ':', ' ')
                    merchantName(inline, allowDigit = true)?.let { return listOf(it) }
                    merchantName(segment.getOrNull(index + 1)?.text, allowDigit = true)?.let {
                        return listOf(it)
                    }
                    if (block.text.trim() == label) {
                        merchantName(segment.getOrNull(index - 1)?.text, allowDigit = true)?.let {
                            return listOf(it)
                        }
                    }
                }
                // "转账给 张三" on one line
                if (block.text.contains("$label ") && block != amountBlock) {
                    val inline = block.text.substringAfter("$label ").trim()
                    merchantName(inline, allowDigit = true)?.let { return listOf(it) }
                }
            }
        }
        // A chat transfer bubble has no merchant: its rows are the amount, the
        // counterparty's action and the word 转账, and chat text above it must
        // never be read as a shop name.
        if (transferBubbleOf(segment.joinToString("\n") { it.text }) != null) return emptyList()
        // Fall back to the rows above the amount. A bill-list card prints the
        // shop two to seven rows above it (icon row, payment method, timestamp),
        // so giving up after one rejected row is exactly what left real shops
        // unread. Walk at most [MERCHANT_LOOKUP_LINES] rows, nearest first, and
        // skip the chrome that can never be a shop name.
        val amountIndex = segment.indexOfFirst { it === amountBlock }
        val above = if (amountIndex > 0) segment.subList(0, amountIndex) else emptyList()
        val window = above.takeLast(MERCHANT_LOOKUP_LINES)
        selectBestHeaderMerchant(window)?.let { return listOf(it) }
        return emptyList()
    }

    /**
     * Picks the primary merchant title from lines above the amount, suppressing
     * small/narrow left-side logo badge OCR text when a wider or taller header
     * title sits in the same horizontal band to its right.
     */
    private fun selectBestHeaderMerchant(window: List<TextBlock>): String? {
        val candidates = window.indices.mapNotNull { i ->
            val block = window[i]
            val line = block.text.trim()
            if (isMerchantInterference(line)) return@mapNotNull null
            if (isAvatarBadgeArtifact(line, window.getOrNull(i - 1)?.text, window.getOrNull(i + 1)?.text)) {
                return@mapNotNull null
            }
            val normalized = merchantName(line, allowDigit = true) ?: return@mapNotNull null
            Triple(i, block, normalized)
        }
        if (candidates.isEmpty()) return null
        val filtered = candidates.filterNot { (_, c, cName) ->
            hasGeometry(c) && candidates.any { (_, other, otherName) ->
                other !== c && hasGeometry(other) && isLeftLogoBadgeForTitle(c, cName, other, otherName)
            }
        }
        return (if (filtered.isNotEmpty()) filtered else candidates).last().third
    }

    private fun isLeftLogoBadgeForTitle(
        candidate: TextBlock,
        candidateName: String,
        other: TextBlock,
        otherName: String,
    ): Boolean {
        val cH = (candidate.bottom - candidate.top).toFloat()
        val cW = (candidate.right - candidate.left).toFloat()
        val oH = (other.bottom - other.top).toFloat()
        val oW = (other.right - other.left).toFloat()
        if (cH <= 0f || cW <= 0f || oH <= 0f || oW <= 0f) return false
        val cCenterY = (candidate.top + candidate.bottom) * 0.5f
        val oCenterY = (other.top + other.bottom) * 0.5f
        val sameBand = kotlin.math.abs(oCenterY - cCenterY) <= maxOf(oH, cH) * 2.2f
        val toTheRight = other.left >= candidate.left + cW * 0.5f && other.right > candidate.right
        if (!sameBand || !toTheRight) return false
        val tallerTitle = oH >= cH * 1.15f
        val narrowBadge = cW < oW * 0.55f && candidateName.length <= 4 && otherName.length >= candidateName.length
        return tallerTitle || narrowBadge
    }

    /**
     * Rows around a bill-list card that are chrome, not a shop name: the
     * payment-method sentence, card / balance words, timestamps, dates, pure
     * numbers and the 账单详情 / 分分捐 footer.
     *
     * The shop itself may carry digits, brackets, @ and dots, so this is a list
     * of known non-shop shapes rather than a "must be Chinese" filter.
     */
    private fun isMerchantInterference(line: String): Boolean {
        val text = line.trim()
        if (text.isEmpty() || text.length == 1) return true
        if (amountOf(text) != null || BARE_DECIMAL_AMOUNT_REGEX.matches(text)) return true
        if (isTimeOrDateLine(text)) return true
        if (STATUS_BAR_BACK_BADGE_REGEX.matches(text)) return true
        if (MERCHANT_INTERFERENCE.any(text::contains)) return true
        if (text.startsWith("进入") || text.startsWith("管理")) return true
        if (text.all { it.isDigit() || it.isWhitespace() || it in ".,:：" }) return true
        return false
    }

    /** Short ASCII-only icon OCR artifacts (e.g. `O`, `UD`, `BDE`) sitting next to `00` / `06` avatar badges. */
    private fun isAvatarBadgeArtifact(line: String, prev: String?, next: String?): Boolean {
        if (!line.matches(Regex("[A-Za-z]{1,3}"))) return false
        val neighbors = listOfNotNull(prev?.trim(), next?.trim())
        return neighbors.any { it.matches(Regex("[0-9\\s]{2,4}")) || isTimeOrDateLine(it) }
    }

    /** `21:46`, `昨天 14:01`, `11月19日 20:10`, `2026-11-19 20:15`: never a shop. */
    private fun isTimeOrDateLine(line: String): Boolean {
        if (WEEKDAY_REGEX.containsMatchIn(line)) return true
        val stripped = RELATIVE_DAY_REGEX.replace(line, " ").trim()
        if (TIME_ONLY_REGEX.matchEntire(stripped) != null) return true
        if (DATE_TIME_REGEX.containsMatchIn(line)) return true
        if (MONTH_DAY_TIME_REGEX.containsMatchIn(line)) return true
        return line.contains("月") && line.contains("日")
    }

    /**
     * Field labels ("退款金额"), status words ("交易成功") and sentences with
     * numbers are not merchant names. Explicitly labelled values may contain
     * digits, because real shops do ("7-ELEVEN").
     */
    private fun merchantName(value: String?, allowDigit: Boolean): String? {
        var text = value?.trim().orEmpty()
        // WeChat Pay service cards draw a yellow "收"/"付" badge icon immediately to
        // the left of the merchant name, which OCR often merges (e.g. "收广州便利店").
        if (text.length >= 4 && (text.startsWith("收") || text.startsWith("付")) &&
            !REAL_SHOU_FU_PREFIXES.any { text.startsWith(it) }
        ) {
            text = text.drop(1).trim()
        }
        if (text.isEmpty() || text.length > 40) return null
        if (text in setOf("收入", "支出", "实收", "实付", "应付", "订单信息", "交易信息",
                "横屏模式", "开始游戏", "继续游戏", "跳过广告", "观看广告", "立即下载", "打开应用")
        ) return null
        if (!allowDigit && text.any(Char::isDigit)) return null
        if (text.contains('¥') || text.contains('￥') || text.endsWith("元")) return null
        val isWithdrawalName = text.startsWith("零钱提现")
        if (!isWithdrawalName && MERCHANT_STOPWORDS.any { text == it || text.endsWith(it) || text.startsWith(it) }) return null
        val status = COMPLETED_MARKERS + REFUND_COMPLETED_MARKERS + CANCELLED_MARKERS +
            PENDING_MARKERS + FAILED_MARKERS + CREATED_MARKERS + NOTICE_MARKERS +
            listOf("当前状态", "支付方式", "商品详情", "交易详情", "账单详情", "订单号", "交易单号")
        if (status.any(text::contains)) return null
        return text
    }

    private fun eventTimeOf(text: String, capturedAtMs: Long, timeZone: TimeZone): Long? {
        val weekdayValues = WEEKDAY_REGEX.findAll(text)
            .map { calendarWeekday(it.groupValues[1]) }
            .distinct()
            .toList()
        // Conflicting weekday labels cannot support an exact transaction time.
        if (weekdayValues.size > 1) return null
        val weekday = weekdayValues.singleOrNull()

        DATE_TIME_REGEX.find(text)?.let { match ->
            val values = match.groupValues
            val parsed = runCatching {
                Calendar.getInstance(timeZone).apply {
                    isLenient = false
                    clear()
                    set(
                        values[1].toInt(),
                        values[2].toInt() - 1,
                        values[3].toInt(),
                        values[4].toInt(),
                        values[5].toInt(),
                        values[6].ifBlank { "0" }.toInt(),
                    )
                }.timeInMillis.takeIf { it in MIN_EVENT_TIME..(capturedAtMs + FUTURE_TOLERANCE_MS) }
            }.getOrNull()
            return parsed?.takeIf { weekday == null || calendarWeekdayAt(it, timeZone) == weekday }
        }

        // `11月19日 20:10` is a real date with the year omitted. Resolving it
        // against the capture year alone breaks at New Year: `12月31日` seen on
        // 2027-01-01 looked like a future date, and `1月1日` seen on 2026-12-31
        // landed eleven months early. Consider the neighbouring years and keep
        // the occurrence nearest the capture moment, allowing a day of clock
        // skew ahead. Beyond half a year back the year cannot be pinned, so the
        // date stays unresolved instead of being stamped as actual time.
        MONTH_DAY_TIME_REGEX.find(text)?.let { match ->
            val values = match.groupValues
            val captureYear = Calendar.getInstance(timeZone).apply { timeInMillis = capturedAtMs }
                .get(Calendar.YEAR)
            val parsed = ((captureYear - 1)..(captureYear + 1))
                .mapNotNull { year ->
                    runCatching {
                        Calendar.getInstance(timeZone).apply {
                            isLenient = false
                            clear()
                            set(
                                year,
                                values[1].toInt() - 1,
                                values[2].toInt(),
                                values[3].toInt(),
                                values[4].toInt(),
                                values[5].ifBlank { "0" }.toInt(),
                            )
                        }.timeInMillis
                    }.getOrNull()
                }
                .filter { it in (capturedAtMs - MONTH_DAY_MAX_AGE_MS)..(capturedAtMs + MONTH_DAY_FUTURE_TOLERANCE_MS) }
                .minByOrNull { abs(it - capturedAtMs) }
            return parsed?.takeIf { weekday == null || calendarWeekdayAt(it, timeZone) == weekday }
        }

        val relativeDay = RELATIVE_DAY_REGEX.find(text)?.value
        val times = TIME_ONLY_REGEX.findAll(text).toList()
        if (relativeDay != null) {
            // A relative day without exactly one valid clock is not evidence for
            // the transaction time. Do not fall through to capture-day inference.
            val match = times.singleOrNull() ?: return null
            val dayOffset = when (relativeDay) {
                "大前天" -> -3
                "前天" -> -2
                "昨天", "昨日" -> -1
                else -> 0
            }
            val parsed = runCatching {
                Calendar.getInstance(timeZone).apply {
                    timeInMillis = capturedAtMs
                    isLenient = false
                    add(Calendar.DAY_OF_YEAR, dayOffset)
                    set(Calendar.HOUR_OF_DAY, match.groupValues[1].toInt())
                    set(Calendar.MINUTE, match.groupValues[2].toInt())
                    set(Calendar.SECOND, match.groupValues[3].ifBlank { "0" }.toInt())
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis.takeIf {
                    it in MIN_EVENT_TIME..(capturedAtMs + FUTURE_TOLERANCE_MS)
                }
            }.getOrNull()
            return parsed?.takeIf { weekday == null || calendarWeekdayAt(it, timeZone) == weekday }
        }
        if (weekday != null) {
            // A weekday plus one clock resolves to the most recent occurrence
            // of that weekday on or before the screenshot date. If the OCR also
            // carried a numeric date we did not successfully bind above, do not
            // discard that evidence and invent a weekday-only transaction date.
            val match = times.singleOrNull() ?: return null
            if (text.contains("年") || DATE_TOKEN_REGEX.containsMatchIn(text)) return null
            val captureDay = Calendar.getInstance(timeZone).apply {
                timeInMillis = capturedAtMs
                isLenient = false
            }
            val daysSinceWeekday = (captureDay.get(Calendar.DAY_OF_WEEK) - weekday + 7) % 7
            val parsed = runCatching {
                captureDay.apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    add(Calendar.DAY_OF_YEAR, -daysSinceWeekday)
                    set(Calendar.HOUR_OF_DAY, match.groupValues[1].toInt())
                    set(Calendar.MINUTE, match.groupValues[2].toInt())
                    set(Calendar.SECOND, match.groupValues[3].ifBlank { "0" }.toInt())
                }.timeInMillis.takeIf {
                    it in MIN_EVENT_TIME..(capturedAtMs + FUTURE_TOLERANCE_MS)
                }
            }.getOrNull()
            return parsed?.takeIf { calendarWeekdayAt(it, timeZone) == weekday }
        }
        // Date-shaped tokens without a time-only match are not a clock: falling
        // through here would assert "capture day at HH:mm" for a date we failed
        // to read. Only a number glued to 月/日 (or a numeric 年-月-日 shape)
        // counts — a merchant named 每日优鲜, a note about 月饼 and a negative
        // amount like -¥9.90 must not kill a real 20:10.
        if (times.size != 1 || text.contains("年") || DATE_TOKEN_REGEX.containsMatchIn(text)) {
            return null
        }
        val match = times.single()
        return runCatching {
            val sameDay = Calendar.getInstance(timeZone).apply {
                timeInMillis = capturedAtMs
                isLenient = false
                set(Calendar.HOUR_OF_DAY, match.groupValues[1].toInt())
                set(Calendar.MINUTE, match.groupValues[2].toInt())
                set(Calendar.SECOND, match.groupValues[3].ifBlank { "0" }.toInt())
                set(Calendar.MILLISECOND, 0)
            }
            val sameDayTime = sameDay.timeInMillis
            // A time later than the screenshot would belong to yesterday.
            val eventTime = if (sameDayTime > capturedAtMs + FUTURE_TOLERANCE_MS) {
                sameDay.add(Calendar.DAY_OF_YEAR, -1)
                sameDay.timeInMillis
            } else {
                sameDayTime
            }
            eventTime.takeIf { it in MIN_EVENT_TIME..(capturedAtMs + FUTURE_TOLERANCE_MS) }
        }.getOrNull()
    }

    /**
     * Amount in integer cents.
     *
     * A line counts only when it is a whole-line currency amount ("¥48.00",
     * "-¥36.50", "48.00元") or when it carries an explicit amount label next to
     * a currency-suffixed number ("退款金额 ¥1.85"). Narration such as
     * "商品详情 充电订单-预付4元" therefore never becomes a transaction.
     */
    fun amountOf(line: String): Long? {
        val text = line.trim()
        if (text.isEmpty()) return null
        ReceiptAmountField.parse(text)?.let { return it.cents }
        CURRENCY_LINE_REGEX.find(text)?.let { match ->
            return centsOf(match.groupValues[2])
        }
        YUAN_LINE_REGEX.matchEntire(text)?.let { match ->
            return centsOf(match.groupValues[2])
        }
        val labelled = LABELLED_AMOUNT_REGEX.findAll(text).firstOrNull { candidate ->
            candidate.groupValues[2].isNotBlank() || candidate.groupValues[4].isNotBlank()
        } ?: return null
        return centsOf(labelled.groupValues[3])
    }

    private fun centsOf(raw: String): Long? {
        if (',' in raw && !Regex("""[0-9]{1,3}(?:,[0-9]{3}){1,3}(?:\.[0-9]{1,2})?""").matches(raw)) return null
        val plain = raw.replace(",", "")
        if (plain.isEmpty()) return null
        return runCatching {
            BigDecimal(plain).setScale(2, RoundingMode.HALF_UP)
                .multiply(BigDecimal(100))
                .longValueExact()
        }.getOrNull()?.takeIf { it in 1..CaptureCandidate.MAX_CENTS }
    }

    private fun countDistinctAmounts(blocks: List<TextBlock>): Int =
        blocks.mapNotNull { amountOf(it.text) }.distinct().size

    private fun calendarWeekday(label: String): Int = when (label) {
        "一" -> Calendar.MONDAY
        "二" -> Calendar.TUESDAY
        "三" -> Calendar.WEDNESDAY
        "四" -> Calendar.THURSDAY
        "五" -> Calendar.FRIDAY
        "六" -> Calendar.SATURDAY
        "日", "天" -> Calendar.SUNDAY
        else -> error("Unsupported weekday label")
    }

    private fun calendarWeekdayAt(timestamp: Long, timeZone: TimeZone): Int =
        Calendar.getInstance(timeZone).apply { timeInMillis = timestamp }.get(Calendar.DAY_OF_WEEK)

    private fun noiseKey(value: String?): String =
        value.orEmpty().trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), "").take(24)

    /** Extract clearly visible payment / bank / refund account from a card segment. */
    private fun accountOf(segment: List<TextBlock>): String? {
        for (i in segment.indices) {
            val line = segment[i].text.trim()
            Regex("^使用(.+?)支付$").find(line)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { return it }
            Regex("^退回支付卡\\((.+?)\\)$").find(line)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { return it }
            for (prefix in listOf("付款方式", "支付方式", "扣款方式", "扣款账户", "到账账户", "Payment method", "提现银行", "退款方式")) {
                if (line.startsWith(prefix)) {
                    val inline = line.removePrefix(prefix).trimStart('：', ':', ' ')
                    val value = if (inline.isNotEmpty()) inline else segment.getOrNull(i + 1)?.text?.trim().orEmpty()
                    Regex("^退回支付卡\\((.+?)\\)$").find(value)?.groupValues?.get(1)?.trim()
                        ?.takeIf { it.isNotEmpty() }?.let { return it }
                    if (value.isNotEmpty() && !isTimeOrDateLine(value) && amountOf(value) == null) {
                        return value
                    }
                }
            }
        }
        return null
    }

    /** Strip phone status-bar clock / back-badge chrome above the app header so it never pollutes card timestamps or merchants. */
    private fun stripStatusBarChrome(blocks: List<TextBlock>): List<TextBlock> {
        val headerIdx = blocks.indexOfFirst { block ->
            val t = block.text.trim()
            APP_HEADER_MARKERS.any { t == it || t.contains(it) }
        }
        val headerTop = if (headerIdx >= 0 && hasGeometry(blocks[headerIdx])) blocks[headerIdx].top else Int.MAX_VALUE
        return blocks.filterIndexed { idx, block ->
            val t = block.text.trim()
            if (amountOf(t) != null) return@filterIndexed true
            if (STATUS_BAR_BACK_BADGE_REGEX.matches(t)) return@filterIndexed false
            if (STATUS_BAR_CLOCK_REGEX.matches(t)) return@filterIndexed false
            if (headerIdx > 0 && idx < headerIdx && hasGeometry(block) && block.top < headerTop) {
                if (LIST_MARKERS.any(t::contains) || CHECKOUT_MARKERS.any(t::contains)) return@filterIndexed true
                if (t.length <= 8 && !isTimeOrDateLine(t)) return@filterIndexed false
            }
            true
        }
    }

    /** Fold `零钱提现发起` + `零钱提现已到账` for the same withdrawal into one final-state card. */
    private fun mergeWithdrawalProgressCards(cards: List<Card>): List<Card> {
        if (cards.size < 2) return cards
        val finalCards = cards.filter { c -> c.blocks.any { it.text.contains("零钱提现已到账") } }
        val initCards = cards.filter { c -> c.blocks.any { it.text.contains("零钱提现发起") } }
        if (finalCards.isEmpty() || initCards.isEmpty()) return cards
        val dropped = mutableSetOf<Int>()
        for (fin in finalCards) {
            val amt = fin.blocks.firstNotNullOfOrNull { amountOf(it.text) } ?: continue
            val bank = accountOf(fin.blocks)
            for (init in initCards) {
                val initAmt = init.blocks.firstNotNullOfOrNull { amountOf(it.text) }
                val initBank = accountOf(init.blocks)
                if (initAmt == amt && (bank == null || initBank == null || bank == initBank)) {
                    dropped += init.index
                }
            }
        }
        if (dropped.isEmpty()) return cards
        return cards.filterNot { it.index in dropped }.map { card ->
            if (card.blocks.any { it.text.contains("零钱提现已到账") }) {
                val bank = accountOf(card.blocks)
                val injected = if (bank != null && card.blocks.none { it.text.startsWith("收款方") }) {
                    listOf(TextBlock("收款方：零钱提现-到$bank")) + card.blocks.filterNot { it.text.contains("预计到账时间") }
                } else {
                    card.blocks.filterNot { it.text.contains("预计到账时间") }
                }
                card.copy(blocks = injected)
            } else {
                card
            }
        }
    }

    /** Consolidate two WeChat chat transfer bubbles (`已被接收` + `已收款` of same amount) into one incoming transfer. */
    private fun tryConsolidateChatTransfer(
        content: List<TextBlock>,
        platform: String,
        pageType: String,
        capturedAtMs: Long,
        timeZone: TimeZone,
    ): ScreenshotPageEvidence? {
        val allText = content.joinToString("\n") { it.text }
        if (platform != CaptureCandidate.PLATFORM_WECHAT || !isTransferBubbleText(allText)) {
            return null
        }
        val segments = splitSegments(content)
        if (segments.size < 2) return null
        val hasAccepted = allText.contains("已被接收") || allText.contains("已接收")
        val hasReceived = allText.contains("已收款")
        if (!hasAccepted || !hasReceived) return null
        val bubbleSegments = segments.filter { seg ->
            seg.any {
                it.text.contains("已被接收") || it.text.contains("已接收") ||
                    it.text.contains("已收款") || it.text.contains("转账")
            }
        }
        // Never let a two-bubble association erase a third amount-bearing card.
        if (bubbleSegments.size != 2 || segments.size != 2) return null
        // Guard against two opposite-side bubbles with no chat header/timestamp (e.g. stacked test fixtures).
        val amounts = bubbleSegments.mapNotNull { seg -> seg.firstNotNullOfOrNull { amountOf(it.text) } }.distinct()
        val amount = amounts.singleOrNull() ?: return null

        // Transfer timestamp sits immediately above the first transfer bubble, before any later voice message timestamp.
        val firstBubbleAmount = bubbleSegments.first().first { amountOf(it.text) != null }
        val firstAmountIdx = content.indexOf(firstBubbleAmount).takeIf { it >= 0 } ?: return null
        val aboveFirstBubble = content.subList(0, firstAmountIdx)
        val timeBlocks = aboveFirstBubble.filter { isTimeOrDateLine(it.text) }
        // Same-day chats only show HH:mm (TIME_ONLY_REGEX); prefer explicit date/time lines first,
        // and fall back to the chat's HH:mm divider while still rejecting headerless stacked fixtures.
        val transferTimeBlock = timeBlocks.lastOrNull { !TIME_ONLY_REGEX.matches(it.text.trim()) }
            ?: timeBlocks.lastOrNull()
        // A cropped conversation may have no time divider. Only a real chat
        // shell plus exactly two complementary opposite-side bubbles qualifies.
        if (transferTimeBlock == null && (bubbleSegments.size != 2 || segments.size != 2 ||
                content.none { it.text.trim() == "按住说话" || it.text.trim() == "按住 说话" })) return null
        val transferTimeIdx = transferTimeBlock?.let { content.indexOf(it) } ?: -1
        val firstNonTimeOnlyIdx = content.indexOfFirst { b ->
            val t = b.text.trim()
            !TIME_ONLY_REGEX.matches(t) && isTimeOrDateLine(t)
        }
        val headerCandidates = when {
            firstNonTimeOnlyIdx > 0 -> content.subList(0, firstNonTimeOnlyIdx)
            timeBlocks.size >= 2 -> {
                val firstIdx = content.indexOf(timeBlocks.first())
                val nextIdx = content.indexOf(timeBlocks[1])
                if (firstIdx in 0 until nextIdx) content.subList(firstIdx + 1, nextIdx) else emptyList()
            }
            transferTimeIdx > 0 -> content.subList(0, transferTimeIdx)
            else -> emptyList()
        }
        val contact = headerCandidates.firstOrNull { isPlausibleChatContact(it.text) }?.text?.trim()
            ?: aboveFirstBubble.firstOrNull { isPlausibleChatContact(it.text) }?.text?.trim()
        val eventTimeMs = transferTimeBlock?.let { eventTimeOf(it.text, capturedAtMs, timeZone) }

        val acceptedSeg = bubbleSegments.firstOrNull { seg ->
            seg.any { it.text.contains("已被接收") || it.text.contains("已接收") }
        }
        val receivedSeg = bubbleSegments.firstOrNull { seg ->
            seg.any { it.text.contains("已收款") }
        }
        val acceptedX = acceptedSeg?.firstOrNull { amountOf(it.text) != null && hasGeometry(it) }
            ?.let { (it.left + it.right) / 2 }
        val receivedX = receivedSeg?.firstOrNull { amountOf(it.text) != null && hasGeometry(it) }
            ?.let { (it.left + it.right) / 2 }
        if (transferTimeBlock == null) {
            val accepted = acceptedSeg?.firstOrNull { amountOf(it.text) != null && hasGeometry(it) } ?: return null
            val received = receivedSeg?.firstOrNull { amountOf(it.text) != null && hasGeometry(it) } ?: return null
            if (acceptedSeg == receivedSeg || acceptedX == null || receivedX == null ||
                kotlin.math.abs(acceptedX - receivedX) < maxOf(accepted.right - accepted.left, received.right - received.left) ||
                accepted.top >= received.top || contact == null) return null
        }
        // Same-side bubbles are not one event even when the amounts happen to agree.
        if (acceptedX != null && receivedX != null) {
            val accepted = acceptedSeg?.firstOrNull { amountOf(it.text) != null && hasGeometry(it) }
            val received = receivedSeg?.firstOrNull { amountOf(it.text) != null && hasGeometry(it) }
            if (accepted != null && received != null &&
                kotlin.math.abs(acceptedX - receivedX) < maxOf(accepted.right - accepted.left, received.right - received.left)
            ) return null
        }
        val consolidatedDirection = when {
            acceptedX != null && receivedX != null && acceptedX < receivedX ->
                CaptureCandidate.DIRECTION_INCOME
            acceptedX != null && receivedX != null && acceptedX > receivedX ->
                CaptureCandidate.DIRECTION_EXPENSE
            else -> CaptureCandidate.DIRECTION_INCOME
        }

        val draft = TransactionDraft(
            index = 0,
            amountCents = amount,
            amountUnambiguous = true,
            direction = consolidatedDirection,
            directionExplicit = true,
            kind = CaptureCandidate.KIND_TRANSFER,
            completionStatus = CaptureCandidate.COMPLETION_COMPLETED,
            completionExplicit = true,
            merchantCandidates = listOfNotNull(contact),
            eventTimeMs = eventTimeMs,
            pageIdentity = "wechat:$pageType:$amount:${noiseKey(contact)}",
            supportedPaymentPage = true,
            reason = if (eventTimeMs == null) "paired chat transfer; time needs confirmation" else "consolidated chat transfer bubbles",
            reviewRequirement = if (eventTimeMs == null) ReviewRequirement.TRANSFER_TIME_UNCONFIRMED else ReviewRequirement.NONE,
        )
        return ScreenshotPageEvidence(
            platform = CaptureCandidate.PLATFORM_WECHAT,
            pageType = PAGE_SUCCESS,
            transactionLike = true,
            drafts = listOf(draft),
            reason = "parsed",
        )
    }

    private fun isPlausibleChatContact(raw: String): Boolean {
        val t = raw.trim()
        if (t.length !in 1..24) return false
        if (isTimeOrDateLine(t) || TIME_ONLY_REGEX.matches(t)) return false
        if (STATUS_BAR_BACK_BADGE_REGEX.matches(t) || t.matches(Regex("\\d+"))) return false
        if (amountOf(t) != null) return false
        if (t.contains("转账") || t.contains("5G") || t.contains("Wi-Fi", ignoreCase = true)) return false
        if (t.all { it.code < 128 && !it.isLetterOrDigit() }) return false
        return true
    }

    /**
     * Reject screenshots of 清衡 / Open Margin's own UI on OEMs (e.g. realme/ColorOS)
     * whose filenames carry no package name; otherwise "微信转账" rows inside the ledger
     * list get re-parsed as new payment candidates.
     */
    private fun isOwnAppUiPage(allText: String): Boolean {
        val hasAppBrand = allText.contains("清衡")
        val hasSyncStatus = allText.contains("同步未开启") ||
            allText.contains("同步正常") ||
            allText.contains("同步异常")
        val hasHomeChrome = allText.contains("全部账单") ||
            allText.contains("已忽略的截图") ||
            allText.contains("待确认扫描结果") ||
            allText.contains("搜索商户、备注或精确金额") ||
            hasSyncStatus ||
            (allText.contains("结余") && allText.contains("支出") && allText.contains("收入"))
        if (hasAppBrand && hasHomeChrome) return true
        // The per-row time badge was removed from the ledger list, so own-UI
        // recognition cannot depend on it. These strings only exist in this
        // app's own screens: ledger list/status chrome and the detail screen's
        // screenshot-time hint bar.
        return allText.contains("已忽略的截图") ||
            allText.contains("待确认扫描结果") ||
            allText.contains("搜索商户、备注或精确金额") ||
            allText.contains("采集与同步状态") ||
            allText.contains("收支不限") ||
            allText.contains("时间为截图时间，建议核对") ||
            hasSyncStatus ||
            // Legacy compatibility: screenshots taken before the badge was
            // removed still show 「时间待确认」 next to these same screens.
            (allText.contains("时间待确认") && (allText.contains("同步未开启") || allText.contains("未计入")))
    }

    /** Parse WeChat `零钱明细` wallet ledger list rows (signed amounts without `¥`, `零钱余额...` ignored). */
    /**
     * A WeChat transfer detail page: the page you land on after tapping a transfer
     * in the chat. It is an app screen, not a chat, so it has no bubbles and no
     * left/right side to decide the direction from.
     *
     * Everything needed is printed on the page:
     *   `转账-来自<name>` / `转账-转给<name>`  → direction and counterparty
     *   `+90.00` / `-90.00`                    → amount (the + / - is explicit)
     *   `转账时间 2026年12月1日 11:55:20`       → the real event time
     *   `转账单号 <digits>`                     → a stable identity for dedup
     *
     * The event time must come from the page. Falling back to the capture time
     * would stamp a three-day-old transfer as today, which is exactly the bug this
     * parser exists to prevent; when the page carries no readable time the draft is
     * still produced but downgraded to review instead of being booked blind.
     *
     * Returns null when the page is not a transfer detail page, so the caller can
     * keep trying its other shapes.
     */
    private fun parseWechatTransferDetail(
        content: List<TextBlock>,
        platform: String,
        capturedAtMs: Long,
        timeZone: TimeZone,
    ): ScreenshotPageEvidence? {
        if (platform != CaptureCandidate.PLATFORM_WECHAT) return null
        val texts = content.map { it.text.trim() }
        // The detail page is identified by its own field labels, not by the word
        // 转账 alone: chat bubbles and wallet rows also say 转账.
        // The page is identified by its own field labels. A transfer detail page
        // always prints 转账单号 and at least one time label; a page whose time line
        // could not be OCR'd still has the order number and the amount, and must be
        // recognised so it can be held for review instead of being dropped.
        // PaddleOCR returns every text box separately, so a field label and its
        // value usually arrive as two blocks: `转账时间` on one line and
        // `2026年11月25日23:24:22` on the next. Accept both shapes — label and value
        // in one block, or label followed by a value block.
        fun fieldValue(label: String): String? {
            texts.forEachIndexed { index, text ->
                if (text.startsWith(label)) {
                    val inline = text.removePrefix(label).trim()
                    if (inline.isNotEmpty() && inline.any { it.isDigit() }) return inline
                    val next = texts.getOrNull(index + 1)?.trim()
                    if (next != null && next.isNotEmpty() && next.any { it.isDigit() }) return next
                }
            }
            return null
        }

        val hasTimeLabel = texts.any { it.startsWith("转账时间") || it.startsWith("收款时间") }
        val hasOrderNo = texts.any { it.startsWith("转账单号") }
        if (!hasOrderNo && !hasTimeLabel) return null
        // A list page also mentions 转账 rows; its shape is a stack of +/- amounts
        // with no field labels, so it never reaches here. Guard the reverse anyway.
        if (texts.any { it == "筛选交易" || it == "查找交易" }) return null

        val header = texts.firstOrNull { it.startsWith("转账-来自") || it.startsWith("转账-转给") }
        val headerDirection = when {
            header == null -> null
            header.startsWith("转账-来自") -> CaptureCandidate.DIRECTION_INCOME
            else -> CaptureCandidate.DIRECTION_EXPENSE
        }
        val counterparty = header
            ?.removePrefix("转账-来自")
            ?.removePrefix("转账-转给")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        // A detail page shows exactly one amount for this transfer. A list page
        // stacks many signed amounts; requiring a single candidate keeps the two
        // shapes apart even if the page-chrome guard above ever misses.
        val signedAmounts = content.filter { block ->
            val t = block.text.trim()
            Regex("""^[+-]\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?$""").matches(t)
        }
        val yenAmounts = content.filter { block ->
            val t = block.text.trim()
            Regex("""^[¥￥]\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?$""").matches(t)
        }
        if (signedAmounts.size + yenAmounts.size != 1) return null
        val amountBlock = (signedAmounts + yenAmounts).single()
        val amountText = amountBlock.text.trim()
        val cents = centsOf(amountText.removePrefix("+").removePrefix("-").trim().removePrefix("¥").removePrefix("￥").trim())
            ?: return null
        if (cents <= 0L) return null
        val direction = when {
            amountText.startsWith("+") -> CaptureCandidate.DIRECTION_INCOME
            amountText.startsWith("-") -> CaptureCandidate.DIRECTION_EXPENSE
            headerDirection != null -> headerDirection
            else -> return null
        }

        // The page prints the settlement time; read it, never substitute the capture
        // moment. 收款时间 is preferred for an incoming transfer because that is when
        // the money actually landed.
        val timeLine = fieldValue(if (direction == CaptureCandidate.DIRECTION_INCOME) "收款时间" else "转账时间")
            ?: fieldValue("转账时间")
            ?: fieldValue("收款时间")
        val eventTimeMs = timeLine?.let { raw -> eventTimeOf(raw, capturedAtMs, timeZone) }

        val orderNo = fieldValue("转账单号")?.takeIf { it.length >= 8 }

        val draft = TransactionDraft(
            index = 0,
            amountCents = cents,
            amountUnambiguous = true,
            direction = direction,
            // The sign (or the 来自/转给 header) states it; it is never inferred.
            directionExplicit = true,
            kind = CaptureCandidate.KIND_TRANSFER,
            completionStatus = CaptureCandidate.COMPLETION_COMPLETED,
            // 已转入零钱通 / 已收款 / 已存入 is the settlement proof this page shape
            // prints; a page with only the field labels does not prove completion.
            completionExplicit = texts.any {
                it.contains("已转入") || it.contains("已收款") || it.contains("已存入")
            },
            merchantCandidates = listOfNotNull(counterparty),
            orderId = orderNo,
            eventTimeMs = eventTimeMs,
            pageIdentity = "wechat:$PAGE_DETAIL:transfer:$cents:${noiseKey(counterparty)}${
                if (orderNo != null) ":$orderNo" else ""
            }",
            supportedPaymentPage = true,
            reason = if (eventTimeMs == null) {
                "transfer detail page; time not printed, needs confirmation"
            } else {
                "settled wechat transfer detail page"
            },
            reviewRequirement = if (eventTimeMs == null) {
                ReviewRequirement.TRANSFER_TIME_UNCONFIRMED
            } else {
                ReviewRequirement.NONE
            },
        )
        return ScreenshotPageEvidence(
            platform = CaptureCandidate.PLATFORM_WECHAT,
            pageType = PAGE_DETAIL,
            transactionLike = true,
            drafts = listOf(draft),
            reason = "parsed",
        )
    }

    private fun parseWechatWalletLedger(
        content: List<TextBlock>,
        capturedAtMs: Long,
        timeZone: TimeZone,
    ): ScreenshotPageEvidence? {
        val headerYear = content.firstNotNullOfOrNull {
            YEAR_MONTH_HEADER_REGEX.find(it.text)?.groupValues?.get(1)?.toIntOrNull()
        }
        val rows = content.filterNot { b ->
            val t = b.text.trim()
            t == "零钱明细" || t == "x" || YEAR_MONTH_HEADER_REGEX.matches(t) || t.startsWith("零钱余额")
        }
        val anchors = rows.filter { WALLET_LEDGER_AMOUNT_REGEX.matchEntire(it.text.trim()) != null }
        if (anchors.isEmpty()) return null
        val hasBoxes = anchors.all { hasGeometry(it) } && rows.any { hasGeometry(it) }
        val segments = anchors.map { mutableListOf<TextBlock>() }
        if (hasBoxes) {
            var anchorIdx = 0
            rows.forEach { block ->
                if (WALLET_LEDGER_AMOUNT_REGEX.matchEntire(block.text.trim()) != null) {
                    segments[anchorIdx++] += block
                } else {
                    val best = anchors.indices.minByOrNull { i -> abs((block.top - anchors[i].top).toLong()) } ?: 0
                    segments[best] += block
                }
            }
        } else {
            var current = 0
            rows.forEach { block ->
                if (WALLET_LEDGER_AMOUNT_REGEX.matchEntire(block.text.trim()) != null) {
                    segments[current] += block
                    if (current + 1 < segments.size) current++
                } else {
                    segments[current] += block
                }
            }
        }
        val drafts = segments.mapIndexedNotNull { idx, seg ->
            val amtBlock = seg.firstOrNull { WALLET_LEDGER_AMOUNT_REGEX.matchEntire(it.text.trim()) != null }
                ?: return@mapIndexedNotNull null
            val match = WALLET_LEDGER_AMOUNT_REGEX.matchEntire(amtBlock.text.trim()) ?: return@mapIndexedNotNull null
            val sign = match.groupValues[1]
            val cents = centsOf(match.groupValues[2]) ?: return@mapIndexedNotNull null
            val direction = if (sign == "+") CaptureCandidate.DIRECTION_INCOME else CaptureCandidate.DIRECTION_EXPENSE
            val title = seg.firstOrNull { b ->
                b !== amtBlock && !isTimeOrDateLine(b.text) && !b.text.trim().startsWith("零钱余额") && b.text.trim().length > 1
            }?.text?.trim()
            val kind = when {
                title == null -> CaptureCandidate.KIND_PAYMENT
                title.contains("提现") && !title.contains("服务费") && !title.contains("手续费") ->
                    CaptureCandidate.KIND_WITHDRAWAL
                title.contains("转账") -> CaptureCandidate.KIND_TRANSFER
                title.contains("退款") -> CaptureCandidate.KIND_REFUND
                else -> CaptureCandidate.KIND_PAYMENT
            }
            val account = if (title != null && title.contains("提现") && title.contains("-到")) {
                title.substringAfter("-到").trim().ifEmpty { "零钱" }
            } else {
                "零钱"
            }
            val timeLine = seg.firstOrNull { isTimeOrDateLine(it.text) }?.text
            val eventTimeMs = timeLine?.let { raw ->
                val withYear = if (headerYear != null && !raw.contains("年") && MONTH_DAY_TIME_REGEX.containsMatchIn(raw)) {
                    "${headerYear}年$raw"
                } else {
                    raw
                }
                eventTimeOf(withYear, capturedAtMs, timeZone)
            }
            TransactionDraft(
                index = idx,
                amountCents = cents,
                amountUnambiguous = true,
                direction = direction,
                directionExplicit = true,
                kind = kind,
                completionStatus = CaptureCandidate.COMPLETION_COMPLETED,
                completionExplicit = true,
                merchantCandidates = listOfNotNull(title),
                account = account,
                eventTimeMs = eventTimeMs,
                pageIdentity = "wechat:$PAGE_LIST:$cents:${noiseKey(title)}",
                supportedPaymentPage = true,
                settledBillRow = true,
                completionInferredFromList = true,
                reason = "settled wechat wallet ledger row",
            )
        }
        if (drafts.isEmpty()) return null
        return ScreenshotPageEvidence(
            platform = CaptureCandidate.PLATFORM_WECHAT,
            pageType = PAGE_LIST,
            transactionLike = true,
            drafts = drafts,
            reason = "parsed",
        )
    }

    private const val MIN_STATUS_HORIZONTAL_GAP = 72
    private const val FUTURE_TOLERANCE_MS = 5L * 60 * 1000
    /** A yearless date may sit slightly in the future because of clock skew. */
    private const val MONTH_DAY_FUTURE_TOLERANCE_MS = 24L * 60 * 60 * 1000
    /** Beyond half a year back a yearless month/day can no longer be pinned. */
    private const val MONTH_DAY_MAX_AGE_MS = 183L * 24 * 60 * 60 * 1000
    private const val MIN_EVENT_TIME = 1_262_304_000_000L // 2010-01-01
}
