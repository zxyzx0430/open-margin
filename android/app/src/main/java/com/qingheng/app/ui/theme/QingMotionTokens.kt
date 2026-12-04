// qing:motion-token-source
package com.qingheng.app.ui.theme

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * 一根弹簧的物理参数。
 *
 * 之所以包成 data class 而不是直接暴露 `spring(...)` 的结果：调用点必须同时回答
 * 「正常怎么动」和「系统关掉动画时怎么动」两个问题，而 `SpringSpec` 本身没有
 * 「不动」这个表达。把 reduceMotion 收进 [spec]，每个调用点只写一次判断，
 * 不会有人漏掉无障碍分支。
 */
@Immutable
data class QingSpringToken(val dampingRatio: Float, val stiffness: Float) {

    /**
     * @param reduceMotion 系统 Animator 时长缩放为 0（开发者选项/无障碍里关掉动画）时为 true。
     *
     * 关掉动画时返回 [snap] 而不是一个很短的 tween：用户既然把动画关了，
     * 任何过渡帧都算违背意愿，直接给终值最干净。
     */
    fun <T> spec(reduceMotion: Boolean): FiniteAnimationSpec<T> =
        if (reduceMotion) snap()
        else spring(dampingRatio = dampingRatio, stiffness = stiffness)
}

/**
 * 全应用唯一的动效参数表。
 *
 * 本文件是**唯一真源**：除这里以外，`ui/` 与 `onboarding/` 下不允许出现任何
 * `tween(...)` / `spring(...)` 调用。调用点只能取这里的命名参数或工厂方法，
 * 这样「一处改，全应用手感一起变」才成立，也才可能让 CI 挡住新的裸值。
 *
 * 弹簧的过冲量由阻尼比决定：阻尼越小冲得越远、回落次数越多。刚度只影响快慢。
 * **过冲只允许出现在 KPI 数字与趋势徽章**：`motionBouncy` 仅供
 * [com.qingheng.app.ui.components.AnimatedTrendBadge] 这类「要被人看见」的元素；
 * 列表行、表单控件、分组卡等高频元素一律用 [motionSoft] 或 [motionSnappy]。
 *
 * 时长按「语义」命名，不按数字命名：同一个 200ms 如果在两处含义不同，就用同一个
 * token；含义不同才另立名字。改档位时看名字，不看数字。
 */
object QingMotionTokens {

    // ---- 弹簧 -----------------------------------------------------------------

    /** 按压反馈：临界阻尼，刻意不允许回弹。 */
    val motionPress = QingSpringToken(dampingRatio = 1f, stiffness = 900f)

    /** 通用控件过渡：分段选择器、共享元素边界。 */
    val motionStandard = QingSpringToken(dampingRatio = 0.92f, stiffness = 400f)

    /** 手势跟随：拖拽松手后的归位、卡包手风琴。 */
    val motionGesture = QingSpringToken(dampingRatio = 0.90f, stiffness = 380f)

    /**
     * 平稳：0.75 阻尼在 380 刚度下只有约 3% 的过冲，收得干净。
     * 给位置、透明度这类「用户不该意识到有动画」的属性。
     */
    val motionSoft = QingSpringToken(dampingRatio = 0.75f, stiffness = 380f)

    /** 快而稳：0.8 阻尼 + 600 刚度，约 150ms 到位、回弹几乎不可见。高频控件用。 */
    val motionSnappy = QingSpringToken(dampingRatio = 0.8f, stiffness = 600f)

    /**
     * 会过冲：0.55 阻尼 + 400 刚度，大约冲过目标 10% 再回落，是网页
     * cubic-bezier(.3, 1.45, .5, 1) 那种「弹一下」的来源。
     * **只给 KPI 数字与趋势徽章**；大面积容器、列表行、表单控件用它容易晕。
     */
    val motionBouncy = QingSpringToken(dampingRatio = 0.55f, stiffness = 400f)

    const val cardPressedScale = 0.97f
    const val rowPressedScale = 0.985f

    // ---- 缓动 -----------------------------------------------------------------

    /** 标准减速曲线：所有位移、淡入淡出、导航转场共用。 */
    val easeStandard = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /**
     * 进度曲线：金额滚动、条形生长。
     *
     * 刻意不用 [easeStandard]：这两类动画表现的是「读数在稳定增长」，
     * 需要前后更对称的缓动，否则尾段会显得被拖住。
     */
    val easeProgress: Easing = FastOutSlowInEasing

    // ---- 时长（毫秒） ----------------------------------------------------------

    /** 60ms：同组元素逐个入场的时间差。 */
    const val durationStagger = 60

    /** 100ms：收尾用的极短淡出，例如共享元素退出。 */
    const val durationMicro = 100

