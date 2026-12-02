package com.bookkeeping.app.notification.accessibility

import android.content.Context
import android.graphics.Bitmap
import com.bookkeeping.app.data.diagnostics.DiagnosticScreenshotStore
import java.io.ByteArrayOutputStream

/**
 * Compresses the bitmap of a zero-card page and hands it to
 * [DiagnosticScreenshotStore].
 *
 * This is the only place a page bitmap becomes an export artefact, and it is
 * called from exactly one branch of the capture pipeline — the one that already
 * decided the page produced no card. Everything here is best-effort: a failed
 * write must never change the outcome of the capture, so every exception is
 * swallowed and reported as `false`.
 *
 * Sizing lives in the store ([DiagnosticScreenshotStore.MAX_EDGE_PX] /
 * [DiagnosticScreenshotStore.JPEG_QUALITY]) so the rules are testable without a
 * Bitmap and the on-disk contract is stated in one place.
 */
internal object DiagnosticFailureShots {

    /**
     * Downscale [bitmap] to at most [DiagnosticScreenshotStore.MAX_EDGE_PX] on its
     * long edge and store it as `shot_<attemptId>.jpg`.
     *
     * The source bitmap is never recycled here — the capture pipeline still owns
     * it and recycles it in its own `finally`.
     */
    fun store(context: Context, attemptId: String, bitmap: Bitmap): Boolean {
        if (attemptId.isBlank()) return false
        if (bitmap.width <= 0 || bitmap.height <= 0) return false
        val jpeg = try {
            compress(bitmap)
        } catch (_: Exception) {
            null
        } ?: return false
        if (jpeg.isEmpty()) return false
        return DiagnosticScreenshotStore.save(
            filesDir = context.applicationContext.filesDir,
            attemptId = attemptId,
            jpeg = jpeg,
            nowMs = System.currentTimeMillis(),
        ) != null
    }

    /**
     * JPEG bytes for [bitmap], longest edge at most [MAX_EDGE].
     *
     * A page already smaller than the bound is encoded as-is: upscaling would add
     * bytes without adding a readable pixel.
     */
    fun compress(
        bitmap: Bitmap,
        maxEdge: Int = DiagnosticScreenshotStore.MAX_EDGE_PX,
        quality: Int = DiagnosticScreenshotStore.JPEG_QUALITY,
    ): ByteArray? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val longEdge = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longEdge <= maxEdge || maxEdge <= 0) {
            bitmap
        } else {
            val ratio = maxEdge.toDouble() / longEdge.toDouble()
            val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
            val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
            try {
                Bitmap.createScaledBitmap(bitmap, width, height, true)
            } catch (_: Exception) {
                return null
            }
        }
        return try {
            ByteArrayOutputStream().use { out ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                    null
                } else {
                    out.toByteArray().takeIf { it.isNotEmpty() }
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            // Only recycle the copy; the caller still owns the original.
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
