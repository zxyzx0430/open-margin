package com.qingheng.app.sync

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 凭据路径的静态门禁，和功能测试分开：
 *
 * 1. `finance_sync` 里的 `token` / `token_enc` 只允许在 [SyncCredentialStore]
 *    里被读写；任何 UI、Worker、诊断代码绕过 store 都算回归。
 * 2. Android 云备份 / 换机迁移必须继续排除 `finance_sync.xml`。
 */
class SyncCredentialStorageScanTest {

    private val directTokenAccess = Regex(
        "(?:getString|putString|remove)\\(\\s*\"(token|token_enc)\"",
    )

    @Test
    fun onlyTheCredentialStoreTouchesTokenPreferences() {
        val root = sourceRoot()
        val offenders = linkedMapOf<String, MutableList<String>>()
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.name != "SyncCredentialStore.kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    if (directTokenAccess.containsMatchIn(line)) {
                        offenders.getOrPut(file.relativeTo(root).invariantSeparatorsPath) {
                            mutableListOf()
                        }.add("${index + 1}: ${line.trim()}")
                    }
                }
            }
        assertTrue(
            "Direct finance_sync token access outside SyncCredentialStore: " +
                offenders.entries.joinToString("; ") { (file, lines) ->
                    "$file -> $lines"
                },
            offenders.isEmpty(),
        )
    }

    @Test
    fun syncPreferencesStayOutOfAndroidCloudBackupAndDeviceTransfer() {
        val mainRoot = locateMainRoot()
        listOf("backup_rules.xml", "data_extraction_rules.xml").forEach { name ->
            val file = File(mainRoot, "res/xml/$name")
            assertTrue("missing backup rule file: $file", file.isFile)
            val text = file.readText()
            listOf("finance_sync.xml", "finance_sync.xml.bak").forEach { name ->
                assertTrue(
                    "$file must exclude $name",
                    text.contains("domain=\"sharedpref\" path=\"$name\""),
                )
            }
        }
    }

    /** Walk up from the package directory instead of assuming a fixed package depth. */
    private fun locateMainRoot(): File {
        var dir: File? = sourceRoot().absoluteFile
        while (dir != null) {
            if (File(dir, "res/xml/backup_rules.xml").isFile) return dir
            dir = dir.parentFile
        }
        throw AssertionError("Cannot locate src/main/res from ${sourceRoot().absoluteFile}")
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
