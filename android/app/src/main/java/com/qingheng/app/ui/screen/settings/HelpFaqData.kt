package com.qingheng.app.ui.screen.settings

/**
 * The in-app FAQ. Content is shipped as data, not scattered across composables,
 * so the wording stays reviewable in one place. Titles, short answers and full
 * answers are shown verbatim from the product copy deck (version 1, 2026-12-04).
 */
internal data class HelpFaqItem(
    val id: String,
    val category: String,
    val title: String,
    val short: String,
    val full: String,
)

internal object HelpFaqData {
    const val VERSION = 1
    const val UPDATED = "2026-12-04"

    val top3: List<String> = listOf("auto-capture-stopped", "background-killed", "missing-transaction")

    val items: List<HelpFaqItem> = listOf(
        HelpFaqItem(
            id = "auto-capture-stopped",
            category = "采集",
            title = "自动记账突然不记了",
            short = "更新到 1.48.9 或更高；这一版修了识别卡住一次就整体停摆的问题。还不行就看通知使用权是否被关。",
            full = "现象：某笔支付之后，后面的支付都不再入账，直到 App 被系统重启。先试：更新到 1.48.9 或更高版本，现在 5 秒无响应会自动跳过，继续处理下一笔。如果还不行：去 设置 → 诊断与关于 看通知使用权是否被系统关掉，再发一份诊断日志给我们。",
        ),
        HelpFaqItem(
            id = "background-killed",
            category = "采集",
            title = "有些手机用一阵就不采集了",
            short = "把清衡加入系统自启动和后台运行白名单，并在多任务里锁定。",
            full = "ColorOS、MIUI、OriginOS 等系统会杀后台进程，采集随之中断。把清衡加入系统的「自启动」和「后台运行」白名单，并在多任务里锁定清衡。这是系统省电策略，App 无法完全绕过；清衡不依赖 ROOT。",
        ),
        HelpFaqItem(
            id = "merchant-name-wrong",
            category = "入账",
            title = "商户名显示成「支付有礼」「已开启极速模式」",
            short = "更新到 1.48.9 或更高；旧账单可在详情里手动改商户。",
            full = "先试：更新到 1.48.9 或更高，这一版改为识别真实商户，不再把支付成功页的推广文案当成店家。已经记错的旧账单：在账单详情里手动改商户，会记住这家店。",
        ),
        HelpFaqItem(
            id = "notification-tap",
            category = "采集",
            title = "点通知没反应",
            short = "更新到 1.48.4 或更高，这一版修了三类通知点击无响应。",
            full = "先试：更新到 1.48.4 或更高。这一版修了「采集服务运行中」「订阅提醒」「待确认」三类通知点击无响应的问题。",
        ),
        HelpFaqItem(
            id = "screenshot-not-recognized",
            category = "采集",
            title = "截图记账没识别出来",
            short = "只识别支付成功页或账单详情页；别的页面会被正确跳过。检查相册监听权限。",
            full = "先确认：截图必须是支付成功页或账单详情页；聊天列表、商品页、二维码页这类不是交易页面，会被正确跳过。另外检查相册监听权限是否开启，一次最多 10 张。截图原图只存在手机本地，不上传、不同步，按周期自动清理，账单详情里可以点开核对。",
        ),
        HelpFaqItem(
            id = "pending-not-auto",
            category = "入账",
            title = "为什么有的支付进了「待确认」而不是直接入账",
            short = "信息不全或疑似重复时会先问你，确认后才写入账本。",
            full = "这不是故障：信息不全、疑似重复、金额或方向不确定时，清衡宁可多问你一句，也不乱删乱并。确认后才会写入账本。",
        ),
        HelpFaqItem(
            id = "missing-transaction",
            category = "入账",
            title = "发现漏记了一笔",
            short = "先看待确认列表，再查三项权限，最后看系统是否杀了后台。",
            full = "按顺序检查：待确认列表里有没有；通知使用权、无障碍、相册监听三项权限是否都开着；系统是否把清衡杀掉。仍然漏：在 诊断与关于 里导出诊断日志，直接发送给开发者，并写一句「哪笔、什么时候、哪个 App」。",
        ),
        HelpFaqItem(
            id = "duplicate-entry",
            category = "入账",
            title = "同一笔记了两次",
            short = "在待确认里合并或忽略；已入账的去账单详情删掉多余那条。",
            full = "先看：待确认列表里是否两条都在，可以在那里合并或忽略。已经入账的：进账单详情删除多余那条。清衡的防重是按时间窗判断的，隔太久的两笔可能认不出来。",
        ),
        HelpFaqItem(
            id = "import-duplicate",
            category = "同步",
            title = "导入微信/支付宝账单后重复",
            short = "导入前先预览比对；和手记过的同一笔金额时间有差异时可能对不上。",
            full = "原因：导入时会和现有记录比对防重，但如果你之前手记过同一笔、金额或时间有差异，可能对不上。做法：导入前先预览，确认后再写入；重复的可以导入后批量清理。",
        ),
        HelpFaqItem(
            id = "voice-not-recognized",
            category = "采集",
            title = "语音记账不识别",
            short = "检查麦克风权限；语音在本地离线识别，不需要联网。",
            full = "先检查麦克风权限；语音识别在手机本地离线完成，音频不上传，所以不需要联网。识别不准：说完整一句，例如「午饭 25 微信」，金额和支付方式分开说更容易识别。",
        ),
        HelpFaqItem(
            id = "privacy",
            category = "其他",
            title = "你们会看到我的账本吗",
            short = "不会自动看。只有你主动发送诊断日志时才会上传；关掉原始文本开关后，金额与商户仍会保留。",
            full = "不会自动看。数据默认只在你手机本地；只有你主动发送诊断日志时，才会把诊断日志传到我们自己的服务器，内容含每笔的处理步骤、待确认账单的金额与商户，以及原始文本（通知内容、短信、页面识别文字、语音转写，未脱敏）：默认包含，发送前可以关掉。最长保留 7 天自动删除。完整账本、截图原图、账户密码不会上传。关掉「包含原始文本」之后：通知内容、短信原文、页面识别文字、语音转写就不写进日志文件了；但金额与商户仍会保留——那是定位问题必需的，没有它就没法排查你为什么漏记或记错。不想上传：用本地分享自己把日志发邮件或提 GitHub Issue。",
        ),
        HelpFaqItem(
            id = "backup-sync",
            category = "同步",
            title = "想备份 / 换手机 / 多端同步",
            short = "单机数据在本地，换机前导出；多端需要自建服务器或 WebDAV 备份。",
            full = "手机单机：数据在本地，换手机前用备份功能导出。多端同步：需要自建服务器（VPS 或 Windows 一键安装），手机端连上后与服务器双向同步；也可以用 WebDAV 自动备份到网盘。",
        ),
    )

