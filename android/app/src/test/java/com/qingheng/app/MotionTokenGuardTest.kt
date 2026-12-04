package com.qingheng.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-MOTION-1 / AC-MOTION-3 / AC-MOTION-6 的静态守门。
 *
 * 全树扫描 `com/qingheng/app` 下全部 `.kt`，不允许出现任何原始动画 API 或
 * `tween(...)` / `spring(...)` 调用点：参数与过渡必须走
 * [com.qingheng.app.ui.theme.QingMotionTokens] 的包装（QingReveal / QingFade /
 * QingAnimatedContent / animateQing* / qingScrollToItem / qingAnimateTo）。
 *
 * 名单按**输出形态**维护，不按辅助函数名枚举（PRD v13 AC-3 附注二/四）：
 * - 参数形态：`tween(...)` / `spring(...)`，含显式类型参数 `tween<Float>(160)`，
 *   含嵌在其他调用参数里的 `clock.animateTo(200f, tween(200))`；
 * - 组件默认 spec：`AnimatedVisibility(...)` / `AnimatedContent(...)` /
 *   `Crossfade(...)` / `animate*AsState(...)` / `animateContentSize(...)`；
 * - 滚动与 Animatable：`animateScrollToItem(...)` / `Animatable.animateTo(...)`；
 * - 手写帧循环与旧式动画器：`withFrameNanos { }`、`Choreographer`、`ValueAnimator`、
 *   `ObjectAnimator`、`rememberInfiniteTransition(...)`、顶层 `animate(...)`。
 *
 * 判定口径：
 * - 先剥掉 `//`、`/* ... */` 注释与字符串/字符字面量，再匹配；
 * - 定义文件用文件内 `// qing:motion-token-source` 标记排除，不按路径写死；
 * - 带标记的文件必须不超过 2 个（当前只有 QingMotionTokens.kt）；
 * - `tween(` 的匹配带单词边界，`observeBetween(` / `observeTotalExpenseBetween(`
 *   不算命中，自检见 [guardDoesNotFlagObserverNamesOrComments]；
 * - 显式类型参数不能绕过：`tween<Float>(160)` / `spring<Float>(...)` 同样命中，
 *   自检见 [guardDetectsExplicitTypeArguments]；`AnimatedContent<T>` / `Crossfade<T>`
 *   同理，见 [guardDetectsExplicitTypeArgumentsOnGenericApis]；
 * - 已确认其余规则不受泛型影响：`AnimatedVisibility`、`animate*AsState`、
 *   `animateScrollToItem`、`animateContentSize` 不是泛型函数；`animateTo` 的类型参数
 *   来自 `Animatable` 接收者，调用点不能自带类型参数；
 * - 顶层 `animate(` 只认真正以 `animate(` 开头的调用，不误报 `animate*AsState(`
 *   或 `animatedContent(`，自检见 [topLevelAnimateDoesNotMatchStateApis]；
 * - 参数里嵌套的调用同样会命中，见 [guardDetectsTweenNestedInArguments]。
 *
 * 默认命中即红。确需保留的调用点必须逐条进 [exemptions]，写清位置、为什么必须用、
 * 为什么不走 token 包装；豁免本身也受检查：规则不再命中（过期豁免）或命中数变化
 * （同文件新增调用点被顺手放行）同样判红。当前 4 条：3 处顶层 `animate(` 读数滚动
 * + `VoiceFab` 的 `withFrameNanos` 计时循环。
 *
 * **静态检查覆盖不到的部分**（按输出形态如实列出，不假装守住）：
 * - `Animatable.snapTo(...)`：单次钉位不产生过渡帧；只有外面再套时间循环才构成动画，
 *   而那种循环会被 `withFrameNanos` / `Choreographer` 规则拦住。单看 `snapTo` 无法
 *   区分「松手钉位」和「手写动画」，故不做规则，靠 review（PRD v13 AC-3 附注三）。
 * - `SystemClock` / `delay` + `snapTo` 手搓的插值：没有任何上述 API 名，静态规则看不见。
 * - `ViewPropertyAnimator` 等 Java/View 层写法、第三方库内部动画（本 cut 不新增依赖）。
 * - 名字全新的写法：名单只覆盖已知形态，新 API 要靠 review 发现后补进名单。
 * - 运行时语义：规则只能证明调用点已登记/已包装，不能证明 reduceMotion 分支真的生效；
 *   这一层由 AC-3 行为判据与 review 兜底。
 */
