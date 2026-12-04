package com.qingheng.app.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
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
import kotlin.math.abs
import kotlin.math.roundToLong

/** 还没有播过任何一次动画的哨兵值：和 `null` 区分开，调用方传 null 当 key 也不会被当成「已初始化」。 */
private val UnsetAnimationKey = Any()

/** 金额读数的最小刷新间隔（约 25fps）。再高只是徒增文本重排，看不出差别。 */
private const val FrameIntervalNanos = 40_000_000L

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
    var lastKey: Any? by remember { mutableStateOf<Any?>(UnsetAnimationKey) }
    // 显示值单独存一份，按 ~25fps 采样写入。
    //
    // 原先是每帧读 Animatable 再重组：每个金额每秒重排 60 次文本，一屏十几个
    // 金额同时滚就是每秒几百次文本测量 + 字符串分配，中低端机上直接掉帧。
    // 金额读数不是动效本身，25fps 已经看不出台阶，测量次数却降到四成。
    var shownCents by remember { mutableLongStateOf(targetCents) }
    // 本次动画的起点，用于把读数夹在 [起点, 终点] 之间（见下方注释）。
    var rangeFrom by remember { mutableLongStateOf(0L) }

    LaunchedEffect(animationKey, targetCents, reduceMotion) {
        if (reduceMotion) {
            rangeFrom = targetCents
            shownCents = targetCents
            lastKey = animationKey
            return@LaunchedEffect
        }
        // 等页面切换动画停稳再开滚。
        if (startDelayMillis > 0L) delay(startDelayMillis)
        // 换页（key 变了）从 0 重滚；同一页里数值更新则从当前读数接着滚。
        val from = if (lastKey != animationKey) 0L else shownCents
        lastKey = animationKey
        rangeFrom = from
        if (from == targetCents) {
            shownCents = targetCents
            return@LaunchedEffect
        }
        var lastEmitNanos = 0L
        animate(
            initialValue = from.toFloat(),
            targetValue = targetCents.toFloat(),
            animationSpec = QingMotionTokens.kpiTween(reduceMotion),
        ) { value, _ ->
            val now = System.nanoTime()
            if (now - lastEmitNanos >= FrameIntervalNanos) {
                lastEmitNanos = now
                // 夹在起点与终点之间：金额不允许短暂显示成比真实值更大的数。
                val next = value.roundToLong()
                    .coerceIn(minOf(rangeFrom, targetCents), maxOf(rangeFrom, targetCents))
                if (next != shownCents) shownCents = next
            }
        }
        // 末帧必须落到精确值，采样最后可能停在差几分钱的位置。
        if (shownCents != targetCents) shownCents = targetCents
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
