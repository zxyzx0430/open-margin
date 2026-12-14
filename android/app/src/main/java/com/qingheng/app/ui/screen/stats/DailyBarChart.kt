package com.qingheng.app.ui.screen.stats

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import com.qingheng.app.ui.theme.QingMotionTokens
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.formatCny
import com.qingheng.app.ui.theme.QingMint
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryDeep
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.qingAnimateTo
import com.qingheng.app.ui.theme.rememberReduceMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 每日趋势的呈现方式：柱状看「哪天有峰值」，折线看「整月的起伏形状」。 */
enum class DailyChartStyle { BARS, LINE }

/**
 * Rounded daily bar chart with a tappable day tooltip. The default selection
 * is the highest day so the card shows useful context without interaction.
 *
 * 入场动画：整张图只用一个 [Animatable] 当时钟（0 → 入场总毫秒），每根柱子按
 * `index * 60ms` 的错峰延迟去取自己的弹簧进度，因此 31 根柱子也只有 1 个动画
 * 对象，且每根都是真实的欠阻尼弹簧（轻微过冲）。时钟只在 draw 阶段读取，
 * 动画期间只触发重绘、不触发重组。
 */
@Composable
fun DailyBarChart(
    dailyTotals: List<DailyTotal>,
    monthKey: String,
    dayText: (Int) -> String,
    selectedDay: Int,
    onSelectDay: (Int) -> Unit,
    trendLabel: String,
    averageLabel: String,
    modifier: Modifier = Modifier,
    barColor: Color = QingMint,
    selectedColor: Color = QingPrimary,
    // 上层卡片已有的「日均」（按统计区间口径）。默认 null 表示没人传，此时用本图
    // 自己的每日合计估算（总额 / 天数），保证只改这个文件也能画出均值线；
    // 上层若要跟汇总卡完全同口径，只需补一个具名参数，不必改签名以外的任何东西。
    dailyAverageCents: Long? = null,
    /** 呈现方式；默认柱状图，折线图由用户在卡片右上角切换。 */
    style: DailyChartStyle = DailyChartStyle.BARS,
    /**
     * 哪些刻度要写字。日视图是 1/5/10…，月视图是奇数月——
     * 12 个月全写会在 360dp 上挤成一排，靠这个谓词区分，不必复制整张图。
     */
    labelEvery: (Int) -> Boolean = { day -> day == 1 || day % 5 == 0 },
) {
    if (dailyTotals.isEmpty()) return

    val maxCents = dailyTotals.maxOfOrNull { it.totalCents }?.coerceAtLeast(1L) ?: 1L
    // 唯一点击入口；画布和账单入口都使用由上层保存的日期。
    val latestOnSelectDay by rememberUpdatedState(onSelectDay)
    val labelColor = QingTextSecondary
    val tooltipColor = QingPrimaryDeep
    val tooltipTextColor = QingSurface
    // 折线圆点的描边色。QingSurface 是 @Composable getter，只能在组合期取，
    // 一旦进了 Canvas 的 DrawScope 就取不到了。
    val dotRingColor = QingSurface
    val maxDay = dailyTotals.maxByOrNull { it.totalCents }
    // 日均：优先用上层给的口径，没给就用本图数据估算（与月度汇总「总额/当月天数」一致）
    val averageCents = dailyAverageCents
        ?: (dailyTotals.sumOf { it.totalCents } / dailyTotals.size.coerceAtLeast(1))
    // 文案在组合期算好：draw 每秒跑 60 次，别在 Canvas 里反复 String.format / 拼串
    val averageText = "$averageLabel ${formatCny(averageCents)}"
    val peakIndex = dailyTotals.indices.maxByOrNull { dailyTotals[it].totalCents } ?: -1
    val peakText = dailyTotals.getOrNull(peakIndex)
        ?.takeIf { it.totalCents > 0L }
        ?.let { formatCny(it.totalCents) }
    val selectedItem = dailyTotals.firstOrNull { it.day == selectedDay }
    val selectedIndex = if (selectedItem == null) -1 else dailyTotals.indexOf(selectedItem)
    val tooltipText = selectedItem?.let { "${dayText(it.day)} ${formatCny(it.totalCents)}" }
    val chartDescription = listOfNotNull(
        trendLabel,
        maxDay?.takeIf { it.totalCents > 0L }?.let {
            tr("最高") + " " + dayText(it.day) + " " + formatCny(it.totalCents)
        },
        averageText,
        tooltipText,
    ).joinToString(", ")

    // 画笔与虚线样式提到 draw 外面，避免每帧在 Canvas 里 new Paint / new PathEffect。
    // 颜色随主题变化，所以在 draw 里赋值（写入字段不分配对象）。
    val density = LocalDensity.current
    val dayPaint = remember(density) {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            textSize = with(density) { 9.sp.toPx() }
        }
    }
    val tooltipPaint = remember(density) {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.LEFT
            textSize = with(density) { 10.sp.toPx() }
        }
    }
    val peakPaint = remember(density) {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.LEFT
            textSize = with(density) { 10.sp.toPx() }
        }
    }
    val dashEffect = remember(density) {
        PathEffect.dashPathEffect(
            floatArrayOf(with(density) { 5.dp.toPx() }, with(density) { 4.dp.toPx() }),
        )
    }

    // 入场时钟：总时长 = 最后一根柱子的延迟 + 弹簧稳定时间。
    // 用 tween(Linear) 当时钟而不是 spring，是为了让「每根柱子各自的弹簧」
    // 能按真实毫秒错峰；进度曲线的弹性由 springProgress() 逐柱计算。
    // 与洞察卡片一致：滚动到视口内才开始，否则用户在页面上方时柱子已经长完，
    // 滚下来只看到一张静止的图。
    val (revealModifier, revealed) = rememberViewportReveal()
    val reduceMotion = rememberReduceMotion()
    val entranceMs = (dailyTotals.size - 1).coerceAtLeast(0) * BAR_STAGGER_MS + SPRING_SETTLE_MS
    val clock = remember { Animatable(0f) }
    LaunchedEffect(dailyTotals, entranceMs, revealed, reduceMotion) {
        if (!revealed) return@LaunchedEffect
        // 关掉动画时把时钟直接拨到终点：所有柱子按同一个值求一次几何就画完。
        if (reduceMotion) {
            clock.snapTo(entranceMs)
            return@LaunchedEffect
        }
        clock.snapTo(0f)
        clock.qingAnimateTo(
            targetValue = entranceMs,
            animationSpec = QingMotionTokens.clockSpec(entranceMs.toInt().coerceAtLeast(1)),
            reduceMotion = false,
        )
    }

    Spacer(
        modifier = modifier
            .then(revealModifier)
            .fillMaxWidth()
            .height(190.dp)
            .semantics { contentDescription = chartDescription }
            .pointerInput(dailyTotals, monthKey) {
                detectTapGestures { position ->
                    val leftPad = 4.dp.toPx()
                    val rightPad = 4.dp.toPx()
                    val chartWidth = size.width.toFloat() - leftPad - rightPad
                    if (chartWidth <= 0f || dailyTotals.isEmpty()) return@detectTapGestures
                    val slot = chartWidth / dailyTotals.size
                    val index = ((position.x - leftPad) / slot).toInt()
                        .coerceIn(0, dailyTotals.lastIndex)
                    if (position.x >= leftPad && position.x <= leftPad + chartWidth) {
                        latestOnSelectDay(dailyTotals[index].day)
                    }
                }
            }
            .drawWithCache {
                val leftPad = 4.dp.toPx()
                val rightPad = 4.dp.toPx()
                val topPad = 36.dp.toPx()
                val bottomPad = 18.dp.toPx()
                val chartWidth = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                val chartHeight = (size.height - topPad - bottomPad).coerceAtLeast(1f)
                val slot = chartWidth / dailyTotals.size
                val barWidth = (slot * 0.62f).coerceAtLeast(2f)

                // 均值线先画，柱子在它上面覆盖过去——虚线压着柱子会显得脏
                val averageRatio = (averageCents.toFloat() / maxCents.toFloat()).coerceIn(0f, 1f)
                val averageY = topPad + chartHeight * (1f - averageRatio)
                val tickLabels = dailyTotals.map { item ->
                    item.day.takeIf(labelEvery)?.toString()
                }
                val peakTextWidth = peakText?.let { peakPaint.measureText(it) } ?: 0f
                val tooltipTextWidth = tooltipText?.let { tooltipPaint.measureText(it) } ?: 0f
                val baseY = topPad + chartHeight
                val points = if (style == DailyChartStyle.LINE) {
                    dailyTotals.mapIndexed { index, item ->
                        val ratio = (item.totalCents.toFloat() / maxCents.toFloat()).coerceIn(0f, 1f)
                        Offset(leftPad + index * slot + slot / 2f, baseY - ratio * chartHeight)
                    }
                } else {
                    emptyList()
                }
                val linePath = if (points.size >= 2) {
                    Path().apply {
                        moveTo(points.first().x, points.first().y)
                        for (i in 1 until points.size) {
                            val prev = points[i - 1]
                            val cur = points[i]
                            val midX = (prev.x + cur.x) / 2f
                            cubicTo(midX, prev.y, midX, cur.y, cur.x, cur.y)
                        }
                    }
                } else {
                    null
                }
                val areaPath = linePath?.let { line ->
                    Path().apply {
                        addPath(line)
                        lineTo(points.last().x, baseY)
                        lineTo(points.first().x, baseY)
                        close()
                    }
                }
                val areaBrush = linePath?.let {
                    Brush.verticalGradient(
                        colors = listOf(selectedColor.copy(alpha = 0.20f), Color.Transparent),
                        startY = topPad,
                        endY = baseY,
                    )
                }
                val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                dayPaint.color = labelColor.toArgb()

                onDrawBehind {
                    val elapsedMs = clock.value
                    // 柱子长到一半再淡入，避免一开场就有一条横线悬在空白图里
                    val overlayAlpha = ((elapsedMs - entranceMs * 0.30f) / 320f).coerceIn(0f, 1f)
                    // 柱状图：均值线先画，柱子覆盖上去；折线图：面积会把线糊住，所以留到面积之后画。
                    if (style == DailyChartStyle.BARS && averageCents > 0L && overlayAlpha > 0f) {
                        drawLine(
                            color = labelColor.copy(alpha = 0.55f * overlayAlpha),
                            start = Offset(leftPad, averageY),
                            end = Offset(size.width - rightPad, averageY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect,
                        )
                    }

                    if (linePath != null && areaPath != null && areaBrush != null) {
                        val reveal = (elapsedMs / (entranceMs * 0.85f)).coerceIn(0f, 1f)
                        val revealRight = leftPad + chartWidth * reveal
                        clipRect(left = 0f, top = 0f, right = revealRight, bottom = size.height) {
                            drawPath(path = areaPath, brush = areaBrush)
                            if (averageCents > 0L && overlayAlpha > 0f) {
                                drawLine(
                                    color = labelColor.copy(alpha = 0.55f * overlayAlpha),
                                    start = Offset(leftPad, averageY),
                                    end = Offset(size.width - rightPad, averageY),
                                    strokeWidth = 1.dp.toPx(),
                                    pathEffect = dashEffect,
                                )
                            }
                            drawPath(
                                path = linePath,
                                color = selectedColor,
                                style = lineStroke,
                            )
                        }
                        // 只在有支出的日子画点，且只画在已经揭开的部分，避免满屏圆点
                        dailyTotals.forEachIndexed { index, item ->
                            if (item.totalCents > 0L) {
                                val p = points[index]
                                if (p.x <= revealRight) {
                                    val isSelected = item.day == selectedDay
                                    drawCircle(
                                        color = if (isSelected) selectedColor else dotRingColor,
                                        radius = if (isSelected) 3.4.dp.toPx() else 1.8.dp.toPx(),
                                        center = p,
                                    )
                                    if (!isSelected) {
                                        drawCircle(color = selectedColor, radius = 1.dp.toPx(), center = p)
                                    }
                                }
                            }
                        }
                    }

                    dailyTotals.forEachIndexed { index, item ->
                        val x = leftPad + index * slot + (slot - barWidth) / 2f
                        if (style == DailyChartStyle.BARS) {
                            val ratio = item.totalCents.toFloat() / maxCents.toFloat()
                            val targetHeight = (ratio * chartHeight).coerceAtLeast(
                                if (item.totalCents > 0L) 2.dp.toPx() else 0f,
                            )
                            // 错峰窗口：第 index 根在 index*60ms 之前进度恒为 0，之后走自己的弹簧曲线。
                            // 弹簧会过冲到 ~1.08，所以柱子会先「弹过头」再落回目标高度。
                            val grow = springProgress(elapsedMs - index * BAR_STAGGER_MS)
                            val barHeight = targetHeight * grow
                            val top = topPad + chartHeight - barHeight
                            if (barHeight > 0.01f) {
                                // 圆角上限收到 3dp：原来 6dp 会把「¥3 这种小额天」画成一颗颗圆点，
                                // 满屏像撒了芝麻。矮柱再压到 1dp，看起来是刻度线而不是珠子。
                                val maxRadius = if (barHeight < 3.dp.toPx()) 1.dp.toPx() else 3.dp.toPx()
                                val radius = min(maxRadius, min(barWidth / 2f, barHeight / 2f))
                                drawRoundRect(
                                    color = if (item.day == selectedDay) selectedColor else barColor,
                                    topLeft = Offset(x, top),
                                    size = Size(barWidth, barHeight),
                                    cornerRadius = CornerRadius(radius, radius),
                                )
                            }
                        }
                        val tickLabel = tickLabels[index]
                        if (tickLabel != null) {
                            drawContext.canvas.nativeCanvas.drawText(
                                tickLabel,
                                x + barWidth / 2f,
                                size.height - 2.dp.toPx(),
                                dayPaint,
                            )
                        }
                    }

                    // 均值只保留虚线，不再在线上画文字：卡片右上角已经有「日均 ¥x」的胶囊，
                    // 两处同值时既是重复，线尾的文字又会压在靠右的柱子上糊成一团。

                    // 峰值标注：只有最高那根柱子标金额，不需要点击就能看到。
                    // 和选中药丸重叠时让位——药丸本来就写着同一天的金额，两条一起画会糊成一团。
                    val peak = dailyTotals.getOrNull(peakIndex)
                    val peakLabel = peakText
                    if (peak != null && peakLabel != null && peak.day != selectedDay) {
                        val peakGrow = springProgress(elapsedMs - peakIndex * BAR_STAGGER_MS)
                        val peakAlpha = ((peakGrow - 0.92f) / 0.12f).coerceIn(0f, 1f)
                        if (peakAlpha > 0f) {
                            peakPaint.color = tooltipColor.toArgb()
                            peakPaint.alpha = (255 * peakAlpha).toInt()
                            val textWidth = peakTextWidth
                            val centerX = leftPad + peakIndex * slot + slot / 2f
                            val textLeft = (centerX - textWidth / 2f)
                                .coerceIn(leftPad, (size.width - rightPad - textWidth).coerceAtLeast(leftPad))
                            val peakBarHeight = (peak.totalCents.toFloat() / maxCents.toFloat() * chartHeight)
                                .coerceAtLeast(2.dp.toPx())
                            val peakTop = topPad + chartHeight - peakBarHeight
                            // topPad 的 36dp 就是留给这行标注的：基线压在柱顶上方 5dp，再兜一次上边界
                            val baseline = (peakTop - 5.dp.toPx()).coerceAtLeast(peakPaint.textSize)
                            drawContext.canvas.nativeCanvas.drawText(peakLabel, textLeft, baseline, peakPaint)
                        }
                    }

                    val selItem = selectedItem
                    val selLabel = tooltipText
                    if (selItem != null && selLabel != null) {
                        val index = selectedIndex
                        val x = leftPad + index * slot + (slot - barWidth) / 2f
                        val ratio = selItem.totalCents.toFloat() / maxCents.toFloat()
                        val barHeight = (ratio * chartHeight).coerceAtLeast(2.dp.toPx())
                        val top = topPad + chartHeight - barHeight
                        // 被选中的柱子长完再浮出药丸，否则动画一开始药丸就悬在半空
                        val tooltipAlpha = ((springProgress(elapsedMs - index * BAR_STAGGER_MS) - 0.9f) / 0.15f)
                            .coerceIn(0f, 1f)
                        if (tooltipAlpha > 0f) {
                            val textWidth = tooltipTextWidth
                            val horizontalPadding = 8.dp.toPx()
                            val tooltipHeight = 24.dp.toPx()
                            val tooltipWidth = textWidth + horizontalPadding * 2f
                            val tooltipLeft = (x + barWidth / 2f - tooltipWidth / 2f)
                                .coerceIn(leftPad, (size.width - rightPad - tooltipWidth).coerceAtLeast(leftPad))
                            val tooltipTop = (top - tooltipHeight - 6.dp.toPx()).coerceAtLeast(0f)
                            drawRoundRect(
                                color = tooltipColor.copy(alpha = tooltipAlpha),
                                topLeft = Offset(tooltipLeft, tooltipTop),
                                size = Size(tooltipWidth, tooltipHeight),
                                cornerRadius = CornerRadius(tooltipHeight / 2f, tooltipHeight / 2f),
                            )
                            tooltipPaint.color = tooltipTextColor.toArgb()
                            tooltipPaint.alpha = (255 * tooltipAlpha).toInt()
                            drawContext.canvas.nativeCanvas.drawText(
                                selLabel,
                                tooltipLeft + horizontalPadding,
                                tooltipTop + tooltipHeight * 0.68f,
                                tooltipPaint,
                            )
                        }
                    }
                }
            },
    )
}

