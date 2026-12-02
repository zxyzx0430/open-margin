package com.bookkeeping.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.bookkeeping.app.ui.motion.QingMotion
import com.bookkeeping.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToLong

/** 还没有播过任何一次动画的哨兵值：和 `null` 区分开，调用方传 null 当 key 也不会被当成「已初始化」。 */
private val UnsetAnimationKey = Any()

/**
 * 会滚动的金额：从 0 数到 [targetCents]，用整数分参与格式化，不会出现浮点误差。
 *
 * 基于 [AutoSizeAmountText]，所以滚动过程中宽度稳定（它已强制 `tnum` 等宽数字），
 * 数字位数变化时也不会把卡片顶得左右跳。
 *
 * 两个必须支持的场景：
 * 1. 首次进入页面：弹簧从 0 开始滚，这是默认行为；
 * 2. 切月份 / 切 Tab / 切换收支方向：靠 [animationKey] 触发「回到 0 再滚一遍」。
 *    默认 key 就是金额本身，所以只要数值变了就会重滚；如果希望「换月但总额恰好相同」
 *    也重滚，把月份/周期字符串传进来即可。
 *
 * 无障碍：系统关闭动画时（`Settings.Global.ANIMATOR_DURATION_SCALE == 0`），
 * 直接显示终值、不播任何过渡 —— 走的是 App 已有的 [rememberReduceMotion]，
 * 切换后即时生效，不需要重启页面。
 */
@Composable
fun AnimatedAmountText(
    targetCents: Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    minimumSizeSp: Float = AmountTextSizing.MIN_FONT_SIZE_SP,
    animationKey: Any? = targetCents,
    /**
     * 开始计数前的等待（毫秒）。
     *
     * 统计页切 Tab 时内容有 160ms 的滑入淡入，数字若同时开滚，看起来像
     * 「页面还没到位、数字先跑了」。留一点延迟等切换停稳，时序才对得上。
     * 默认 0：其它页面没有入场动画，不需要等。
     */
    startDelayMillis: Long = 0L,
    formatter: (Long) -> String = ::formatCny,
) {
    val reduceMotion = rememberReduceMotion()
    val animated = remember { Animatable(0f) }
    var lastKey: Any? by remember { mutableStateOf<Any?>(UnsetAnimationKey) }
    // 本次动画的起点与终点：显示值会被夹在这个区间内，理由见下方 shownCents。
    var range: Pair<Long, Long> by remember { mutableStateOf(0L to targetCents) }

    LaunchedEffect(animationKey, targetCents, reduceMotion) {
        if (reduceMotion) {
            animated.snapTo(targetCents.toFloat())
            lastKey = animationKey
            range = targetCents to targetCents
            return@LaunchedEffect
        }
        // 等页面切换动画停稳再开滚；这段时间里读数停在起点（首次进入即 ¥0），
        // 不会出现「卡片还在滑、数字已经跑到一半」的错位。
        if (startDelayMillis > 0L) delay(startDelayMillis)
        // 换页（key 变了）从 0 重滚，同一页里数值更新则从当前读数接着滚，
        // 后者更像里程表，不会在每次数据刷新时把用户已经读到的数字抹掉。
        val from = if (lastKey != animationKey) 0L else animated.value.roundToLong()
        lastKey = animationKey
        range = from to targetCents
        if (from != targetCents) {
            animated.snapTo(from.toFloat())
            // 用单调 tween 而不是 0.55 阻尼的弹簧：弹簧冲过终值会被 clamp 裁掉，
            // 回落时又会掉到终值以下（¥3,504 短暂变成 ¥3,448 再弹回），
            // 读起来像数字在抖。金额是读数，不是装饰。
            animated.animateTo(targetCents.toFloat(), QingMotion.kpiTween(reduceMotion))
        }
    }

    // 金额不允许短暂显示成比真实值更大的数：0.55 阻尼的弹簧会冲过终点约 10%，
    // 在 ¥12,345 上就是先出现 ¥13,500 再回落 —— 在记账 App 里会被当成账目错误。
    // 所以保留弹簧的速度曲线，但把显示值夹在起点与终点之间，读数始终单调且真实。
    val settled = abs(animated.value - targetCents.toFloat()) < 1f
    val shownCents = when {
        reduceMotion || settled -> targetCents
        else -> animated.value.roundToLong()
            .coerceIn(minOf(range.first, range.second), maxOf(range.first, range.second))
    }

    AutoSizeAmountText(
        text = formatter(shownCents),
        style = style,
        modifier = modifier,
        color = color,
        fontWeight = fontWeight,
        textAlign = textAlign,
        minimumSizeSp = minimumSizeSp,
    )
}
