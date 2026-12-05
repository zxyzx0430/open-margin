package com.qingheng.app.ui.screen.settings

/**
 * The in-app FAQ. Content is shipped as data, not scattered across composables,
 * so the wording stays reviewable in one place. Titles, short answers and full
 * answers are shown verbatim from the product copy deck (version 2, 2026-12-05).
 */
internal data class HelpFaqItem(
    val id: String,
    val category: String,
    val title: String,
    val short: String,
    val full: String,
)

internal object HelpFaqData {
    const val VERSION = 2
    const val UPDATED = "2026-12-05"

    val top3: List<String> = listOf("auto-capture-stopped", "background-killed", "missing-transaction")

    // Order follows the copy deck: the top-3 first in the list, then the rest by
    // category. [orderedForDefault] keeps that order inside each group.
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
            full = "先确认：截图必须是支付成功页或账单详情页；聊天列表、商品页、二维码页这类不是交易页面，会被正确跳过。另外检查相册监听权限是否开启，选图导入一次最多 10 张。" +
                ScreenshotPrivacyPolicy.LINE +
                "按周期自动清理，账单详情里可以点开核对。",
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
            short = "没有合并按钮：两分钟内、订单号一致的会自动合并；其余的确认一条、忽略一条。",
            full = "清衡没有手动合并按钮。同一笔的自动合并只在订单号这类强标识一致、且两条相隔 120 秒以内时才会发生。过了这个窗口的两条会一起进待确认，你在那里只能确认一条、忽略另一条，或者两条都确认后去详情删掉多余的那条。如果两条都已经入账，进账单详情删掉多余的一条即可。",
        ),
        HelpFaqItem(
            id = "import-duplicate",
            category = "同步",
            title = "导入微信/支付宝账单后重复",
            short = "导入预览会标出并跳过重复；导入后没有批量清理，只能逐条删。",
            full = "导入时会和现有记录比对：预览页把疑似重复的标出来，确认导入时直接跳过，不会写第二遍。限制在于，如果你之前手记过同一笔、金额或时间有出入，可能对不上而被当成新记录。导入后没有批量清理功能，重复的只能进账单详情逐条删。",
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
            short = "不会自动看。只有你主动发送诊断日志或反馈时才会上传；关掉原始文本开关后，金额与商户仍会保留。",
            full = "不会自动看。数据默认只在你手机本地；只有你主动发送诊断日志或反馈时，才会传到我们自己的服务器，内容含每笔的处理步骤、待确认账单的金额与商户，以及原始文本（通知内容、短信、页面识别文字、语音转写，未脱敏）：默认包含，发送前可以关掉。反馈里可以附上最近 7 天的截图，每张都可以在发送前移除。最长保留 7 天自动删除。完整账本和账户密码不会上传；" +
                ScreenshotPrivacyPolicy.LINE +
                "关掉「包含原始文本」之后：通知内容、短信原文、页面识别文字、语音转写就不写进日志文件了；但金额与商户仍会保留——那是定位问题必需的，没有它就没法排查你为什么漏记或记错。不想上传：用本地分享自己把日志发邮件或提 GitHub Issue。",
        ),
        HelpFaqItem(
            id = "backup-sync",
            category = "同步",
            title = "想备份 / 换手机 / 多端同步",
            short = "单机数据在本地，换机前导出；多端需要自建服务器或 WebDAV 备份。",
            full = "手机单机：数据在本地，换手机前用备份功能导出。多端同步：需要自建服务器（VPS 或 Windows 一键安装），手机端连上后与服务器双向同步；也可以用 WebDAV 自动备份到网盘。",
        ),
        HelpFaqItem(
            id = "page-recognition-self-off",
            category = "采集",
            title = "页面识别的开关自己关了",
            short = "部分系统会回收无障碍服务，回到设置重新打开一次。",
            full = "系统更新、省电清理、或长时间没打开清衡之后，有些机型会把无障碍服务关掉，页面识别随之停摆。清衡没法阻止系统回收，只能在下一次打开 App 时把状态如实显示出来。回到 设置 → 诊断与关于 看页面识别那一行，重新打开一次；如果反复被关，再按「电池优化白名单怎么加」那一条把自启动和后台白名单补齐。",
        ),
        HelpFaqItem(
            id = "page-recognition-independent",
            category = "采集",
            title = "页面识别关了，其他记账会一起停吗",
            short = "不会，通知与相册是独立通道，只少一部分信息。",
            full = "不会。通知使用权、页面识别（无障碍）、相册监听是三条独立的采集通道，任何一条关着，另外两条照常工作，只是能拿到的信息少一部分——比如页面识别关了，通知里没有的收款人和订单号就补不上，重复扣款更难发现。三条通道现在各自是什么状态，在 设置 → 诊断与关于 里能看到。",
        ),
        HelpFaqItem(
            id = "capture-status-check",
            category = "采集",
            title = "怎么确认采集现在是不是开着",
            short = "设置 → 诊断与关于 里，三路通道各显示状态。",
            full = "打开 设置 → 帮助与反馈 → 诊断：通知、页面识别、相册监听三路各有一行状态，显示通道是否连着、最近一次成功采集是什么时候。状态都正常却还是漏记的，发一份诊断日志给我们，里面有每一步的结论。",
        ),
        HelpFaqItem(
            id = "notification-granted-but-no-capture",
            category = "采集",
            title = "通知使用权已授权，为什么还是没记上",
            short = "授权不等于通道连着：关掉再打开一次，还不行发日志。",
            full = "系统里显示「已授权」只说明权限还在，不代表监听服务还连在系统上——后台进程被清理后，常见「授权在、通道断」的状态，界面上看着一切正常，实际已经收不到通知。做法：把通知使用权关掉再打开一次，回到清衡确认状态刷新。仍然不记的，发一份诊断日志，我们会看到通道断了多久、有没有重连过。",
        ),
        HelpFaqItem(
            id = "battery-whitelist",
            category = "采集",
            title = "电池优化白名单怎么加",
            short = "加自启动 + 后台「不限制」，两项都要开。",
            full = "设置 → 电池 → 电池优化 → 找到清衡 → 选「不优化」；再到品牌自己的启动管理里允许自启动，后台耗电策略选「不限制 / 允许后台运行」。这两项管的是不同机制，只开一个通常不够。设置 → 帮助与反馈 → 权限引导 里有按机型列出的具体路径。",
        ),
        HelpFaqItem(
            id = "screenshot-watch-off",
            category = "采集",
            title = "相册截图监听是关着的",
            short = "默认关闭；在设置里打开并给相册权限。",
            full = "相册截图监听默认不开启。打开 设置 → 采集与同步状态 → 自动识别新截图，打开开关并在系统弹窗里允许访问相册；只授权了部分照片时监听不会运行。应用商店版（Play 构建）不包含相册监听，用分享或从相册选图导入。",
        ),
        HelpFaqItem(
            id = "notification-unparsed",
            category = "采集",
            title = "通知能看到但账没记上",
            short = "这条通知的格式还没解析，会被跳过；发日志定位。",
            full = "清衡按通知里的商户、金额、方向判断要不要入账。遇到没见过的格式会跳过，不会瞎记——比如某些银行的消费提醒、App 内部的转账通知。发一份诊断日志，并写一句「哪家银行或哪个 App、大概什么时候」，我们按原文补上解析。",
        ),
        HelpFaqItem(
            id = "screenshot-rate-limited",
            category = "采集",
            title = "截图识别为什么没反应",
            short = "连续截图会被系统限流，隔几秒再截，或改用选图导入。",
            full = "相册内容变化的通知有频率限制，短时间内连续截图会被系统拦下，清衡拿不到新图，看起来就像没反应。隔几秒再截一次；需要一次处理多张的，用「从相册选截图」，一次最多 10 张。",
        ),
        HelpFaqItem(
            id = "page-recognition-scope",
            category = "采集",
            title = "页面识别能识别哪些 App 和页面",
            short = "微信 / 支付宝的支付成功页和转账详情页；账单列表页跳过。",
            full = "页面识别只处理微信和支付宝的支付成功页、账单详情页和转账详情页，这些页面上有完整的金额、收款方和订单号。账单列表、聊天列表、商品页不读，避免把浏览页面记成交易。其他 App 暂不支持。",
        ),
        HelpFaqItem(
            id = "wrong-captured-expense",
            category = "入账",
            title = "误抓了一笔不该记的支出",
            short = "进详情改成正确的分类，确实不该记的直接删除。",
            full = "打开这笔账单，在详情里改成正确的分类；确实不该记的，删除这笔即可。删除只影响你本地的账本，不影响对方账户。同一类页面经常被误抓的，发一份诊断日志告诉我们它是哪个页面。",
        ),
        HelpFaqItem(
            id = "payment-stuck-in-progress",
            category = "入账",
            title = "支付后一直显示「进行中」",
            short = "更新到 1.48.9 或更高；还停着重启一次。",
            full = "「进行中」表示清衡收到了支付开始的通知，但没等到完成的那一条。先确认更新到 1.48.9 或更高；还停着就重启一次 App。大量出现「进行中」，通常说明通知通道被系统掐了，按「电池优化白名单怎么加」那一条检查自启动和后台限制。",
        ),
        HelpFaqItem(
            id = "amount-merchant-unrecognized",
            category = "入账",
            title = "金额或商户没认出来",
            short = "会进待确认或留空，手动补一次就好。",
            full = "页面或截图里没有清晰的金额、商户时，清衡不猜：这条会进待确认，或者入账时留空。打开那条记录补一次，同一类页面以后会更容易认对。补的时候不用管格式，填对数字和店名即可。",
        ),
        HelpFaqItem(
            id = "transfer-misclassified",
            category = "入账",
            title = "转账 / 还款 / 退款被记成消费或收入",
            short = "1.48.9 起转账详情页按转账入账；旧账单手动改类型。",
            full = "1.48.9 起，转账详情页会按转账入账，不再算成消费。之前记错的旧账单：打开详情把类型改成转账、还款或退款。还在错的，发一份诊断日志并写明是哪个页面。",
        ),
        HelpFaqItem(
            id = "pending-auto-expire",
            category = "入账",
            title = "待确认的账单会自己消失吗",
            short = "不会，要你手动确认或忽略。",
            full = "不会自动消失，也不会自动并入账本。待确认列表里的每一条都要你点「确认」或「忽略」；放着不管它会一直留着，方便你回头核对。这也是为什么发现漏记时，第一步应该先看待确认列表。",
        ),
        HelpFaqItem(
            id = "pairing-fails",
            category = "同步",
            title = "二维码配对连不上",
            short = "手机和电脑要在同一网络，服务器地址要填对。",
            full = "先确认手机和电脑在同一个局域网，电脑上的同步服务已经启动。扫码不成功就手动填服务器地址；用域名或 VPS 的，确认端口转发和防火墙放行了同步端口。换了网络（比如从 Wi-Fi 切到移动数据）之后，需要重新配对一次。",
        ),
        HelpFaqItem(
            id = "offline-bookkeeping",
            category = "同步",
            title = "服务器关机或断网还能记账吗",
            short = "能，本地先记，恢复后自动同步。",
            full = "能。账本以手机本地为准，服务器不在线时照常记账，联网后双向同步补上。两端同时离线改了同一笔，后同步的一边会提示冲突，让你选保留哪一边。",
        ),
        HelpFaqItem(
            id = "package-renamed",
            category = "其他",
            title = "更新后多了一个图标、旧账本不见了",
            short = "1.48.9 起换了包名，新旧安装包并存，旧账本还在旧图标里。",
            full = "1.48.9 起应用包名改为 com.qingheng.app，系统会把它当成另一个 App，所以桌面上会出现两个图标、两个独立的账本。新图标里是全新的空账本，旧账本和旧数据还在旧图标里。迁移：在旧版里导出备份，在新版里导入恢复，确认账目完整后再卸载旧版。",
        ),
        HelpFaqItem(
            id = "feedback-how-to",
            category = "其他",
            title = "反馈和诊断日志从哪里发、传什么",
            short = "设置 → 帮助与反馈 → 反馈；发送前可以关掉原始文本和截图。",
            full = "设置 → 帮助与反馈 → 反馈问题，写下遇到的情况，可选附上最近 7 天的截图，点「发送给开发者」。发送前可以关掉「包含原始文本」，关掉后通知、短信、页面文字和语音转写都不会写进日志，金额与商户仍保留；截图也可以逐张移除，一张不留就只发文字和日志。不想上传：用诊断页的本地分享，自己把日志发邮件或提 GitHub Issue。",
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
