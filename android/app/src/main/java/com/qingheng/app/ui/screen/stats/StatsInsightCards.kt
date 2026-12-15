package com.qingheng.app.ui.screen.stats

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.AnimatedAmountText
import com.qingheng.app.ui.components.AutoSizeAmountText
import com.qingheng.app.ui.components.SectionHeader
import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.components.formatCny
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.animateQingFloat
import com.qingheng.app.ui.theme.animateQingInt
import com.qingheng.app.ui.theme.QingMintSoft
import com.qingheng.app.ui.theme.QingPrimaryDeep
import com.qingheng.app.ui.theme.QingExpense
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.QingTypeTokens
import com.qingheng.app.ui.theme.QingWarning
import com.qingheng.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 统计页的「数据洞察」卡片：本月进度 / 环比拆解 / 消费频次 / 同比。
 *
 * 改这个文件前先看三条约定：
 *
 * 1. 计算全部在 StatsInsights.kt 里完成，这里只负责把算好的数据类画出来。
 *    卡片内部没有业务公式（唯一的换算见 [MonthPaceCard] 的注释），因此计算层的单测
 *    覆盖到什么，卡片显示的值就可信到什么。任何「顺手在 UI 里算一下」的改动都会让
 *    单测覆盖不到用户真正看到的数字。
 *
 * 2. 卡片外壳统一走 [WalletCardSurface]（统计页现有卡片都用它）。圆角、描边、
 *    深色模式顶部高光由它提供，这里不另写 Card/Surface —— 否则这几张新卡和页面上的
 *    老卡会在深浅色切换时慢慢长得不一样。
 *
 * 3. 动效参数只从 [QingMotion] 取，系统关闭动画时统一退化成 snap
 *    （[rememberReduceMotion]）。不在卡片里硬编码时长，否则无障碍开关一定会被漏掉。
 *
 * 文案全部经 [tr] 包裹；新增词条需要同步补到 EnglishUiText，否则英文界面会回落成中文。
 */

/** 进度条高度。8dp 在 20dp 卡片内边距里足够看清，又不会把卡片撑得比内容还高。 */
private val PaceBarHeight = 8.dp

/**
 * 同比条高度。10dp 的横条在卡片里读起来是「进度」，和「分类变化 / 按账户分布」一致；
 * 原来的 92dp 竖柱会在右侧空出一大片，卡片重心全压在左边。
 */
private val YoYTrackHeight = 10.dp

// ---------------------------------------------------------------------------
// 统一外壳
// ---------------------------------------------------------------------------

/**
 * 四张卡共用的外壳：白底卡片 + 20dp 内边距 + 统一标题。
 *
 * 标题用 [SectionHeader] 而不是手写 Text，是为了和「分类占比」等老卡片保持同一套
 * 字重与行高；四个入口都走这里，以后调卡片密度只需要改一处。
 */
@Composable
private fun InsightCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    WalletCardSurface(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(text = title)
            content()
        }
    }
}

// ---------------------------------------------------------------------------
// 1) 本月进度：时间过了多少 vs 预算花了多少
// ---------------------------------------------------------------------------

/**
 * 双轨进度卡：上层灰条是时间进度，下层彩条是消费进度。
 *
 * 只画消费进度是没有意义的 —— 月初花掉 60% 是失控，月末花掉 60% 是节制；
 * 两条并排，用户才能一眼回答「我是不是花得比时间快」。超速时消费条转成
 * [QingWarning]（和预算页的超支警示同色），不再用主色，避免「看起来一切正常」。
 *
 * @param pace 计算层算好的双轨比例，UI 不做任何日期/预算计算。
 * @param budgetCents 当月预算（分）。<= 0 表示未设置，此时只显示时间进度。
 */
