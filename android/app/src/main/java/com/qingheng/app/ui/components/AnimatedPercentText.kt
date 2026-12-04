package com.qingheng.app.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * 会从 0 数上去的百分比。
 *
 * 存在的理由：订阅页的比例条已经在长，旁边却是一个一出现就是终值的「45%」，
 * 读起来像两件不相干的事。让百分比跟条同时起步，条长到 45% 时数字正好读到 45，
 * 一个动作两处表达，才像一个整体。
 *
 * 和 [AnimatedAmountText] 一样按 25fps 采样：百分比是整数，60fps 只是把
 * 同样的 45 个数字重复写三遍。
 */
@Composable
fun AnimatedPercentText(
    fraction: Float,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    /** 与所在卡的 rememberViewportReveal().second 对齐；false 时停在 0。 */
    revealed: Boolean = true,
    startDelayMillis: Long = 0L,
) {
    val reduceMotion = rememberReduceMotion()
    val targetPercent = (fraction * 100f).roundToInt().coerceIn(0, 100)
    var shown by remember { mutableIntStateOf(0) }

    LaunchedEffect(fraction, revealed, reduceMotion) {
        if (!revealed) {
            shown = 0
            return@LaunchedEffect
        }
        if (reduceMotion) {
            shown = targetPercent
            return@LaunchedEffect
        }
        if (startDelayMillis > 0L) delay(startDelayMillis)
        var lastEmitNanos = 0L
        animate(
            initialValue = 0f,
            targetValue = targetPercent.toFloat(),
            animationSpec = QingMotionTokens.kpiTween<Float>(reduceMotion),
        ) { value, _ ->
            val now = System.nanoTime()
            if (now - lastEmitNanos >= 40_000_000L) {
                lastEmitNanos = now
                val next = value.roundToInt().coerceIn(0, targetPercent)
                if (next != shown) shown = next
            }
        }
        if (shown != targetPercent) shown = targetPercent
    }

    Text(
        text = "$shown%",
        style = style,
        modifier = modifier,
        color = color,
        fontWeight = fontWeight,
        textAlign = textAlign,
        maxLines = 1,
    )
}