    /** Canonical category order; anything unknown keeps first-seen placement. */
    private val categoryOrder = listOf("采集", "入账", "同步", "其他")

    /**
     * Default order: the top-3 first (in the order the deck lists them), then
     * everything else grouped by category. Inside a group the deck order is kept.
     */
    fun orderedForDefault(): List<HelpFaqItem> {
        val byId = items.associateBy { it.id }
        val pinned = top3.mapNotNull { byId[it] }
        val rest = items.filter { it.id !in top3 }
            .groupBy { it.category }
            .toList()
            .sortedBy { (category, _) ->
                categoryOrder.indexOf(category).let { if (it < 0) categoryOrder.size else it }
            }
            .flatMap { (_, group) -> group }
        return pinned + rest
    }

    /** Search matches title, short and full answer; blank query keeps the default order. */
    fun search(query: String): List<HelpFaqItem> {
        val needle = query.trim()
        if (needle.isEmpty()) return orderedForDefault()
        return orderedForDefault().filter { item ->
            item.title.contains(needle, ignoreCase = true) ||
                item.short.contains(needle, ignoreCase = true) ||
                item.full.contains(needle, ignoreCase = true)
        }
    }

    fun categoryRank(category: String): Int =
        categoryOrder.indexOf(category).let { if (it < 0) categoryOrder.size else it }
}
