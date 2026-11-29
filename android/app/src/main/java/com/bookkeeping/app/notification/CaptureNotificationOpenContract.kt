package com.bookkeeping.app.notification

/** Android-independent contract for opening the transaction saved by a capture notification. */
internal object CaptureNotificationOpenContract {
    const val EXTRA_TRANSACTION_ID = "com.bookkeeping.app.notification.extra.TRANSACTION_ID"

    private const val OPEN_APP_REQUEST_CODE = 2000
    private const val TRANSACTION_ID_REQUEST_CODE_MASK = 0x7FFF_FFFFL

    /**
     * PendingIntent request codes are Ints. The lower 31 bits are unique while positive
     * Room IDs stay below 2^31, unlike the old fixed code (or a 16-bit mask).
     */
    fun requestCode(transactionId: Long): Int =
        OPEN_APP_REQUEST_CODE xor (transactionId and TRANSACTION_ID_REQUEST_CODE_MASK).toInt()

    /** Keep Android Intent access at the boundary so this extraction rule is JVM-testable. */
    inline fun transactionIdFromExtra(
        hasExtra: Boolean,
        getLongExtra: () -> Long,
    ): Long? = if (hasExtra) getLongExtra() else null
}

/** A uniquely sequenced notification event; the sequence permits repeated opens of the same ID. */
data class CaptureNotificationOpenRequest(
    val transactionId: Long,
    val sequence: Long,
)