@Composable
fun MonthPaceCard(
    pace: MonthPace,
    budgetCents: Long,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    val spendRatio = pace.spendRatio
    // 预算为 0 或计算层判定「未设置」都按未设置处理：没有分母就不该画消费进度，
    // 否则 0/0 会被画成 0%，看起来像「一分没花」。
    val hasBudget = spendRatio != null && budgetCents > 0L

    // 已花金额直接用计算层带出来的值。早期版本这里用 spendRatio × budgetCents 反推，
    // 会有 Float 尾数误差（虽在 1 分内），金额类展示不该存在任何凑数。
    val spentCents = pace.spentCents

    // 两条轨道都用 animateFloatAsState 从 0 铺开；消费条晚 60ms 起步，
    // 让「时间先走、花钱跟上」的因果在动效上也读得出来。
    // 关键：必须等卡片滚进视口才开始，否则用户在顶部时动画已经播完，
    // 滚到这里只剩静止终值，动效等于白做。
    val (revealModifier, revealed) = rememberViewportReveal()
    var timeStarted by remember(pace) { mutableStateOf(reduceMotion) }
    var spendStarted by remember(pace) { mutableStateOf(reduceMotion) }
    LaunchedEffect(pace, reduceMotion, revealed) {
        if (reduceMotion) {
            timeStarted = true
            spendStarted = true
            return@LaunchedEffect
        }
        if (!revealed) return@LaunchedEffect
        timeStarted = true
        delay(QingMotionTokens.durationStagger.toLong())
        spendStarted = true
    }

    val timeProgress by animateQingFloat(
        targetValue = if (timeStarted) pace.timeRatio.coerceIn(0f, 1f) else 0f,
        animationSpec = QingMotionTokens.barTween(reduceMotion),
        label = "monthPaceTime",
    )
    val spendProgress by animateQingFloat(
        // hasBudget 为 false 时目标恒为 0：轨道连底色都不该出现，更不该有动画。
        targetValue = if (spendStarted && hasBudget && spendRatio != null) {
            spendRatio.coerceIn(0f, 1f)
        } else {
            0f
        },
        animationSpec = QingMotionTokens.barTween(reduceMotion),
        label = "monthPaceSpend",
    )

    InsightCard(title = tr("本月进度"), modifier = modifier.then(revealModifier)) {
        val dayValueText = if (pace.totalDays > 0) {
            "${pace.elapsedDays} ${tr("天")} / ${pace.totalDays} ${tr("天")} · ${percentInt(pace.timeRatio)}"
        } else {
            // 非法月份键：计算层返回全零结构，这里不编造「0 天 / 0 天」的假进度。
            "—"
        }
        PaceBarRow(
            label = tr("已过"),
            valueText = dayValueText,
            progress = timeProgress,
            // 时间是不可变的自然进度，用灰色让它退到背景里，把注意力留给消费条。
            fill = QingTextSecondary.copy(alpha = 0.35f),
        )

        if (hasBudget && spendRatio != null) {
            PaceBarRow(
                label = tr("已花"),
                valueText = "${formatCny(spentCents)} / ${formatCny(budgetCents)} · ${percentInt(spendRatio)}",
                progress = spendProgress,
                fill = if (pace.overPace) QingWarning else QingPrimary,
            )
            if (pace.overPace) {
                Text(
                    text = tr("消费进度快于时间进度"),
                    style = MaterialTheme.typography.labelSmall,
                    color = QingWarning,
                    maxLines = 2,
                )
            }
        } else {
            // 未设预算时只保留时间条 + 一行提示，不画一条永远 0% 的假消费进度。
            Text(
                text = tr("未设置预算"),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
        }
    }
}

/**
 * 一行「标签 + 读数 + 进度条」。
 *
 * 进度值已经在调用方做过 0..1 的夹取：springSoft 有约 3% 过冲，直接把 >1 的值交给
 * fillMaxWidth 会画出轨道之外（不同 Compose 版本对越界 fraction 的处理还不一致）。
 */
@Composable
private fun PaceBarRow(
    label: String,
    valueText: String,
    progress: Float,
    fill: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = QingText,
                // 读数可能很长（「¥12,345.00 / ¥20,000.00 · 62%」），给它 weight
                // 才能在超大字号下压缩省略，而不是把左边的「已过 / 已花」挤出屏幕。
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(PaceBarHeight)
                .clip(RoundedCornerShape(QingRadiusTokens.radiusPill))
                // 轨道用页面已有的 QingSurfaceVariant：和「月度趋势」的条同色，
                // 不用更浅的 outlineVariant（7% 透明度在白卡上几乎看不见）。
                .background(QingSurfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(QingRadiusTokens.radiusPill))
                    .background(fill),
            ) {}
        }
    }
}