    /** 120ms：共享元素退出。 */
    const val durationHairline = 120

    /** 130ms：页面内分段内容退出（比入场快，避免拖尾）。 */
    const val durationTabOut = 130

    /** 150ms：详情页金额主视觉入场。 */
    const val durationReceipt = 150

    /** 160ms：小控件颜色过渡、标签页级淡出。 */
    const val durationFast = 160

    /** 180ms：颜色、透明度这类小属性。超过 200ms 就会被感知成「慢半拍」。 */
    const val durationQuick = 180

    /** 200ms：导航切 tab、金额入场、选中扇区。 */
    const val durationStandard = 200

    /** 220ms：整页遮罩淡出。 */
    const val durationOverlayOut = 220

    /** 220ms：页面指示点等小控件的状态切换。 */
    const val durationIndicator = 220

    /** 240ms：整页遮罩淡入。 */
    const val durationOverlayIn = 240

    /** 250ms：列表行定位高亮的衰减。 */
    const val durationHighlight = 250

    /** 260ms：条形生长的时长。 */
    const val durationBar = 260

    /** 280ms：卡片展开、页面内区块进出。常见 UI 动效的默认档。 */
    const val durationNormal = 280

    /** 290ms：脉冲回落与头像跨窗口飞入的行程。 */
    const val durationTravel = 290

    /** 320ms：整块内容从侧向推入（进详情、待取消横幅）。 */
    const val durationPush = 320

    /** 800ms：KPI 数字从 0 滚到终值。再快看不清在滚，再慢会挡住用户读真实金额。 */
    const val durationKpi = 800

    /** 850ms：柱子长完后再让结论胶囊出现，先给证据再给判断。 */
    const val delayPeakPill = 850

    /** 900ms：整张图表的入场时钟（如未来 12 个月预测柱）。 */
    const val durationChart = 900

    // ---- 导航几何 --------------------------------------------------------------

    /** 底部 tab 切换：新页面水平位移占屏宽的比例。 */
    const val navTabSlideIn = 0.08f

    /** 底部 tab 切换：旧页面反向位移占屏宽的比例。 */
    const val navTabSlideOut = 0.06f

    /** 页面内分段切换（如统计页收支 Tab）：新内容位移比例。 */
    const val panelTabSlideIn = 0.06f

    /** 页面内分段切换：旧内容反向位移比例。 */
    const val panelTabSlideOut = 0.04f

    /** 进出详情时副页面位移占屏宽的比例。 */
    const val navPushSlide = 0.28f

    /** 详情推入/返回时副页面的目标/起始透明度。 */
    const val navPushFadeAlpha = 0.88f

    // ---- 工厂方法 --------------------------------------------------------------

    /**
     * 通用 tween：调用点只传 token 里的时长与缓动。
     *
     * 关掉动画时返回 [snap]，调用点不需要再写分支。
     */
    fun <T> tweenSpec(
        reduceMotion: Boolean,
        durationMillis: Int,
        delayMillis: Int = 0,
        easing: Easing = easeStandard,
    ): FiniteAnimationSpec<T> =
        if (reduceMotion) snap() else tween(durationMillis, delayMillis, easing)

    /** 线性时钟：只用于按真实毫秒错峰的图表入场（每根柱子自己求值）。 */
    fun clockSpec(durationMillis: Int): TweenSpec<Float> =
        tween(durationMillis = durationMillis.coerceAtLeast(1), easing = LinearEasing)

    /**
     * 数字滚动的 tween 版本：金额是「读数」不是装饰品。
     *
     * 需要严格单调（录屏、对外截图、金额从负到正）时用这条，保证不会先冲过
     * 终值再回落。
     */
    fun <T> kpiTween(reduceMotion: Boolean): FiniteAnimationSpec<T> =
        tweenSpec(reduceMotion, durationKpi, easing = easeProgress)

    /**
     * 条形生长用这条：**不要用弹簧**。
     *
     * 弹簧会冲过目标约 3%，而条形的填充比例被裁在 0..1 —— 满载的条冲到 1.0 就停住，
     * 等弹簧回落又缩一点回去，看起来像「长到满又抽了一下」。改用 tween 既单调又跟手。
     */
    fun <T> barTween(reduceMotion: Boolean, delayMillis: Int = 0): FiniteAnimationSpec<T> =
        tweenSpec(reduceMotion, durationBar, delayMillis, easing = easeProgress)

    /** 第 [index] 个元素延迟多久入场。负数按 0 处理。 */
    fun staggerDelayMillis(index: Int): Int = index.coerceAtLeast(0) * durationStagger

    // ---- 过渡组合 --------------------------------------------------------------