class MotionTokenGuardTest {

    private data class Rule(val kind: String, val regex: Regex)

    private val rules = listOf(
        // A 类：裸参数（参数位置、组件参数位置都会被行内匹配到）。
        Rule("bare tween/spring", callRegex("(?:tween|spring)")),
        // B 类：绕过 token 包装的原始动画 API。
        Rule("raw AnimatedVisibility", callRegex("AnimatedVisibility")),
        Rule("raw AnimatedContent", callRegex("AnimatedContent")),
        Rule("raw Crossfade", callRegex("Crossfade")),
        Rule(
            "raw animate*AsState",
            callRegex("animate(?:Float|Dp|Color|Int|Offset|Size|Value)AsState"),
        ),
        Rule("raw animateContentSize", callRegex("animateContentSize")),
        // C 类：程序化滚动 / 动画。animateTo 一律走 qingAnimateTo。
        Rule("raw animateScrollToItem", callRegex("animateScrollToItem")),
        Rule("raw Animatable.animateTo", callRegex("animateTo")),
        // D 类：手写帧循环 / 旧式动画器 / 顶层 animate 读数动画。命中即红，豁免见 exemptions。
        Rule("raw withFrameNanos", Regex("""\bwithFrameNanos\s*(?:<[^<>]*>\s*)?[({]""")),
        Rule("raw Choreographer", Regex("""\bChoreographer\b""")),
        Rule("raw ValueAnimator", Regex("""\bValueAnimator\b""")),
        Rule("raw ObjectAnimator", Regex("""\bObjectAnimator\b""")),
        Rule("raw rememberInfiniteTransition", callRegex("rememberInfiniteTransition")),
        Rule("top-level animate(", callRegex("animate")),
    )

    /**
     * 显式豁免名单：默认空，命中即红。每条必须写清位置、为什么必须用、为什么不走
     * token 包装；「来不及改」不算理由。豁免按「文件 + 规则 + [hits]」核对，命中数
     * 变化（同文件新增调用点/删掉旧调用点）同样判红；删到 0 的过期条目也会被
     * [noRawMotionApisOutsideMarkedSources] 判红。
     */
    private data class Exemption(
        val path: String,
        val kind: String,
        val hits: Int,
        val location: String,
        val why: String,
        val notTokenWrapped: String,
    )