// ---------------------------------------------------------------------------
// 2) 环比拆解：这个月比上个月多花的钱，具体是哪几类涨出来的
// ---------------------------------------------------------------------------

/**
 * 瀑布条高度。
 *
 * 8dp 和「本月进度」的轨道同高：同一页里的条形只该有一种粗细，读起来才是同一套图表语言。
 * 再细（6dp）在 1dp 的零轴两侧会分不清左右半区，再粗就会盖过分类名。
 */
private val WaterfallBarHeight = 8.dp

/**
 * 分类名列宽。
 *
 * 76dp 刚好放得下四个汉字（bodySmall 约 13–14dp/字）。360dp 的手机扣掉页面 16dp 边距
 * 和卡片 20dp 内边距，内容宽约 288dp；再扣掉 76（分类）+ 88（金额）+ 20（两道 10dp
 * 间距），中间的发散条只剩约 104dp（每半区 52dp）—— 这已经是这张卡能接受的下限，
 * 两侧再宽一点，条就退化成看不出比例的色块了。
 */
private val WaterfallCategoryWidth = 76.dp

/** 金额列宽。88dp 放得下「−¥1,234.56」（labelMedium + tnum 约 76dp），一位都不省略。 */
private val WaterfallAmountWidth = 88.dp

/**
 * 环比拆解卡：把「本期 − 上期」的差额拆成各分类的贡献，用一条以零轴为中点的发散条表示。
 *
 * 为什么是发散条而不是普通横条：普通横条只能表达「这个分类本期花了多少」，要读出
 * 「它把总额推高/拉低了多少」还得心算。以中线为零轴、涨向右跌向左，正负贡献在同一条
 * 基线上对望，用户扫一眼就知道多出来的钱是谁贡献的、有没有被别的分类抵消。
 *
 * 为什么用 Row 而不是 Canvas：条必须裁在 8dp 轨道里、跟随深浅色主题、跟着字号缩放走，
 * 这些 Row + Box 天然就有；Canvas 里要自己算圆角、密度和左右半区，还得手写 RTL 镜像。
 *
 * 基准取 [WaterfallBreakdown.maxAbsDeltaCents] 而不是「本期总额」：瀑布图读的是贡献的
 * 相对大小，最大的那条应该占满半区；若按总额归一，最大的贡献通常也只有三成，所有条
 * 都短短的，主次就读不出来了。
 *
 * @param breakdown 计算层算好的差额拆解；行序由数据层给（已按 |delta| 降序），这里不再排。
 * @param previousLabel 上一期的名字。月视图是「2026-03」，年视图是「2025」——
 *   所以不写死「上月」，否则年视图会说错话。
 * @param currentLabel 本期的名字，同上。
 * @param isExpense true=支出（涨是坏事，红）/ false=收入（涨是好事，绿）。
 */
