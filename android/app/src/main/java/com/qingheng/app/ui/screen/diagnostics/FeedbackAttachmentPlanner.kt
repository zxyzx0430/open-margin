package com.qingheng.app.ui.screen.diagnostics

import java.io.File

/** One screenshot that may be attached to a feedback report. */
internal data class FeedbackShotSource(
    val file: File,
    val attemptId: String,
    val capturedAtMs: Long,
    val source: String,
)

/** A screenshot chosen for this send, measured after compression. */
internal data class PlannedAttachment(
    val source: FeedbackShotSource,
    val bytes: Long,
)

/**
 * Pure selection rules for the screenshots a feedback report carries.
 *
 * Kept free of Android types so the budget and ordering rules are unit
 * testable: the client must never build a package the server rejects, and the
 * count the user sees must be the count that gets sent.
 */
internal object FeedbackAttachmentPlanner {
    /** 7.5 MiB: the whole request body, multipart framing and log text included. */
    const val MAX_PACKAGE_BYTES = 7_864_320L

    /** Boundaries, part headers and the JSON payload's own overhead. */
    const val FRAMING_OVERHEAD_BYTES = 65_536L

    const val MAX_EDGE_PX = 1080
    const val JPEG_QUALITY = 80

    /** Below this, adding one more screenshot cannot help; stop compressing. */
    const val MIN_USEFUL_BYTES = 100_000L

    fun attachmentBudget(reservedBytes: Long): Long =
        (MAX_PACKAGE_BYTES - FRAMING_OVERHEAD_BYTES - reservedBytes.coerceAtLeast(0L)).coerceAtLeast(0L)

    fun newestFirst(shots: List<FeedbackShotSource>): List<FeedbackShotSource> =
        shots.sortedWith(
            compareByDescending<FeedbackShotSource> { it.capturedAtMs }
                .thenByDescending { it.attemptId },
        )

    fun dedupe(shots: List<FeedbackShotSource>): List<FeedbackShotSource> {
        val seen = HashSet<String>()
        return shots.filter { seen.add(it.attemptId) }
    }

    /**
     * Newest first, skipping any single screenshot that cannot fit the
     * remaining budget, and stopping once no useful room is left.
     */
    fun select(
        shots: List<FeedbackShotSource>,
        budgetBytes: Long,
        sizeOf: (FeedbackShotSource) -> Long?,
    ): List<PlannedAttachment> {
        if (budgetBytes <= 0L) return emptyList()
        val selected = ArrayList<PlannedAttachment>()
        var used = 0L
        for (shot in newestFirst(shots)) {
            if (budgetBytes - used < MIN_USEFUL_BYTES) break
            val bytes = sizeOf(shot) ?: continue
            if (bytes <= 0L) continue
            if (used + bytes > budgetBytes) continue
            used += bytes
            selected.add(PlannedAttachment(shot, bytes))
        }
        return selected
    }

    /** A bare file name that cannot escape the cache directory. */
    fun safeName(attemptId: String): String {
        val cleaned = attemptId
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(80)
            .trim('.', '_')
        return cleaned.ifEmpty { "shot" }
    }
}
