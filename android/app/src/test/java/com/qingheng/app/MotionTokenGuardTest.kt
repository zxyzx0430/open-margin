package com.qingheng.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-MOTION-1 / AC-MOTION-3 的静态守门。
 *
 * 全树扫描 `com/qingheng/app` 下全部 `.kt`，不允许出现任何原始动画 API 或
 * `tween(...)` / `spring(...)` 调用点：参数与过渡必须走
 * [com.qingheng.app.ui.theme.QingMotionTokens] 的包装（QingReveal / QingFade /
 * QingAnimatedContent / animateQing* / qingScrollToItem / qingAnimateTo）。
 *
 * 判定口径：
 * - 先剥掉 `//`、`/* ... */` 注释与字符串/字符字面量，再匹配；
 * - 定义文件用文件内 `// qing:motion-token-source` 标记排除，不按路径写死；
 * - 带标记的文件必须不超过 2 个（当前只有 QingMotionTokens.kt）；
 * - `tween(` 的匹配带单词边界，`observeBetween(` / `observeTotalExpenseBetween(`
 *   不算命中，自检见 [guardDoesNotFlagObserverNamesOrComments]；
 * - 参数里嵌套的调用（`clock.animateTo(..., tween(200))`、`fadeIn(tween(240))`）
 *   同样会命中，自检见 [guardDetectsTweenNestedInArguments]。
 *
 * **静态检查覆盖不到的类型**（如实列出，避免给 QA 假的安全感）：
 * - D 类：自定义 Modifier 内部用 `Animatable` + `snapTo`/`withFrameNanos` 手写的动画
 *   （如 `qingPressFeedback`），没有 `tween/spring` 字面量，也不是 `animate*AsState`；
 * - 顶层 `animate(...)`（当前 JourneyMotion 用它跑金额滚动，spec 来自 token，但漏传
 *   spec 时会退回默认弹簧）；
 * - `rememberInfiniteTransition`、`withFrameNanos` 循环；
 * - Android View 动画 / 第三方库内部的动画。
 *
 * 以上只能靠 code review 兜底；D 类尤其如此 —— 检查不到就写「检查不到，靠
 * code review」，不要假装守住。
 */
class MotionTokenGuardTest {

    private data class Rule(val kind: String, val regex: Regex)

    private val rules = listOf(
        // A 类：裸参数（参数位置、组件参数位置都会被行内匹配到）。
        Rule("bare tween/spring", Regex("""\b(tween|spring)\s*\(""")),
        // B 类：绕过 token 包装的原始动画 API。
        Rule("raw AnimatedVisibility", Regex("""\bAnimatedVisibility\s*\(""")),
        Rule("raw AnimatedContent", Regex("""\bAnimatedContent\s*\(""")),
        Rule("raw Crossfade", Regex("""\bCrossfade\s*\(""")),
        Rule(
            "raw animate*AsState",
            Regex("""\banimate(?:Float|Dp|Color|Int|Offset|Size|Value)AsState\s*\("""),
        ),
        Rule("raw animateContentSize", Regex("""\banimateContentSize\s*\(""")),
        // C 类：程序化滚动 / 动画。animateTo 一律走 qingAnimateTo。
        Rule("raw animateScrollToItem", Regex("""\banimateScrollToItem\s*\(""")),
        Rule("raw Animatable.animateTo", Regex("""\banimateTo\s*\(""")),
    )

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
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                val text = file.readText()
                if (MARKER in text) return@forEach
                val lines = stripCommentsAndStrings(text)
                lines.forEachIndexed { index, line ->
                    for (rule in rules) {
                        if (rule.regex.containsMatchIn(line)) {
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