@Composable
fun WaterfallCard(
    breakdown: WaterfallBreakdown,
    previousLabel: String,
    currentLabel: String,
    isExpense: Boolean,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    // 和本页其它卡一样，滚进视口并且滚动停下来之后再长条：在页面上方时播完等于没播。
    val (revealModifier, revealed) = rememberViewportReveal()

    // 红绿的含义跟着「这笔钱是支出还是收入」翻面。写死在行里的话，用户切到收入视图
    // 会看到「收入涨了是红色」，语义直接反了。
    val riseColor = if (isExpense) QingExpense else QingIncome
    val fallColor = if (isExpense) QingIncome else QingExpense

    // 除零兜底：没有差额时所有条都停在中线，而不是 NaN 把整行画崩。
    val scaleCents = breakdown.maxAbsDeltaCents.coerceAtLeast(1L)
    val deltaRatio = breakdown.deltaRatio
    // 0.05% 以内按持平处理：浮点算出来的 0.004% 标成「↑0.0%」会让人以为哪里算错了。
    val isFlat = deltaRatio != null && abs(deltaRatio) < 0.0005f
    val totalColor = when {
        deltaRatio == null || isFlat -> QingTextSecondary
        breakdown.deltaCents > 0L -> riseColor
        breakdown.deltaCents < 0L -> fallColor
        else -> QingTextSecondary
    }

    InsightCard(title = tr("环比拆解"), modifier = modifier.then(revealModifier)) {
        // 顶部两期总额：并排而不是上下叠，是因为这张卡要回答的是「从 A 到 B 差了多少」，
        // 两个数放在同一视线高度上才能直接比。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PeriodTotal(
                label = previousLabel,
                cents = breakdown.previousTotalCents,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "→",
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
            PeriodTotal(
                label = currentLabel,
                cents = breakdown.currentTotalCents,
                modifier = Modifier.weight(1f),
            )
        }

        breakdown.rows.forEachIndexed { index, row ->
            WaterfallRowItem(
                row = row,
                scaleCents = scaleCents,
                riseColor = riseColor,
                fallColor = fallColor,
                index = index,
                revealed = revealed,
                reduceMotion = reduceMotion,
            )
        }

        // 底部合计。金额和百分比同色：它们是同一句话的两半（多花了多少 / 多了几个点），
        // 分开上色会让「+¥473.68」和「↑16.0%」看起来像两个互不相干的读数。
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            Text(
                text = tr("合计"),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
            AnimatedAmountText(
                targetCents = breakdown.deltaCents,
                style = MaterialTheme.typography.titleMedium,
                color = totalColor,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.End,
                // 合计等所有行都长完再滚：它是对上面每一条的汇总，先于明细出现会抢结论。
                startDelayMillis = StatsAmountStartDelayMs +
                    QingMotionTokens.staggerDelayMillis(breakdown.rows.size).toLong(),
                formatter = { signedCny(it) },
                // fill = false：金额短的时候不吃满剩余宽度，否则「 · ↑16.0%」会被推到最右，
                // 和金额之间裂开一大段空白。
                modifier = Modifier
                    .padding(start = 6.dp)
                    .weight(1f, fill = false),
            )
            if (deltaRatio != null) {
                val ratioText = if (isFlat) {
                    tr("持平")
                } else {
                    (if (deltaRatio > 0f) "↑" else "↓") + percentText(abs(deltaRatio))
                }
                Text(
                    text = " · $ratioText",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    color = totalColor,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 顶部一期的「标签 + 总额」。
 *
 * 标签和金额放在同一行而不是上下两行：卡片顶部只有这一处需要横向对比，
 * 拆成两行会把卡片撑高 20dp，而信息量没有增加。
 * 标签用 [Modifier.widthIn] 封顶 + 省略号：年视图传「2025」很短，月视图传
 * 「2026-03」也不长，但外部传什么我们管不了，必须有兜底，否则长标签会把金额挤没。
 */
@Composable
private fun PeriodTotal(
    label: String,
    cents: Long,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.Bottom) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = QingTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 64.dp),
        )
        AnimatedAmountText(
            targetCents = cents,
            style = MaterialTheme.typography.titleSmall,
            color = QingText,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            startDelayMillis = StatsAmountStartDelayMs,
            // weight 让金额拿到「这一侧剩下的全部宽度」，AutoSizeAmountText 会在
            // 放不下时缩字号而不是省略 —— 顶部两个总额是这张卡的前提，不能被截断。
            modifier = Modifier
                .padding(start = 4.dp)
                .weight(1f),
        )
    }
}

/**
 * 一行「分类名 → 发散条 → 带符号金额」。
 *
 * 金额不滚：一屏 6–8 行同时滚数字，既费帧又像老虎机，反而看不清哪一行变了；
 * 只有顶部两期总额和底部合计滚，中间这些行交给条的长短去表达。
 *
 * @param scaleCents 半区的满格基准（所有行共用，才能互相比较）。
 * @param index 行下标，只用来算错峰延迟。
 * @param revealed 卡片是否已滚进视口并停稳。
 */