    private val exemptions = listOf(
        Exemption(
            path = "ui/motion/JourneyMotion.kt",
            kind = "top-level animate(",
            hits = 1,
            location = "ui/motion/JourneyMotion.kt:56（rememberJourneyAmount）",
            why = "金额滚动读数需要按 40ms 节流逐帧采样；spec 已是 " +
                "QingMotionTokens.tweenSpec，且 reduceMotion 在 :51 直接落到终值并 return，",
            notTokenWrapped = "顶层 animate( 是带逐帧回调的挂起函数，token 的 qingAnimateTo " +
                "只包 Animatable；为它新增包装属于产品代码改动，本 cut 范围外。",
        ),
        Exemption(
            path = "ui/components/AnimatedAmountText.kt",
            kind = "top-level animate(",
            hits = 1,
            location = "ui/components/AnimatedAmountText.kt:93（LaunchedEffect 内的金额滚动）",
            why = "金额逐分滚动需要逐帧回调并按 16ms 节流；spec 是 " +
                "QingMotionTokens.kpiTween(reduceMotion)，且 reduceMotion 在 :76 直接落终值并 return。",
            notTokenWrapped = "同上：带回调的顶层 animate( 无法用 qingAnimateTo 替代；" +
                "新增包装超出本 cut 范围。",
        ),
        Exemption(
            path = "ui/components/AnimatedPercentText.kt",
            kind = "top-level animate(",
            hits = 1,
            location = "ui/components/AnimatedPercentText.kt:59（LaunchedEffect 内的百分比滚动）",
            why = "百分比滚动需要逐帧回调并按 40ms 节流；spec 是 " +
                "QingMotionTokens.kpiTween(reduceMotion)，且 reduceMotion 在 :53 直接落终值并 return。",
            notTokenWrapped = "同上：带回调的顶层 animate( 无法用 qingAnimateTo 替代；" +
                "新增包装超出本 cut 范围。",
        ),
        Exemption(
            path = "ui/components/VoiceFab.kt",
            kind = "raw withFrameNanos",
            hits = 3,
            location = "ui/components/VoiceFab.kt（LaunchedEffect(pressing) 内 3 处帧循环）",
            why = "按压计时与进度环靠真实时钟逐帧推进，是计时机制而不是过渡动画；" +
                "进度来自 QuickEntryRule.visualRingProgress(elapsed)，reduceMotion 下已量化为 4 档离散绘制。",
            notTokenWrapped = "token 的 spec 是 FiniteAnimationSpec；把 750ms 触发计时塞进动画回调" +
                "会改变触发路径，本 cut 的硬约束禁止这么做。",
        ),
    )

    /**
     * 匹配一次调用，允许 Kotlin 的显式类型参数：`tween<Float>(160)`。
     *
     * 嵌套泛型（`tween<Foo<Bar>>(...)`）不是 Compose 的真实用法，不为它设计；
     * `[^<>]*` 也确保不会跨过比较运算符吃到下一行。
     */
    private fun callRegex(namePattern: String): Regex =
        Regex("""\b$namePattern\s*(?:<[^<>]*>\s*)?\(""")

    @Test
    fun noRawMotionApisOutsideMarkedSources() {
        val root = sourceRoot()
        val marked = markedSources(root)
        assertTrue(
            "Motion source marker must appear on 1..2 files; found ${marked.size}: " +
                marked.joinToString { it.relativeTo(root).invariantSeparatorsPath },
            marked.size in 1..2,
        )

        val violations = mutableListOf<String>()
        val matchedExemptions = mutableMapOf<Exemption, Int>()
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                val text = file.readText()
                if (MARKER in text) return@forEach
                val lines = stripCommentsAndStrings(text)
                lines.forEachIndexed { index, line ->
                    for (rule in rules) {
                        if (!rule.regex.containsMatchIn(line)) continue
                        val exemption = exemptions.firstOrNull {
                            it.path == relative && it.kind == rule.kind
                        }
                        if (exemption != null) {
                            matchedExemptions[exemption] = (matchedExemptions[exemption] ?: 0) + 1
                        } else {
                            violations += "$relative:${index + 1}: ${rule.kind} -> ${line.trim()}"
                        }
                    }
                }
            }
        assertTrue(
            "Motion parameters/APIs must live in a $MARKER file and be reached through its wrappers. " +
                "Found ${violations.size} violation(s):\n" + violations.joinToString("\n"),
            violations.isEmpty(),
        )

