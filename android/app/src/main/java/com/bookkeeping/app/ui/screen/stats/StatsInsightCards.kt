package com.bookkeeping.app.ui.screen.stats

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import com.bookkeeping.app.data.local.entity.TransactionCategory
import com.bookkeeping.app.i18n.tr
import com.bookkeeping.app.ui.components.AutoSizeAmountText
import com.bookkeeping.app.ui.components.SectionHeader
import com.bookkeeping.app.ui.components.WalletCardSurface
import com.bookkeeping.app.ui.components.formatCny
import com.bookkeeping.app.ui.motion.QingMotion
import com.bookkeeping.app.ui.theme.QingExpense
import com.bookkeeping.app.ui.theme.QingIncome
import com.bookkeeping.app.ui.theme.QingPrimary
import com.bookkeeping.app.ui.theme.QingRadiusTokens
import com.bookkeeping.app.ui.theme.QingSurfaceVariant
import com.bookkeeping.app.ui.theme.QingText
import com.bookkeeping.app.ui.theme.QingTextSecondary
import com.bookkeeping.app.ui.theme.QingTypeTokens
import com.bookkeeping.app.ui.theme.QingWarning
import com.bookkeeping.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 统计页四张「数据洞察」卡片：本月进度 / 分类变化 / 消费频次 / 同比。
 *
 * 改这个文件前先看三条约定：
 *
 * 1. 计算全部在 StatsInsights.kt 里完成，这里只负责把算好的数据类画出来。
 *    卡片内部没有业务公式（唯一的换算见 [MonthPaceCard] 的注释），因此计算层的单测
 *    覆盖到什么，卡片显示的值就可信到什么。任何「顺手在 UI 里算一下」的改动都会让
 *    单测覆盖不到用户真正看到的数字。
 *
 * 2. 卡片外壳统一走 [WalletCardSurface]（统计页现有卡片都用它）。圆角、描边、
 *    深色模式顶部高光由它提供，这里不另写 Card/Surface —— 否则四张新卡和页面上的
 *    老卡会在深浅色切换时慢慢长得不一样。
 *
 * 3. 动效参数只从 [QingMotion] 取，系统关闭动画时统一退化成 snap
 *    （[rememberReduceMotion]）。不在卡片里硬编码时长，否则无障碍开关一定会被漏掉。
 *
 * 文案全部经 [tr] 包裹；新增词条需要同步补到 EnglishUiText，否则英文界面会回落成中文。
 */

/** 进度条高度。8dp 在 20dp 卡片内边距里足够看清，又不会把卡片撑得比内容还高。 */
private val PaceBarHeight = 8.dp

/** 分类条更细：它只是辅助读数，主角是上面的分类名和金额。 */
private val ShiftBarHeight = 6.dp

/** 同比柱高度。92dp 让「今年 / 去年」的高低差一眼可见，又不至于把卡片拉成一整屏。 */
private val YoYBarHeight = 92.dp