@Composable
private fun WaterfallRowItem(
    row: WaterfallRow,
    scaleCents: Long,
    riseColor: Color,
    fallColor: Color,
    index: Int,
    revealed: Boolean,
    reduceMotion: Boolean,
) {
    val isRest = row.isRest
    val label = if (isRest) {
        // 「其余 N 类」：数据层把长尾并成一条，N 是被合并的分类数。
        // 这里必须说清 N，否则用户会以为剩下的钱只来自一个分类。
        tr("其余 %d 类").format(row.mergedCount)
    } else {
        // 数据层存的是分类 key（含自定义分类），到 UI 才换成显示名；
        // 未知 key 会原样返回，脏数据不会让整张卡崩掉。
        tr(categoryDisplayName(row.category))
    }

    val delta = row.deltaCents
    val targetFraction = (abs(delta).toFloat() / scaleCents.toFloat()).coerceIn(0f, 1f)

    // 每行自己等「视口 + 错峰」，而不是由卡片统一下发一个 started：
    // 这样同一份数据重算（比如切换月份再切回来）时，每行能各自重新播一遍。
    var started by remember(row) { mutableStateOf(reduceMotion) }
    LaunchedEffect(row, reduceMotion, revealed) {
        if (reduceMotion) {
            // 关掉动画时直接落到终值，不排队等延迟。
            started = true
            return@LaunchedEffect
        }
        if (!revealed) return@LaunchedEffect
        // 延迟里叠加 StatsAmountStartDelayMs：让这一行的条和卡片里其它金额
        // 同一个节拍起步，而不是卡片一露头就抢先长出来。
        delay((StatsAmountStartDelayMs + QingMotionTokens.staggerDelayMillis(index)).toLong())
        started = true
    }

    val fraction by animateQingFloat(
        targetValue = if (started) targetFraction else 0f,
        animationSpec = QingMotionTokens.barTween(reduceMotion),
        label = "waterfallBar$index",
    )

    val deltaColor = when {
        isRest -> QingTextSecondary
        delta > 0L -> riseColor
        delta < 0L -> fallColor
        else -> QingTextSecondary
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            // 合并行只是「剩下的」，字色退一档，避免它和真实分类抢同样的重量。
            color = if (isRest) QingTextSecondary else QingText,
            modifier = Modifier.width(WaterfallCategoryWidth),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        WaterfallDivergingBar(
            fraction = fraction,
            positive = delta >= 0L,
            riseColor = riseColor,
            fallColor = fallColor,
            modifier = Modifier.weight(1f),
        )
        // 行金额用 AutoSizeAmountText 而不是普通 Text：金额列固定 88dp，
        // 系统字号放大到 1.5x 时「−¥1,234.56」会超宽 —— 这个项目对金额的硬规矩是
        // 只缩字号、绝不省略，普通 Text 在这里会直接把最后一位裁掉。
        AutoSizeAmountText(
            text = signedCny(delta),
            style = MaterialTheme.typography.labelMedium,
            color = deltaColor,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.width(WaterfallAmountWidth),
        )
    }
}

/**
 * 发散条：左右两个等宽半区，中间 1dp 竖线是零轴。
 *
 * 左半区内容靠右（负值从零轴往左长），右半区内容靠左（正值往右长）——
 * 这样两条方向相反的数据不会互相盖住，也不会出现「负值也往右长」的误读。
 *
 * 填充只圆外侧一端：靠零轴那一侧若也做圆角，8dp 高的条在根部会露出一个月牙缺口，
 * 一条条排下来像断开的刻度。
 */
