package com.bookkeeping.app.notification

/**
 * Android-independent contract for opening one pending capture candidate from its
 * review notification.
 *
 * The notification body tap must always open the app (and that candidate), no matter
 * which quick actions the policy granted. Request codes are derived from the candidate
 * UUID so two notifications for two different candidates never share a PendingIntent.
 */
internal object CaptureReviewOpenContract {
    const val EXTRA_CANDIDATE_ID = "com.bookkeeping.app.notification.extra.CANDIDATE_ID"

    // 3000 keeps review PendingIntents out of the 2000-based transaction-open range.
    private const val REVIEW_OPEN_REQUEST_CODE = 3000
    private const val CANDIDATE_ID_REQUEST_CODE_MASK = 0x7FFF_FFFF

    /** PendingIntent request codes are Ints; masking the hash keeps them non-negative. */
    fun requestCode(candidateId: String): Int =
        REVIEW_OPEN_REQUEST_CODE xor (candidateId.hashCode() and CANDIDATE_ID_REQUEST_CODE_MASK)

    /** Keep Android Intent access at the boundary so this extraction rule is JVM-testable. */
    inline fun candidateIdFromExtra(
        hasExtra: Boolean,
        getStringExtra: () -> String?,
    ): String? = if (hasExtra) getStringExtra() else null
}

/** A uniquely sequenced notification event; the sequence permits repeated opens of the same candidate. */
data class CaptureReviewOpenRequest(
    val candidateId: String,
    val sequence: Long,
)
