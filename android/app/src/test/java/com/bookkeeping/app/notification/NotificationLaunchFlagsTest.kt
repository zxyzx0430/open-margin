package com.bookkeeping.app.notification

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the launch flags on every notification that opens the app.
 *
 * Why a source scan instead of a unit test on the builders: `PendingIntent`
 * delivery is framework behaviour no JVM test can execute. What *can* be
 * checked is the invariant that made notifications dead on arrival — a
 * `PendingIntent.getActivity` built from a Service/Worker context without
 * `FLAG_ACTIVITY_NEW_TASK` never starts the activity; the system drops the tap
 * silently, so the user sees a notification that ignores taps.
 *
 * That bug shipped twice (the ongoing capture-service notification and the
 * subscription reminder). This test fails the build if it comes back.
 *
 * The scan is deliberately narrow. An earlier version looked for NEW_TASK
 * anywhere in the file and was useless: CaptureStatusNotifier also sets
 * NEW_TASK on its unrelated "open notification settings" intent, so removing
 * the flag from the open-app intent still left the file "clean" and the test
 * stayed green. Each check below therefore binds to the Intent that actually
 * targets MainActivity.
 */
class NotificationLaunchFlagsTest {

    /**
     * Resolves the main source root the same way TranslationCoverageTest does:
     * Gradle's unit-test working directory is not stable across build paths, so
     * try the likely candidates and walk up from the reported cwd before giving
     * up loudly. A silently empty scan would make this whole test vacuous.
     */
    private fun appSourceRoot(): File {
        val candidates = listOf(
            File("src/main/java/com/bookkeeping/app"),
            File("app/src/main/java/com/bookkeeping/app"),
            File("android/app/src/main/java/com/bookkeeping/app"),
        )
        candidates.firstOrNull { it.isDirectory }?.let { return it }

        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(6) {
            val candidate = File(dir, "android/app/src/main/java/com/bookkeeping/app")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile ?: return@repeat
        }
        throw AssertionError(
            "Cannot locate main sources from ${System.getProperty("user.dir")}; " +
                "looked for src/main/java/com/bookkeeping/app from the working directory upwards",
        )
    }

    private fun ktFilesIn(vararg relativeDirs: String): List<File> {
        val root = appSourceRoot()
        return relativeDirs
            .map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.listFiles { f -> f.extension == "kt" }?.toList().orEmpty() }
    }

    /**
     * Returns the source text of the `Intent(... MainActivity ...) { ... }`
     * block, from the constructor to the closing brace that ends its `apply`
     * lambda. Returns null when the file never builds an app-opening intent.
     *
     * Brace counting is enough here: these initialisers are a flat list of
     * assignments, and splitting on the lambda's closing brace is far more
     * robust than a regex over the flag expression itself.
     */
    private fun mainActivityIntentBlock(text: String): String? {
        val marker = "Intent("
        var from = 0
        while (true) {
            val start = text.indexOf(marker, from).takeIf { it >= 0 } ?: return null
            val window = text.substring(start, minOf(text.length, start + 400))
            if (!window.contains("MainActivity::class.java")) {
                from = start + marker.length
                continue
            }
            val braceStart = text.indexOf('{', start)
            if (braceStart < 0) return window
            var depth = 0
            for (i in braceStart until text.length) {
                when (text[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(start, i + 1)
                    }
                }
            }
            return text.substring(start)
        }
    }

    @Test
    fun everyAppOpeningNotificationIntentCarriesNewTask() {
        val dirs = listOf("notification", "capture/screenshot", "update")
        val checked = mutableListOf<String>()
        val offenders = mutableListOf<String>()

        for (file in ktFilesIn(*dirs.toTypedArray())) {
            val block = mainActivityIntentBlock(file.readText()) ?: continue
            checked += file.name
            // Only intents that are handed to a PendingIntent matter here; a
            // plain startActivity from an Activity context does not need the flag.
            if (!file.readText().contains("PendingIntent.getActivity")) continue
            if (!block.contains("FLAG_ACTIVITY_NEW_TASK")) offenders += file.name
        }

        // Guard the guard: an empty scan would make this test pass vacuously.
        assertTrue(
            "Expected to find files building an Intent(MainActivity::class.java) for a " +
                "notification PendingIntent, found none — the scan is broken, not the code",
            checked.isNotEmpty(),
        )
        assertTrue(
            "These files open MainActivity from a notification PendingIntent without " +
                "FLAG_ACTIVITY_NEW_TASK; tapping them does nothing: $offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun thePreviouslyDeadNotificationsAreInsideTheScan() {
        // Pin the two files whose taps used to be dead, so a rename or a move
        // cannot quietly take them out of the scan above.
        val withAppIntent = ktFilesIn("notification", "capture/screenshot", "update")
            .filter { mainActivityIntentBlock(it.readText()) != null }
            .map { it.name }
        assertTrue(
            "CaptureStatusNotifier.kt must be part of the launch-flag scan, saw $withAppIntent",
            "CaptureStatusNotifier.kt" in withAppIntent,
        )
        assertTrue(
            "SubscriptionReminderWorker.kt must be part of the launch-flag scan, saw $withAppIntent",
            "SubscriptionReminderWorker.kt" in withAppIntent,
        )
    }
}