        val stale = exemptions.filter { (matchedExemptions[it] ?: 0) == 0 }
        assertTrue(
            "Stale motion exemption(s): the rule no longer hits, remove or update the entry.\n" +
                stale.joinToString("\n") { "${it.location} -> ${it.kind}" },
            stale.isEmpty(),
        )
        val drifted = exemptions.filter {
            val actual = matchedExemptions[it] ?: 0
            actual != 0 && actual != it.hits
        }
        assertTrue(
            "Exemption hit count changed: a new raw call site may have been waved through. " +
                "Update the entry only after reviewing the new site.\n" +
                drifted.joinToString("\n") {
                    "${it.location} -> ${it.kind}: expected ${it.hits}, " +
                        "actual ${matchedExemptions[it]}"
                },
            drifted.isEmpty(),
        )
    }

    /** 豁免条目本身也要可核对：路径存在、规则名存在、理由不是「来不及改」。 */
    @Test
    fun exemptionsAreExplicitAndResolve() {
        val root = sourceRoot()
        for (exemption in exemptions) {
            assertTrue(
                "Exemption path does not exist: ${exemption.path}",
                File(root, exemption.path).isFile,
            )
            assertTrue(
                "Exemption location must start with its path: ${exemption.location}",
                exemption.location.startsWith("${exemption.path}:") ||
                    exemption.location.startsWith("${exemption.path}（") ||
                    exemption.location.startsWith("${exemption.path} "),
            )
            assertTrue(
                "Exemption kind is not a rule: ${exemption.kind}",
                rules.any { it.kind == exemption.kind },
            )
            assertTrue(
                "Exemption must expect at least one hit: ${exemption.location}",
                exemption.hits >= 1,
            )
            assertTrue(
                "Exemption needs a real reason: ${exemption.location}",
                exemption.why.length >= 20 && exemption.notTokenWrapped.length >= 20,
            )
            assertTrue(
                "Exemption cannot use a non-reason: ${exemption.location}",
                listOf("来不及", "没时间", "TODO", "暂缓").none {
                    it in exemption.why + exemption.notTokenWrapped
                },
            )
        }
    }

    /** 自检：`observeBetween(` 不含独立单词 `tween(`，注释/字符串里的示例也不该算违规。 */
    @Test
    fun guardDoesNotFlagObserverNamesOrComments() {
        val source = """
            val a = observeBetween(start, end)
            val b = observeTotalExpenseBetween(start, end)
            // 这里是注释里的 tween(160) 与 spring(...)
            /* 块注释里的 AnimatedVisibility(visible = true) */
            val copy = "tween(200) inside a string"
            val c = 1
        """.trimIndent()
        val hits = strippedHits(source)
        assertEquals(emptyList<Rule>(), hits)
    }

    /** 自检：参数位置嵌套的调用必须报红（DailyBarChart 两次漏数的形态）。 */
    @Test
    fun guardDetectsTweenNestedInArguments() {
        val source = """
            clock.animateTo(200f, tween(200))
            val enter = fadeIn(tween(240))
        """.trimIndent()
        assertEquals(
            listOf(
                "bare tween/spring",
                "raw Animatable.animateTo",
                "bare tween/spring",
            ),
            strippedHits(source).map { it.kind },
        )
    }

    /** 自检：显式类型参数不能绕过；`tween<Float>(160)` / `spring<Float>(...)` 必须报红。 */
    @Test
    fun guardDetectsExplicitTypeArguments() {
        val source = """
            val spec = tween<Float>(160)
            val s = spring<Float>(stiffness = 400f)
        """.trimIndent()
        assertEquals(
            listOf("bare tween/spring", "bare tween/spring"),
            strippedHits(source).map { it.kind },
        )
    }

    /** 自检：泛型动画 API 的显式类型参数同样要报红。 */
    @Test
    fun guardDetectsExplicitTypeArgumentsOnGenericApis() {
        val source = """
            AnimatedContent<StatsTab>(targetState = tab) { }
            Crossfade<StatsTab>(targetState = tab) { }
        """.trimIndent()
        assertEquals(
            listOf("raw AnimatedContent", "raw Crossfade"),
            strippedHits(source).map { it.kind },
        )
    }

    /** 自检：护栏确实能抓到真实违规，避免正则写坏后「永远绿」。 */
    @Test
    fun guardDetectsRealViolations() {
        val source = """
            val spec = tween(160)
            AnimatedVisibility(visible = true) { }
            animateScrollToItem(3)
            progress.animateTo(1f, spec)
        """.trimIndent()
        assertEquals(
            listOf(
                "bare tween/spring",
                "raw AnimatedVisibility",
                "raw animateScrollToItem",
                "raw Animatable.animateTo",
            ),
            strippedHits(source).map { it.kind },
        )
    }

    /** 自检：顶层 `animate(` 只认逐帧回调调用，不误报 `animate*AsState(` / `animatedContent(`。 */
    @Test
    fun topLevelAnimateDoesNotMatchStateApis() {
        val regex = rules.first { it.kind == "top-level animate(" }.regex
        assertTrue(regex.containsMatchIn("animate(0f, 1f, animationSpec = spec) { value, _ -> }"))
        assertFalse(regex.containsMatchIn("animateFloatAsState(targetValue = 1f, label = \"x\")"))
        assertFalse(regex.containsMatchIn("animatedContent(color = Color.Red) { }"))
    }

    /** 自检：手写帧循环与旧式动画器必须报红（VoiceFab 漏扫的形态）。 */
    @Test
    fun guardDetectsHandWrittenFrameLoopsAndLegacyAnimators() {
        val source = """
            withFrameNanos { }
            Choreographer.getInstance().postFrameCallback { }
            ValueAnimator.ofFloat(0f, 1f)
            ObjectAnimator.ofFloat(view, "alpha", 0f, 1f)
            rememberInfiniteTransition(label = "pulse")
        """.trimIndent()
        assertEquals(
            listOf(
                "raw withFrameNanos",
                "raw Choreographer",
                "raw ValueAnimator",
                "raw ObjectAnimator",
                "raw rememberInfiniteTransition",
            ),
            strippedHits(source).map { it.kind },
        )
    }

    private fun strippedHits(source: String): List<Rule> =
        stripCommentsAndStrings(source).flatMap { line -> rules.filter { it.regex.containsMatchIn(line) } }

    private fun markedSources(root: File): List<File> =
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && MARKER in it.readText() }
            .toList()

    /**
     * 按行剥离注释与字符串，保留行号。
     *
     * 字符串模板 `${...}` 会被整体剥掉：模板里嵌动画调用属于极端写法，当前源码没有。
     */
    private fun stripCommentsAndStrings(text: String): List<String> {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '/' && i + 1 < text.length && text[i + 1] == '/' -> {
                    i += 2
                    while (i < text.length && text[i] != '\n') i++
                }
                c == '/' && i + 1 < text.length && text[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < text.length && !(text[i] == '*' && text[i + 1] == '/')) {
                        if (text[i] == '\n') out.append('\n')
                        i++
                    }
                    i = (i + 2).coerceAtMost(text.length)
                }
                text.startsWith("\"\"\"", i) -> {
                    i += 3
                    while (i + 2 < text.length && !text.startsWith("\"\"\"", i)) {
                        if (text[i] == '\n') out.append('\n')
                        i++
                    }
                    i = (i + 3).coerceAtMost(text.length)
                }
                c == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\n') out.append('\n')
                        if (text[i] == '\\') i++
                        i++
                    }
                    i = (i + 1).coerceAtMost(text.length)
                }
                c == '\'' -> {
                    i++
                    while (i < text.length && text[i] != '\'') {
                        if (text[i] == '\n') out.append('\n')
                        if (text[i] == '\\') i++
                        i++
                    }
                    i = (i + 1).coerceAtMost(text.length)
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.lines()
    }

    private fun sourceRoot(): File {
        val direct = listOf(
            File("src/main/java/com/qingheng/app"),
            File("app/src/main/java/com/qingheng/app"),
            File("android/app/src/main/java/com/qingheng/app"),
        )
        direct.firstOrNull { it.isDirectory }?.let { return it }
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, "android/app/src/main/java/com/qingheng/app")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile ?: break
        }
        throw AssertionError(
            "Cannot locate main sources from ${System.getProperty("user.dir")}; looked for " +
                direct.joinToString { it.path },
        )
    }

    private companion object {
        const val MARKER = "// qing:motion-token-source"
    }
}