/** 同比柱宽度。比高度窄很多，读起来才像「柱」而不是「块」。 */
private val YoYBarWidth = 30.dp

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
        delay(QingMotion.durationStagger.toLong())
        spendStarted = true
    }

    val timeProgress by animateFloatAsState(
        targetValue = if (timeStarted) pace.timeRatio.coerceIn(0f, 1f) else 0f,
        animationSpec = QingMotion.springSoft.spec(reduceMotion),
        label = "monthPaceTime",
    )
    val spendProgress by animateFloatAsState(
        // hasBudget 为 false 时目标恒为 0：轨道连底色都不该出现，更不该有动画。
        targetValue = if (spendStarted && hasBudget && spendRatio != null) {
            spendRatio.coerceIn(0f, 1f)
        } else {
            0f
        },
        animationSpec = QingMotion.springSoft.spec(reduceMotion),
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
// 2) 分类变化榜
// ---------------------------------------------------------------------------

/**
 * 分类变化榜：每行「分类名 + 本期金额 + 涨跌幅」，条长按本期金额占榜首的比例。
 *
 * 标题用「分类变化」而不是「分类环比」：计算层接收的是 current / previous 两期，
 * 上一期在月视图是上月、年视图是去年（StatsViewModel.previousCategoryStats），
 * 写死「环比」在年视图里会说错话。
 *
 * 排序完全信任数据层（已按 |deltaRatio| 降序），这里不再 sort：
 * 两处各排一次，迟早会出现「列表顺序和计算层单测不一致」的怪问题。
 *
 * @param shifts 计算层过滤并排序后的变动列表；空列表时整张卡片不渲染。
 */
@Composable
fun CategoryShiftCard(
    shifts: List<CategoryShift>,
    modifier: Modifier = Modifier,
) {
    // 空榜单不占位：没有明显变化时页面应该更短，而不是留一张写着「暂无数据」的卡。
    if (shifts.isEmpty()) return

    // 条长基准取本期金额的最大值（不是变化幅度），这样条长表达的是「这个分类现在多大」，
    // 百分比表达的是「涨跌多猛」，两个维度分开读不会互相干扰。
    val maxCurrentCents = remember(shifts) {
        shifts.maxOfOrNull { it.currentCents }?.coerceAtLeast(1L) ?: 1L
    }

    // 整张卡进入视口后才开始逐条生长；每条再各自错峰，
    // 避免用户在页面上方时这一串已经全部长完。
    val (revealModifier, revealed) = rememberViewportReveal()

    InsightCard(title = tr("分类变化"), modifier = modifier.then(revealModifier)) {
        shifts.forEachIndexed { index, shift ->
            CategoryShiftRow(
                shift = shift,
                maxCurrentCents = maxCurrentCents,
                index = index,
                revealed = revealed,
            )
        }
    }
}

@Composable
private fun CategoryShiftRow(
    shift: CategoryShift,
    maxCurrentCents: Long,
    index: Int,
    revealed: Boolean,
) {
    val reduceMotion = rememberReduceMotion()
    // 每条延迟 index * 60ms：一屏 5 条合计多花 240ms，看得出一条条长出来，
    // 又不至于最后一条等太久。
    var started by remember(shift) { mutableStateOf(reduceMotion) }
    LaunchedEffect(shift, reduceMotion, revealed) {
        if (reduceMotion) {
            started = true
            return@LaunchedEffect
        }
        if (!revealed) return@LaunchedEffect
        delay(QingMotion.staggerDelayMillis(index).toLong())
        started = true
    }

    val fraction by animateFloatAsState(
        targetValue = if (started) {
            (shift.currentCents.toFloat() / maxCurrentCents.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        },
        animationSpec = QingMotion.springSoft.spec(reduceMotion),
        label = "categoryShiftBar$index",
    )

    // 分类名以枚举名（"FOOD"）存在数据类里，UI 才转成枚举取中文名；
    // 未知值兜底到 OTHER，脏数据不会让整张卡崩掉。
    val category = remember(shift.category) { categoryOf(shift.category) }
    val deltaUp = shift.deltaCents >= 0L
    // 支出上涨是坏事 → 红；下降是好事 → 绿。和 AnimatedTrendBadge 同一套语义，
    // 不另造红绿，否则同一个「涨」在两处会显示成两种颜色。
    val deltaColor = if (deltaUp) QingExpense else QingIncome

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = tr(category.displayName),
                style = MaterialTheme.typography.bodyMedium,
                color = QingText,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AutoSizeAmountText(
                text = formatCny(shift.currentCents),
                style = MaterialTheme.typography.labelMedium,
                color = QingText,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 68.dp, max = 92.dp),
            )
            Text(
                text = deltaText(shift),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = deltaColor,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(56.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ShiftBarHeight)
                .clip(RoundedCornerShape(QingRadiusTokens.radiusPill))
                // 轨道用页面已有的 QingSurfaceVariant：和「月度趋势」的条同色，
                // 不用更浅的 outlineVariant（7% 透明度在白卡上几乎看不见）。
                .background(QingSurfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    // springSoft 会过冲约 3%，条长也要夹在 0..1，否则会画出轨道右边缘。
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(QingRadiusTokens.radiusPill))
                    // 用分类固定色：和饼图、图例、账单里的分类图标是同一份映射，
                    // 用户扫一眼颜色就知道是哪一类，不必逐行读字。
                    .background(categoryColor(category)),
            ) {}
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
 * 没有货币符号也不需要按位数缩字号；用 [QingMotion.kpiTween] 保证从 0 单调滚到终值，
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
    val count by animateIntAsState(
        targetValue = if (started) rhythm.txCount else 0,
        animationSpec = QingMotion.kpiTween(reduceMotion),
        label = "spendRhythmCount",
    )

    val subLine = "${tr("日均")} ${oneDecimal(rhythm.perDayCount)} ${tr("笔")} · " +
        "${tr("单笔均")} ${formatCny(rhythm.avgPerTxCents)}"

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
                Text(
                    text = subLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RhythmSparkline(
                rhythm = rhythm,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .size(width = 92.dp, height = 44.dp),
            )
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
@Composable
private fun RhythmSparkline(
    rhythm: SpendRhythm,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = rememberReduceMotion()
    var started by remember(rhythm) { mutableStateOf(reduceMotion) }
    LaunchedEffect(rhythm, reduceMotion) {
        started = true
    }
    val drawProgress by animateFloatAsState(
        targetValue = if (started) 1f else 0f,
        animationSpec = QingMotion.springSoft.spec(reduceMotion),
        label = "rhythmSparkline",
    )

    // 颜色必须在组合作用域里取：Canvas 的 draw lambda 不是 @Composable，
    // 在里面直接读 QingPrimary 编译不过。
    val hasData = rhythm.txCount > 0
    val lineColor = if (hasData) QingPrimary else QingTextSecondary.copy(alpha = 0.35f)
    val heights = remember(rhythm) {
        if (hasData) rhythmSparkHeights(rhythm) else List(8) { 0.5f }
    }

    Canvas(modifier = modifier) {
        if (heights.size < 2) return@Canvas
        val stepX = size.width / (heights.size - 1).toFloat()
        val path = Path()
        heights.forEachIndexed { index, height ->
            val x = index * stepX
            // height 是「有多高」，画布 y 轴向下，所以要翻转。
            val y = size.height * (1f - height)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        // 从左往右揭开，和卡片里其它元素的入场方向一致；clipRect 比逐个点插值便宜。
        clipRect(right = size.width * drawProgress.coerceIn(0f, 1f)) {
            drawPath(
                path = path,
                color = lineColor,
                style = Stroke(
                    width = 1.6.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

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
) {
    val reduceMotion = rememberReduceMotion()
    // 两根柱共用同一个基准，才能直接比高低；至少为 1 避免除零。
    val maxCents = maxOf(yoy.currentCents, yoy.lastYearCents, 1L)
    val currentFraction = yoy.currentCents.toFloat() / maxCents.toFloat()
    val lastYearFraction = yoy.lastYearCents.toFloat() / maxCents.toFloat()

    // 等卡片进入视口再升柱，理由同其他卡：同比在页面最底部，组合时就播等于永远看不到。
    val (revealModifier, revealed) = rememberViewportReveal()
    var started by remember(yoy) { mutableStateOf(reduceMotion) }
    LaunchedEffect(yoy, reduceMotion, revealed) {
        if (reduceMotion || revealed) started = true
    }
    val currentRise by animateFloatAsState(
        targetValue = if (started) currentFraction else 0f,
        animationSpec = QingMotion.springSoft.spec(reduceMotion),
        label = "yoyCurrentBar",
    )
    val lastYearRise by animateFloatAsState(
        targetValue = if (started) lastYearFraction else 0f,
        animationSpec = QingMotion.springSoft.spec(reduceMotion),
        label = "yoyLastYearBar",
    )

    val ratio = yoy.deltaRatio
    // ratio 是 Float?，先落成一个非空读数：下面既要比较正负又要取绝对值，
    // 用局部 val 就不依赖 when 分支里的智能转换，读起来也更直。
    val ratioValue = ratio ?: 0f
    // 0.05% 以内按持平处理：浮点算出来的 0.004% 标成「↑ 0.0%」会让人以为哪里算错了。
    val isFlat = ratio != null && abs(ratioValue) < 0.0005f
    val deltaLabel = when {
        ratio == null -> tr("去年无数据")
        isFlat -> tr("持平")
        else -> (if (ratioValue > 0f) "↑ " else "↓ ") + percentText(abs(ratioValue))
    }
    val deltaColor = when {
        ratio == null || isFlat -> QingTextSecondary
        ratioValue > 0f -> QingExpense
        else -> QingIncome
    }

    InsightCard(title = tr("同比"), modifier = modifier.then(revealModifier)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            YoYBar(
                label = currentLabel,
                amountText = formatCny(yoy.currentCents),
                fraction = currentRise,
                solid = true,
            )
            YoYBar(
                label = previousLabel,
                amountText = formatCny(yoy.lastYearCents),
                fraction = lastYearRise,
                solid = false,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 2.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = deltaLabel,
                    // 「去年无数据」是一句说明而不是一个指标，用小一号的字，
                    // 免得它和真正的变化率一样抢眼。
                    style = if (ratio == null) {
                        MaterialTheme.typography.bodySmall
                    } else {
                        MaterialTheme.typography.titleLarge
                    },
                    color = deltaColor,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                    maxLines = 2,
                )
                Text(
                    text = deltaCaption,
                    style = MaterialTheme.typography.labelSmall,
                    color = QingTextSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 单根同比柱 + 金额 + 年份标签。
 *
 * 空心柱用虚线描边而不是浅色填充：虚线在深浅色主题下都能读出「这是参照，
 * 不是本期数据」，也不需要再定义一个只在深色模式正确的浅色。
 */
@Composable
private fun YoYBar(
    label: String,
    amountText: String,
    fraction: Float,
    solid: Boolean,
    modifier: Modifier = Modifier,
) {
    val solidColor = QingPrimary
    val outlineColor = QingTextSecondary
    val barShape = RoundedCornerShape(QingRadiusTokens.radiusBadge)

    Column(
        modifier = modifier.width(72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(YoYBarHeight),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val barModifier = Modifier
                .width(YoYBarWidth)
                .fillMaxHeight(fraction.coerceIn(0f, 1f))
                .clip(barShape)
            if (solid) {
                Box(modifier = barModifier.background(solidColor)) {}
            } else {
                Box(
                    modifier = barModifier.drawBehind {
                        // 尺寸为 0 时（动画起点 / 去年无数据）不画，否则 Stroke 会在
                        // 0x0 的矩形上留下一个点。
                        if (size.width <= 0f || size.height <= 0f) return@drawBehind
                        val strokeWidth = 1.5.dp.toPx()
                        drawRoundRect(
                            color = outlineColor,
                            topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f),
                            size = Size(size.width - strokeWidth, size.height - strokeWidth),
                            cornerRadius = CornerRadius(QingRadiusTokens.radiusBadge.toPx()),
                            style = Stroke(
                                width = strokeWidth,
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(5.dp.toPx(), 4.dp.toPx()),
                                ),
                            ),
                        )
                    },
                ) {}
            }
        }
        AutoSizeAmountText(
            text = amountText,
            style = MaterialTheme.typography.labelSmall,
            color = QingText,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            minimumSizeSp = 9f,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = QingTextSecondary,
            maxLines = 1,
        )
    }
}

// ---------------------------------------------------------------------------
// 小工具（纯函数，不碰 Compose 状态）
// ---------------------------------------------------------------------------

/** 稳定枚举名 → 分类枚举。脏数据兜底到 OTHER，和项目里其它 valueOf 的用法一致。 */
private fun categoryOf(stableName: String): TransactionCategory =
    runCatching { TransactionCategory.valueOf(stableName) }.getOrDefault(TransactionCategory.OTHER)

/**
 * 涨跌幅文案。
 *
 * 新增分类（上期为 0）在数据层用 [CATEGORY_SHIFT_NEW_RATIO] = Float.MAX_VALUE 表示，
 * 直接格式化会得到「↑ 340282346638528860000000000000000000000.0%」，所以先看
 * [CategoryShift.isNewCategory] 改成「新增」。
 */
private fun deltaText(shift: CategoryShift): String = when {
    shift.isNewCategory -> tr("新增")
    shift.deltaCents >= 0L -> "↑ " + percentText(abs(shift.deltaRatio))
    else -> "↓ " + percentText(abs(shift.deltaRatio))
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

/**
 * 装饰折线的采样高度（0..1），形状由真实汇总值驱动，见 [RhythmSparkline] 的注释。
 * 两个不同频率的正弦叠加，得到不规则但完全确定的波形。
 */
private fun rhythmSparkHeights(rhythm: SpendRhythm): List<Float> {
    val pointCount = rhythm.activeDays.coerceIn(8, 24)
    val burstRatio = if (rhythm.perDayCount > 0f) {
        rhythm.peakDayCount / rhythm.perDayCount
    } else {
        1f
    }
    val amplitude = 0.10f + 0.18f * (burstRatio.coerceIn(1f, 3f) - 1f)
    return List(pointCount) { index ->
        val t = index.toFloat()
        val wave = 0.65f * sin(t * 0.85f) + 0.35f * sin(t * 2.15f + 1.1f)
        (0.5f + amplitude * wave).coerceIn(0.06f, 0.94f)
    }
}
