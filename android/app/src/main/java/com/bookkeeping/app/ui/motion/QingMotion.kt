package com.bookkeeping.app.ui.motion

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable

/**
 * 一根弹簧的物理参数。
 *
 * 之所以包成 data class 而不是直接暴露 `spring(...)` 的结果：调用点必须同时回答
 * 「正常怎么动」和「系统关掉动画时怎么动」两个问题，而 `SpringSpec` 本身没有
 * 「不动」这个表达。把 reduceMotion 收进 [spec]，每个调用点只写一次判断，
 * 不会有人漏掉无障碍分支。
 */
@Immutable
data class QingSpring(val dampingRatio: Float, val stiffness: Float) {

    /**
     * @param reduceMotion 系统 Animator 时长缩放为 0（开发者选项/无障碍里关掉动画）时为 true。
     *
     * 关掉动画时返回 [snap] 而不是一个很短的 tween：用户既然把动画关了，
     * 任何过渡帧都算违背意愿，直接给终值最干净。
     */
    fun <T> spec(reduceMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reduceMotion) snap()
        else spring(dampingRatio = dampingRatio, stiffness = stiffness)
}

/**
 * 统计页 KPI 动效的统一参数表：一处改，全页手感一起变。
 *
 * 和 `ui/theme/QingMotionTokens` 的分工要说清楚，避免以后两套混用：
 * 那一套是「按下去的手感」（按压缩放、手势跟随），阻尼接近 1、刻意不允许回弹；
 * 这里是「数字与徽章的入场」，需要过冲，所以另立一套。两套都只是常量，
 * 不持有任何状态，Composable 里直接引用即可。
 *
 * 弹簧的过冲量由阻尼比决定：阻尼越小冲得越远、回落次数越多。刚度只影响快慢。
 */
object QingMotion {

    /**
     * 平稳：0.75 阻尼在 380 刚度下只有约 3% 的过冲，收得干净。
     * 给位置、透明度这类「用户不该意识到有动画」的属性。
     */
    val springSoft = QingSpring(dampingRatio = 0.75f, stiffness = 380f)

    /**
     * 会过冲：0.55 阻尼 + 400 刚度，大约冲过目标 10% 再回落，是网页
     * cubic-bezier(.3, 1.45, .5, 1) 那种「弹一下」的来源。
     * 只给 KPI 数字、徽章弹入这类需要被看见的元素；大面积容器用它容易晕。
     */
    val springBouncy = QingSpring(dampingRatio = 0.55f, stiffness = 400f)

    /**
     * 快而稳：0.8 阻尼 + 600 刚度，约 150ms 到位、几乎不回弹。
     * 给点按反馈、tab 指示条这类「必须立刻跟手」的反馈。
     */
    val springSnappy = QingSpring(dampingRatio = 0.8f, stiffness = 600f)

    /** 180ms：颜色、透明度这类小属性。超过 200ms 就会被感知成「慢半拍」。 */
    const val durationQuick = 180

    /** 280ms：卡片展开、页面内区块进出。常见 UI 动效的默认档。 */
    const val durationNormal = 280

    /** 800ms：KPI 数字从 0 滚到终值。再快看不清在滚，再慢会挡住用户读真实金额。 */
    const val durationKpi = 800

    /** 60ms：同组元素逐个入场的时间差，4 个元素合计只多花 180ms，不会拖沓。 */
    const val durationStagger = 60

    /**
     * 数字滚动的 tween 版本：金额是「读数」不是装饰品。
     *
     * 需要严格单调（录屏、对外截图、金额从负到正）时用这条，保证不会先冲过
     * 终值再回落；平常用 [springBouncy] 更有生气。两条都遵循 reduceMotion。
     */
    fun <T> kpiTween(reduceMotion: Boolean = false): FiniteAnimationSpec<T> =
        if (reduceMotion) snap()
        else tween(durationMillis = durationKpi, easing = FastOutSlowInEasing)

    /** 260ms：条形生长的时长。 */
    const val durationBar = 260

    /**
     * 条形生长用这条：**不要用弹簧**。
     *
     * 弹簧会冲过目标约 3%，而条形的填充比例被裁在 0..1 —— 满载的条冲到 1.0 就停住，
     * 等弹簧回落又缩一点回去，看起来像「长到满又抽了一下」。改用 tween 既单调又跟手。
     */
    fun <T> barTween(
        reduceMotion: Boolean = false,
        delayMillis: Int = 0,
    ): FiniteAnimationSpec<T> =
        if (reduceMotion) snap()
        else tween(
            durationMillis = durationBar,
            delayMillis = delayMillis,
            easing = FastOutSlowInEasing,
        )

    /**
     * 第 [index] 个元素延迟多久入场。
     *
     * 负数按 0 处理：调用方从列表下标推 index 时偶尔会传 -1（比如「未选中」态），
     * 直接乘会得到负延迟，整组元素一起不动。
     */
    fun staggerDelayMillis(index: Int): Int = index.coerceAtLeast(0) * durationStagger
}
