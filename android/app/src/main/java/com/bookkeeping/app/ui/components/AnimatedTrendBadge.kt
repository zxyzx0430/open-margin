package com.bookkeeping.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bookkeeping.app.i18n.tr
import com.bookkeeping.app.ui.motion.QingMotion
import com.bookkeeping.app.ui.theme.QingExpense
import com.bookkeeping.app.ui.theme.QingIncome
import com.bookkeeping.app.ui.theme.QingRadiusTokens
import com.bookkeeping.app.ui.theme.QingTextSecondary
import com.bookkeeping.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

/** 徽章入场起始缩放：0.6 足够看出「弹出来」，再小会像从无到有地闪一下。 */
private const val BADGE_START_SCALE = 0.6f

/**
 * 环比徽章：「较上月 ↑12.0%」/「较上月 ↓5.0%」。
 *
 * 出场顺序是刻意的：先等 [startDelayMillis]（默认等于 KPI 数字滚完的 800ms），
 * 再缩放 + 淡入。数字还在滚的时候徽章先冒出来，用户会以为「结果早就出来了，
 * 数字只是装饰」；等数字停稳再弹，因果读起来才对。
 *
 * 颜色语义（记账 App 特有）：支出上涨是坏事 → 红；支出下降是好事 → 绿。
 * 收入方向相反。这里复用统计页现有的 [QingExpense] / [QingIncome]，
 * 不另造一套红绿，否则两处对「涨」的配色会漂移。
 *
 * @param percentChange 环比百分比，正数上涨、负数下降；null 表示无可比数据，显示占位符。
 * @param isExpense 当前指标是否为支出方向，决定「涨」是红还是绿。
 * @param label 前缀文案；传空串则只显示箭头与百分比。
 * @param startDelayMillis 入场延迟；页面里若没有滚动数字，可传 0 立即弹入。
 * @param animationKey 变化即重播入场动画，默认跟随 [percentChange]。
 */
@Composable
fun AnimatedTrendBadge(
    percentChange: Float?,
    isExpense: Boolean,
    modifier: Modifier = Modifier,
    label: String = tr("较上月"),
    startDelayMillis: Int = QingMotion.durationKpi,
    animationKey: Any? = percentChange,
) {
    // 先落到局部 val：后面要在 Row 的 lambda 里用，局部 val 的智能转换不依赖参数提升。
    val percent = percentChange
    if (percent == null) {
        Text(
            text = "—",
            style = MaterialTheme.typography.labelMedium,
            color = QingTextSecondary,
            modifier = modifier,
            maxLines = 1,
        )
        return
    }

    val reduceMotion = rememberReduceMotion()
    // 关闭动画时初始就是可见的，避免先渲染一帧透明再瞬间出现（那本身也是一种闪动）。
    var visible by remember(animationKey) { mutableStateOf(reduceMotion) }
    LaunchedEffect(animationKey, reduceMotion) {
        if (reduceMotion) {
            visible = true
            return@LaunchedEffect
        }
        visible = false
        delay(startDelayMillis.coerceAtLeast(0).toLong())
        visible = true
    }

    val scale by animateFloatAsState(
        targetValue = if (visible) 1f else BADGE_START_SCALE,
        animationSpec = QingMotion.springBouncy.spec(reduceMotion),
        label = "trendBadgeScale",
    )
    // 变量名不能叫 alpha：graphicsLayer 的接收者本身就有 alpha 属性，
    // 在 lambda 里写 `alpha = alpha` 会赋值给自己，动画永远不生效。
    val fade by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        // 透明度用平稳弹簧：它会和缩放同时跑，两个都过冲会看着发抖。
        animationSpec = QingMotion.springSoft.spec(reduceMotion),
        label = "trendBadgeAlpha",
    )

    val improved = if (isExpense) percent <= 0f else percent >= 0f
    val tint = if (improved) QingIncome else QingExpense
    Row(
        modifier = modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = fade
            // 从左边缘长出来：徽章左边是「较上月」标签，居中缩放会把它推离标签。
            transformOrigin = TransformOrigin(0f, 0.5f)
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (label.isNotEmpty()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
        }
        Text(
            text = trendPercentText(percent),
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(QingRadiusTokens.radiusBadge))
                // 0.12 透明度的同色底：足够让徽章成块，又不至于和支出金额抢视线。
                .background(tint.copy(alpha = 0.12f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * 箭头 + 百分比。保留一位小数、和统计页原来的 ComparisonValue 完全一致：
 * 同一个指标在两处出现两种精度，用户会以为其中一个算错了。
 */
private fun trendPercentText(percent: Float): String =
    (if (percent >= 0f) "↑ " else "↓ ") + String.format(Locale.CHINA, "%.1f%%", abs(percent))