@Composable
private fun WaterfallDivergingBar(
    fraction: Float,
    positive: Boolean,
    riseColor: Color,
    fallColor: Color,
    modifier: Modifier = Modifier,
) {
    val fillColor = if (positive) riseColor else fallColor
    // 零轴用次字色的低透明度：它是一条参考线，不是数据本身，不能和红绿条一样实。
    val axisColor = QingTextSecondary.copy(alpha = 0.28f)
    val outerLeftShape = RoundedCornerShape(
        topStart = QingRadiusTokens.radiusPill,
        bottomStart = QingRadiusTokens.radiusPill,
    )
    val outerRightShape = RoundedCornerShape(
        topEnd = QingRadiusTokens.radiusPill,
        bottomEnd = QingRadiusTokens.radiusPill,
    )
    val f = fraction.coerceIn(0f, 1f)

    Row(
        modifier = modifier
            .height(WaterfallBarHeight)
            .clip(RoundedCornerShape(QingRadiusTokens.radiusPill))
            // 轨道用页面已有的 QingSurfaceVariant：和「本月进度 / 同比」的轨道同色。
            .background(QingSurfaceVariant),
    ) {
        Box(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(if (positive) 0f else f)
                    .fillMaxHeight()
                    .clip(outerLeftShape)
                    .background(fillColor),
            )
        }
        // 零轴画在两个 weight 之间而不是叠在轨道上：它固定 1dp，两侧半区再各自等分剩余宽度，
        // 无论卡片多宽，涨跌的起点都严格在中线上。
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(axisColor),
        )
        Box(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(if (positive) f else 0f)
                    .fillMaxHeight()
                    .clip(outerRightShape)
                    .background(fillColor),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 3) 消费频次
// ---------------------------------------------------------------------------

/**
 * 消费频次卡：一个大数字 + 一行日均/单笔均 + 一条装饰性折线。
 *
 * 金额相同，「一个月 3 笔大额」和「30 天每天 10 笔」是完全不同的消费习惯；
 * 这张卡把笔数放在最显眼的位置，让用户先看到「频率」再去看金额。
 *
 * 大数字用 [animateIntAsState] 而不是 AnimatedAmountText：这里显示的是笔数，
 * 没有货币符号也不需要按位数缩字号；用 [QingMotionTokens.kpiTween] 保证从 0 单调滚到终值，
 * 不会先冲过真实笔数再回落（记账 App 里读到「48 笔」结果实际 47 笔会被当成 bug）。
 */