    /** 区块展开：淡入 + 纵向展开，`reduceMotion` 时直接出现。 */
    fun revealEnter(
        reduceMotion: Boolean,
        durationMillis: Int = durationNormal,
        fadeMillis: Int = durationQuick,
    ): EnterTransition =
        if (reduceMotion) EnterTransition.None
        else fadeIn(tweenSpec<Float>(false, fadeMillis)) +
            expandVertically(tweenSpec<IntSize>(false, durationMillis))

    /** 区块收起：淡出 + 纵向收缩。 */
    fun revealExit(
        reduceMotion: Boolean,
        durationMillis: Int = durationQuick,
        fadeMillis: Int = durationMillis,
    ): ExitTransition =
        if (reduceMotion) ExitTransition.None
        else fadeOut(tweenSpec<Float>(false, fadeMillis)) +
            shrinkVertically(tweenSpec<IntSize>(false, durationMillis))

    /** 纯淡入：不适合位移的容器（如整卡淡入）。 */
    fun fadeEnter(reduceMotion: Boolean, durationMillis: Int = durationQuick): EnterTransition =
        if (reduceMotion) EnterTransition.None else fadeIn(tweenSpec<Float>(false, durationMillis))

    /** 纯淡出。 */
    fun fadeExit(reduceMotion: Boolean, durationMillis: Int = durationQuick): ExitTransition =
        if (reduceMotion) ExitTransition.None else fadeOut(tweenSpec<Float>(false, durationMillis))

    /** 页面内切 tab / 切分段的整块内容转场。方向：1 向右、-1 向左。 */
    fun tabSwitchTransform(direction: Int, reduceMotion: Boolean): ContentTransform =
        if (reduceMotion) {
            EnterTransition.None togetherWith ExitTransition.None
        } else {
            (
                slideInHorizontally(tweenSpec<IntOffset>(false,durationFast)) {
                    (it * panelTabSlideIn * direction).toInt()
                } + fadeIn(tweenSpec<Float>(false, durationFast))
                ) togetherWith (
                slideOutHorizontally(tweenSpec<IntOffset>(false,durationTabOut)) {
                    -(it * panelTabSlideOut * direction).toInt()
                } + fadeOut(tweenSpec<Float>(false, durationTabOut))
                )
        }

    /** 底部 tab：新页面从侧向轻推入。 */
    fun navTabEnter(direction: Int, reduceMotion: Boolean): EnterTransition =
        if (reduceMotion) EnterTransition.None
        else slideInHorizontally(tweenSpec<IntOffset>(false,durationStandard)) {
            (it * navTabSlideIn * direction).toInt()
        } + fadeIn(tweenSpec<Float>(false, durationStandard))

    /** 底部 tab：旧页面反向轻推出。 */
    fun navTabExit(direction: Int, reduceMotion: Boolean): ExitTransition =
        if (reduceMotion) ExitTransition.None
        else slideOutHorizontally(tweenSpec<IntOffset>(false,durationQuick)) {
            -(it * navTabSlideOut * direction).toInt()
        } + fadeOut(tweenSpec<Float>(false, durationFast))

    /** 进详情：新页面整屏推入。 */
    fun navPushEnter(reduceMotion: Boolean): EnterTransition =
        if (reduceMotion) EnterTransition.None
        else slideInHorizontally(tweenSpec<IntOffset>(false,durationPush)) { it }

    /** 进详情：旧页面留下并淡出到 0.88，形成层级感。 */
    fun navPushExit(reduceMotion: Boolean): ExitTransition =
        if (reduceMotion) ExitTransition.None
        else slideOutHorizontally(tweenSpec<IntOffset>(false,durationPush)) {
            -(it * navPushSlide).toInt()
        } + fadeOut(tweenSpec<Float>(false, durationPush), targetAlpha = navPushFadeAlpha)

    /** 返回：详情页退出，列表页反向推回。 */
    fun navPopEnter(reduceMotion: Boolean): EnterTransition =
        if (reduceMotion) EnterTransition.None
        else slideInHorizontally(tweenSpec<IntOffset>(false,durationPush)) {
            -(it * navPushSlide).toInt()
        } + fadeIn(tweenSpec<Float>(false, durationPush), initialAlpha = navPushFadeAlpha)

    /** 返回：详情页让位。 */
    fun navPopExit(reduceMotion: Boolean): ExitTransition =
        if (reduceMotion) ExitTransition.None
        else slideOutHorizontally(tweenSpec<IntOffset>(false,durationPush)) { it }
}