/** 每根柱子之间的错峰间隔（需求指定值，改这里即可整体调节入场节奏） */
private const val BAR_STAGGER_MS = 60f

/** 弹簧阻尼比：0.55~0.65 之间会轻微过冲（本值约 +8%），有生命感但不晃 */
private const val SPRING_DAMPING = 0.62f

/** 弹簧固有周期：决定「弹一下」的快慢，420ms 接近 Material 的 StiffnessLow */
private const val SPRING_PERIOD_MS = 420f

/** 超过这个时间就认定已经稳定，直接返回 1f，避免尾部残留亚像素抖动 */
private const val SPRING_SETTLE_MS = 700f

private val SPRING_OMEGA = 2f * PI.toFloat() / SPRING_PERIOD_MS

/**
 * 欠阻尼弹簧的阶跃响应，返回 0→1（带过冲）的进度。
 *
 * 为什么手写解析式而不用 Compose 的 spring()：
 * 每根柱子一个 Animatable 会得到 N 个动画对象，而这里只需要「同一时刻、不同起始
 * 时间」的一组曲线。一个 Animatable 当时钟 + 这个函数逐柱求值，既保持单动画对象，
 * 又能精确按 60ms 错峰并保留真实弹簧形状（含过冲与回弹）。
 */
private fun springProgress(elapsedMs: Float): Float {
    if (elapsedMs <= 0f) return 0f
    if (elapsedMs >= SPRING_SETTLE_MS) return 1f
    val omegaD = SPRING_OMEGA * sqrt(1f - SPRING_DAMPING * SPRING_DAMPING)
    val decay = exp(-SPRING_DAMPING * SPRING_OMEGA * elapsedMs)
    return 1f - decay * (
        cos(omegaD * elapsedMs) +
            SPRING_DAMPING * SPRING_OMEGA / omegaD * sin(omegaD * elapsedMs)
        )
}
