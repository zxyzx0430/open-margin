package com.qingheng.app.ui.components

import kotlin.math.roundToInt
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

/**
 * 金额字号分档：金额一个数字都不能藏，宽度不够时只缩字号、绝不用省略号。
 *
 * Compose BOM 2024.10.01 对应 compose-foundation 1.7.x，还没有
 * `TextAutoSize` / `BasicText(autoSize = ...)`，因此退回按字符数分档的实现：
 * 12 字符起每档缩 3sp，18 字符以上再缩一档，下限 [MIN_FONT_SIZE_SP]。
 * 取 12 字符作为第一档，是因为各页金额原本的字号（11–28sp）已经能把常见金额
 * （≤11 字符，如 ¥26,825.14）排下；从 22sp 基准看，档位就是 22 / 19 / 16 / 13sp，
 * 与设计给的档位一致，其他基准按同样步进收缩。
 */
internal val LocalAmountTextMeasurer = staticCompositionLocalOf<TextMeasurer?> { null }

object AmountTextSizing {
    /** 低于 11sp 金额就难读了，到此为止。 */
    const val MIN_FONT_SIZE_SP = 11f
    private const val STEP_SP = 3f

    /** 超过 11 字符才开始缩，一档 3sp。 */
    fun stepFor(charCount: Int): Int = when {
        charCount <= 11 -> 0
        charCount <= 14 -> 1
        charCount <= 18 -> 2
        else -> 3
    }

    /** 按字符数分档收缩后的字号：不小于 [MIN_FONT_SIZE_SP]。 */
    fun fontSizeSp(baseSizeSp: Float, charCount: Int): Float =
        (baseSizeSp - STEP_SP * stepFor(charCount)).coerceAtLeast(MIN_FONT_SIZE_SP)
}

/**
 * 单行金额文本：按字符数自动缩小字号，永不出现省略号。
 *
 * 只改字号、沿用 [style] 的行高，所以字号变化不会撑高卡片或改变排版。
 */
/** Measure against the actual parent constraints. Ordinary amounts take the
 * direct text path; unusually wide amounts are fitted during the same layout,
 * without an onTextLayout state write or extra composition frame.
 */
@Composable
fun AutoSizeAmountText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    minimumSizeSp: Float = AmountTextSizing.MIN_FONT_SIZE_SP,
) {
    val base = if (style.fontSize.isSp) style.fontSize.value else 16f
    val floor = minimumSizeSp.coerceAtMost(base)
    val initial = AmountTextSizing.fontSizeSp(base, text.length).coerceAtLeast(floor)
    val measurer = LocalAmountTextMeasurer.current ?: rememberTextMeasurer(cacheSize = 4)
    val resolvedColor = if (color != Color.Unspecified) color
        else if (style.color != Color.Unspecified) style.color else LocalContentColor.current
    val textStyle = remember(style, initial, fontWeight, textAlign) {
        style.copy(
            fontSize = initial.sp,
            fontFeatureSettings = "tnum",
            fontWeight = fontWeight ?: style.fontWeight,
            textAlign = textAlign ?: style.textAlign,
        )
    }
    val annotated = remember(text) { AnnotatedString(text) }
    val cache = remember(annotated, textStyle, floor, measurer) { AmountLayoutResult() }
    // 节点宽度由外部约束决定（例如 widthIn(min = 84.dp) 会把它撑到 84dp），
    // 而 drawWithContent 从左上角开始画，所以文字永远贴左。
    // 把节点宽度记下来，绘制时按 textAlign 平移：右对齐就补上右侧空白。
    // 不这么做，短金额（¥2.00）会比长金额（¥14.00）右边缩进一段，
    // 一列数字看起来是歪的，而列宽本身并没有问题。
    val alignment = textAlign ?: style.textAlign
    Layout(
        content = {},
        modifier = modifier.semantics { this.text = annotated }.drawWithContent {
            val drawn = cache.result ?: return@drawWithContent
            // 用自然宽度算平移：drawn.size.width 在带对齐约束的测量下会被撑到约束宽度，
            // 拿它减节点宽度永远是 0，平移等于没做。
            val glyphWidth = cache.naturalWidth.toFloat()
            val shift: Float = when (alignment) {
                TextAlign.End, TextAlign.Right ->
                    size.width - glyphWidth
                TextAlign.Center ->
                    (size.width - glyphWidth) / 2f
                else -> 0f
            }
            if (shift <= 0f) {
                drawText(drawn, color = resolvedColor)
            } else {
                translate(left = shift) {
                    drawText(drawn, color = resolvedColor)
                }
            }
        },
    ) { _, constraints ->
        val width = constraints.maxWidth
        // 一律用无约束测量拿「自然宽度」。
        //
        // 之前把外层 constraints 传进 measure，带 textAlign 时 TextLayoutResult.size.width
        // 会被撑到约束宽度（而不是字形实际占的宽度），拿它算平移量就少算一截：
        // 图例最后一行的 ¥2.00 比上面几行右缩 27px，就是这么来的。
        // 自然宽度只跟字符有关，跟约束无关，用它算平移才是稳的。
        fun measure(sp: Float, c: Constraints = Constraints()) = measurer.measure(
            text = annotated,
            style = if (sp == initial) textStyle else textStyle.copy(fontSize = sp.sp),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            constraints = c,
        )
        var font = initial
        var result = measure(font)
        var natural = result.size.width
        // 只有真的超出可用宽度时才缩字号；这一步仍然在测量阶段一次做完。
        if (width > 0 && width != Constraints.Infinity && natural > width) {
            font = fitAmountFontSize(font, floor, width, natural)
            result = measure(font)
            natural = result.size.width
            // 金额绝不省略号：极端窄的情况下宁可低于首选下限。
            if (natural > width) {
                font = (font * width.toFloat() / natural.toFloat() * 0.97f).coerceIn(1f, font)
                result = measure(font)
                natural = result.size.width
            }
        }
        cache.result = result
        cache.naturalWidth = natural
        // 需要对齐时，节点宽度取「可用下限」，让平移有地方发生；
        // 取 maxOf(natural, minWidth) 而不是直接用 result.size.width，
        // 就是因为后者在不同测量路径下可能不等于字形宽度。
        val wantsAlignment = alignment == TextAlign.End || alignment == TextAlign.Right ||
            alignment == TextAlign.Center
        val nodeWidth = if (wantsAlignment) {
            maxOf(natural, constraints.minWidth)
        } else {
            natural
        }
        layout(
            constraints.constrainWidth(nodeWidth),
            constraints.constrainHeight(result.size.height),
            alignmentLines = mapOf(FirstBaseline to result.firstBaseline.roundToInt(),
                LastBaseline to result.lastBaseline.roundToInt()),
        ) {}
    }
}

private class AmountLayoutResult(
    var result: TextLayoutResult? = null,
    /** 字形实际占的宽度，不含任何约束留白；平移量必须用它算。 */
    var naturalWidth: Int = 0,
)

internal fun fitAmountFontSize(current: Float, floor: Float, available: Int, intrinsic: Int): Float {
    if (intrinsic <= 0 || available <= 0) return floor
    return (current * available.toFloat() / intrinsic * 0.98f)
        .coerceAtMost(current - 0.5f).coerceAtLeast(floor)
}