// ---- 组合封装 ---------------------------------------------------------------
//
// 下面这些包装把「原始动画 API」收在本文件内。守门测试禁止 `ui/` 与
// `onboarding/` 的其他文件直接调用 AnimatedVisibility / AnimatedContent /
// animate*AsState / animateScrollToItem：不是因为原始 API 有错，而是因为它们的
// 默认参数就是一套没走 token 的弹簧，调用点很容易漏掉 reduceMotion。
//
// 注意：qingPressFeedback 这类自定义 Modifier 内部用 Animatable.animateTo 且不传
// spec 的写法，静态扫描看不到（没有 tween/spring 字面量，也不是 animate*AsState），
// 属于 D 类，只能靠 code review 兜底 —— 不要为它硬造静态检查。

/** 区块展开/收起的唯一入口，reduceMotion 时直接出现/消失。 */
@Composable
fun QingReveal(
    visible: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    enterDurationMillis: Int = QingMotionTokens.durationNormal,
    enterFadeMillis: Int = QingMotionTokens.durationQuick,
    exitDurationMillis: Int = QingMotionTokens.durationQuick,
    exitFadeMillis: Int = QingMotionTokens.durationQuick,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = QingMotionTokens.revealEnter(reduceMotion, enterDurationMillis, enterFadeMillis),
        exit = QingMotionTokens.revealExit(reduceMotion, exitDurationMillis, exitFadeMillis),
        content = content,
    )
}

/** 纯淡入淡出的唯一入口。 */
@Composable
fun QingFade(
    visible: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    enterDurationMillis: Int = QingMotionTokens.durationQuick,
    exitDurationMillis: Int = QingMotionTokens.durationQuick,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = QingMotionTokens.fadeEnter(reduceMotion, enterDurationMillis),
        exit = QingMotionTokens.fadeExit(reduceMotion, exitDurationMillis),
        content = content,
    )
}

/** 整块内容切换（页面内 tab、分段）的唯一入口。 */
@Composable
fun <T> QingAnimatedContent(
    targetState: T,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    label: String = "QingAnimatedContent",
    transition: (initial: T, target: T) -> ContentTransform,
    content: @Composable AnimatedContentScope.(T) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            if (reduceMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                transition(this.initialState, this.targetState)
            }
        },
        label = label,
        content = content,
    )
}

/** animateFloatAsState 的唯一入口。调用点必须传入 token 生成的 spec。 */
@Composable
fun animateQingFloat(
    targetValue: Float,
    animationSpec: FiniteAnimationSpec<Float>,
    label: String,
): State<Float> = animateFloatAsState(
    targetValue = targetValue,
    animationSpec = animationSpec,
    label = label,
)

/** animateDpAsState 的唯一入口。 */
@Composable
fun animateQingDp(
    targetValue: Dp,
    animationSpec: FiniteAnimationSpec<Dp>,
    label: String,
): State<Dp> = animateDpAsState(
    targetValue = targetValue,
    animationSpec = animationSpec,
    label = label,
)

/** animateColorAsState 的唯一入口。 */
@Composable
fun animateQingColor(
    targetValue: Color,
    animationSpec: FiniteAnimationSpec<Color>,
    label: String,
): State<Color> = animateColorAsState(
    targetValue = targetValue,
    animationSpec = animationSpec,
    label = label,
)

/** animateIntAsState 的唯一入口。 */
@Composable
fun animateQingInt(
    targetValue: Int,
    animationSpec: FiniteAnimationSpec<Int>,
    label: String,
): State<Int> = animateIntAsState(
    targetValue = targetValue,
    animationSpec = animationSpec,
    label = label,
)

/**
 * 带动画开关的列表滚动。
 *
 * `animateScrollToItem` 自带默认动画，绕过了 reduceMotion；把判断收在这里，
 * 调用点不再需要写 `if (reduceMotion) scrollToItem else animateScrollToItem`。
 */
suspend fun LazyListState.qingScrollToItem(index: Int, reduceMotion: Boolean) {
    if (reduceMotion) scrollToItem(index) else animateScrollToItem(index)
}

/**
 * 带动画开关的 [Animatable] 过渡。
 *
 * `Animatable.animateTo` 的 spec 参数有默认值：调用点漏传 spec 就等于使用一套
 * 绕过 token 的弹簧，静态扫描也看不出来。包一层后，`ui/` 与 `onboarding/` 下
 * 不允许出现裸 `.animateTo(`，每个调用点必须显式回答 reduceMotion。
 */
suspend fun <T, V : AnimationVector> Animatable<T, V>.qingAnimateTo(
    targetValue: T,
    animationSpec: FiniteAnimationSpec<T>,
    reduceMotion: Boolean,
    block: (Animatable<T, V>.() -> Unit)? = null,
) {
    if (reduceMotion) snapTo(targetValue)
    else animateTo(targetValue, animationSpec, block = block)
}