@Composable
fun SpendRhythmCard(
    rhythm: SpendRhythm,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    // 同样等卡片进入视口再滚数字：这张卡在页面下半部分，组合时就播等于用户永远看不到。
    val (revealModifier, revealed) = rememberViewportReveal()
    var started by remember(rhythm) { mutableStateOf(reduceMotion) }
    LaunchedEffect(rhythm, reduceMotion, revealed) {
        // 只是把首帧的 0 翻成真实值：animateIntAsState 的初始值就是首次组合时的目标值，
        // 若直接传 txCount 则首帧即终值，根本没有滚动过程。
        if (reduceMotion || revealed) started = true
    }
    val count by animateQingInt(
        targetValue = if (started) rhythm.txCount else 0,
        animationSpec = QingMotionTokens.kpiTween(reduceMotion),
        label = "spendRhythmCount",
    )

    InsightCard(title = tr("消费频次"), modifier = modifier.then(revealModifier)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "$count",
                        style = QingTypeTokens.heroAmount,
                        color = QingText,
                        maxLines = 1,
                    )
                    Text(
                        text = tr("笔"),
                        style = MaterialTheme.typography.labelMedium,
                        color = QingTextSecondary,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                    )
                }
                // 拆成「静态标签 + 滚动金额」：大数字在滚，后面这枚均价若不动，
                // 同一行里会出现一动一静的割裂感。
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${tr("日均")} ${oneDecimal(rhythm.perDayCount)} ${tr("笔")} · ${tr("单笔均")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = QingTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AnimatedAmountText(
                        targetCents = rhythm.avgPerTxCents,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        color = QingTextSecondary,
                        startDelayMillis = StatsAmountStartDelayMs,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
            // 原来这里是一条由汇总值反推的装饰折线，形状是编的，看起来像随手画的噪音。
            // 换成真实读数：单日最多几笔。数据是真的，也填补了右侧空白。
            if (rhythm.peakDayCount > 0) {
                Column(
                    modifier = Modifier.padding(start = 12.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "${rhythm.peakDayCount}",
                        style = MaterialTheme.typography.titleLarge,
                        color = QingText,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = tr("单日最多"),
                        style = MaterialTheme.typography.labelSmall,
                        color = QingTextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 纯装饰的迷你折线：没有坐标轴、没有刻度、不参与任何读数。
 *
 * 为什么不是真实曲线：SpendRhythm 只有汇总值（笔数 / 活跃天数 / 日均 / 单笔均 /
 * 单日峰值），没有逐日序列，画不出真实的每日笔数走势 —— 数据层要补
 * `dailyTxCounts: List<Int>` 才能做到（见交付说明）。
 *
 * 为了不让它变成纯随机噪音，形状仍由两个真实信号驱动：
 * - 活跃天数 → 采样点密度（消费越分散，线越密）；
 * - 单日峰值 / 日均 → 起伏幅度（消费越集中，波峰越尖）。
 * 同一份数据每次画出来完全一样，不会出现「每次进页面曲线都不同」的假数据感。
 */

// ---------------------------------------------------------------------------
// 4) 同比
// ---------------------------------------------------------------------------

/**
 * 同比卡：今年实心柱 vs 去年虚线空心柱，右侧给出变化率。
 *
 * 环比会被「上个月有没有大促 / 有没有交房租」干扰；同比对齐 12 个月周期，
 * 更能看出真实趋势。去年虚线空心是刻意的：它只是参照物，不该和今年的实心柱
 * 抢同样的视觉重量。
 *
 * @param yoy 计算层算好的今年/去年金额；deltaRatio 为 null 表示去年同月没有数据。
 */
@Composable
fun YoYCard(
    yoy: YoYComparison,
    currentLabel: String,
    previousLabel: String,
    deltaCaption: String,
    modifier: Modifier = Modifier,
    /** 可选的参照系标签；为空时不显示切换片，保持原样。 */
    baselineOptions: List<String> = emptyList(),
    selectedBaseline: Int = 3,
    comparisonTitle: String = tr("同比"),
    isExpense: Boolean = true,
    onSelectBaseline: (Int) -> Unit = {},
) {
    val reduceMotion = rememberReduceMotion()
    // 两根条共用同一个基准，才能直接比长短；至少为 1 避免除零。
    val maxCents = maxOf(yoy.currentCents, yoy.lastYearCents, 1L)
    val currentFraction = yoy.currentCents.toFloat() / maxCents.toFloat()
    val lastYearFraction = yoy.lastYearCents.toFloat() / maxCents.toFloat()

    // 等卡片进入视口再长条，理由同其它卡：同比在页面底部，组合时就播等于永远看不到。
    val (revealModifier, revealed) = rememberViewportReveal()
    var started by remember(yoy) { mutableStateOf(reduceMotion) }
    LaunchedEffect(yoy, reduceMotion, revealed) {
        if (reduceMotion || revealed) started = true
    }
    val currentRise by animateQingFloat(
        targetValue = if (started) currentFraction else 0f,
        animationSpec = QingMotionTokens.barTween(reduceMotion),
        label = "yoyCurrentBar",
    )
    val lastYearRise by animateQingFloat(
        targetValue = if (started) lastYearFraction else 0f,
        animationSpec = QingMotionTokens.barTween(reduceMotion),
        label = "yoyLastYearBar",
    )

    val ratio = yoy.deltaRatio
    // ratio 是 Float?，先落成一个非空读数：下面既要比较正负又要取绝对值，
    // 用局部 val 就不依赖 when 分支里的智能转换，读起来也更直。
    val ratioValue = ratio ?: 0f
    // 0.05% 以内按持平处理：浮点算出来的 0.004% 标成「↑ 0.0%」会让人以为哪里算错了。
    val isFlat = ratio != null && abs(ratioValue) < 0.0005f
    val deltaLabel = when {
        ratio == null -> "—"
        isFlat -> tr("持平")
        else -> (if (ratioValue > 0f) "↑ " else "↓ ") + percentText(abs(ratioValue))
    }
    val deltaColor = when {
        ratio == null || isFlat -> QingTextSecondary
        ratioValue > 0f -> if (isExpense) QingExpense else QingIncome
        else -> if (isExpense) QingIncome else QingExpense
    }

    InsightCard(title = comparisonTitle, modifier = modifier.then(revealModifier)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 参照系切换放在最上面：同比的结论完全取决于跟谁比，
            // 不把「跟谁比」放在读数前面，数字就没有意义。
            if (baselineOptions.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    baselineOptions.forEachIndexed { index, label ->
                        val selected = index == selectedBaseline
                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .selectable(selected, role = Role.RadioButton) { onSelectBaseline(index) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) QingPrimaryDeep else QingTextSecondary,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (selected) QingMintSoft else Color.Transparent)
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
            // 横向对比条：和「分类变化 / 按账户分布」同一套读法，
            // 不再是两根竖柱撑在左边、右边空一大片。
            YoYRow(
                label = currentLabel,
                amountCents = yoy.currentCents,
                fraction = currentRise,
                emphasis = true,
            )
            YoYRow(
                label = previousLabel,
                amountCents = yoy.lastYearCents,
                fraction = lastYearRise,
                emphasis = false,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = deltaLabel,
                    // 缺失或为零的参照月只能标为不可比较，不能一律写成「去年无数据」。
                    style = if (ratio == null) {
                        MaterialTheme.typography.bodySmall
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    color = deltaColor,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = "  " + deltaCaption,
                    style = MaterialTheme.typography.labelSmall,
                    color = QingTextSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 一条横向同比条：标签 + 金额 + 占比条。
 *
 * 今年用实心主色、去年用 28% 透明度的同色：深浅区分主次，又不引入第二种颜色。
 * 原来的虚线描边在 10dp 高的细条上会糊成噪点，所以改成透明度区分。
 */
@Composable
private fun YoYRow(
    label: String,
    amountCents: Long,
    fraction: Float,
    emphasis: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            AnimatedAmountText(
                targetCents = amountCents,
                style = if (emphasis) {
                    MaterialTheme.typography.titleMedium
                } else {
                    MaterialTheme.typography.labelLarge
                },
                color = if (emphasis) QingText else QingTextSecondary,
                fontWeight = if (emphasis) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.End,
                startDelayMillis = StatsAmountStartDelayMs,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(YoYTrackHeight)
                .clip(RoundedCornerShape(QingRadiusTokens.radiusPill))
                .background(QingSurfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(QingRadiusTokens.radiusPill))
                    .background(
                        if (emphasis) QingPrimary else QingPrimary.copy(alpha = 0.28f),
                    ),
            ) {}
        }
    }
}

// ---------------------------------------------------------------------------
// 小工具（纯函数，不碰 Compose 状态）
// ---------------------------------------------------------------------------

/**
 * 涨跌幅文案。
 *
 * 新增分类（上期为 0）在数据层用 [CATEGORY_SHIFT_NEW_RATIO] = Float.MAX_VALUE 表示，
 * 直接格式化会得到「↑ 340282346638528860000000000000000000000.0%」，所以先看
 * [CategoryShift.isNewCategory] 改成「新增」。
 */

/**
 * 带符号金额：+¥320.00 / −¥120.00。
 *
 * 正号必须显式补上：瀑布图读的是「推动方向」，只靠颜色区分，色弱用户就只剩一串
 * 看不出正负的数字。负号用 U+2212（真减号）而不是连字符 —— 连字符在等宽数字里
 * 比减号窄，同一列金额会参差不齐；这也和 [formatSignedCny] 保持同一个符号。
 */
private fun signedCny(cents: Long): String = when {
    cents > 0L -> "+" + formatCny(cents)
    cents < 0L -> "−" + formatCny(abs(cents))
    else -> formatCny(0L)
}

/** 百分比：<100% 保留一位小数，>=100% 取整，避免「↑ 1234.5%」把行撑爆。 */
private fun percentText(fraction: Float): String =
    if (abs(fraction) >= 1f) {
        String.format(Locale.CHINA, "%.0f%%", abs(fraction) * 100f)
    } else {
        String.format(Locale.CHINA, "%.1f%%", abs(fraction) * 100f)
    }

/** 进度百分比（整数）。超过 100% 照实显示：超支 12% 本身就是用户最该看到的信息。 */
private fun percentInt(fraction: Float): String =
    "${(fraction * 100f).roundToInt()}%"

private fun oneDecimal(value: Float): String = String.format(Locale.CHINA, "%.1f", value)

