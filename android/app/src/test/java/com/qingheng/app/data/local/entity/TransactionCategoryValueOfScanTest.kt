package com.qingheng.app.data.local.entity

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static gate for category parsing.
 *
 * Category keys in the ledger are first-class strings: they may be built-in enum
 * names, custom catalog ids, or server-only built-ins that this app version does
 * not know. `TransactionCategory.valueOf` throws on every key that is not an
 * enum member, so a new call site silently turns a valid category into OTHER (or
 * crashes), which is exactly the regression the catalog work removes.
 *
 * Adding a call site is only allowed for genuine built-in preset parsing or a
 * one-time migration that has already proved the value must be an enum. Add the
 * exact source line to [allowedSites] with a comment explaining why.
 */
class TransactionCategoryValueOfScanTest {

    private val callSite = Regex("""TransactionCategory\s*\.\s*valueOf\s*\(""")

    /** Exact trimmed source lines that may keep `valueOf`, with a reason in review. */
    private val allowedSites: Set<String> = emptySet()

    @Test
    fun categoryKeysAreNeverParsedWithValueOf() {
        val root = sourceRoot()
        val offenders = mutableListOf<String>()
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("//") ||
                        trimmed.startsWith("*") ||
                        trimmed.startsWith("/*")
                    ) {
                        return@forEachIndexed
                    }
                    if (callSite.containsMatchIn(line) && trimmed !in allowedSites) {
                        offenders.add(
                            "${file.relativeTo(root).invariantSeparatorsPath}:${index + 1}: $trimmed",
                        )
                    }
                }
            }
        assertTrue(
            "TransactionCategory.valueOf rejects valid custom category keys; " +
                "use fromKeyOrNull/entries for display fallbacks: " +
                offenders.joinToString("; "),
            offenders.isEmpty(),
        )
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
            "Cannot locate main sources from ${System.getProperty("user.dir")}",
        )
    }
}
