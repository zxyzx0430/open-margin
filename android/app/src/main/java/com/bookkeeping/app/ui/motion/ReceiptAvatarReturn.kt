package com.bookkeeping.app.ui.motion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.bookkeeping.app.ui.theme.rememberReduceMotion
import kotlinx.coroutines.CancellationException
import kotlin.math.ceil
import kotlin.math.floor

/** Geometry is deliberately not snapshot state: recording visible rows must not recompose the ledger. */
internal class ReceiptRowAnchors {
    private val rows = mutableMapOf<Long, LayoutCoordinates>()

    fun register(id: Long, coordinates: LayoutCoordinates) {
        rows[id] = coordinates
    }

    fun unregister(id: Long, expected: LayoutCoordinates?) {
        if (rows[id] === expected) rows.remove(id)
    }

    fun visibleBounds(id: Long): Rect? = rows[id]?.visibleReceiptBounds()
}

private fun LayoutCoordinates.visibleReceiptBounds(): Rect? {
    val full = journeyScreenBounds() ?: return null
    val clipped = boundsInWindow()
    return full.takeIf { receiptAvatarVisible(it.width, it.height, clipped.width, clipped.height) }
}

internal fun receiptAvatarVisible(width: Float, height: Float, visibleW: Float, visibleH: Float): Boolean =
    width > 0f && height > 0f && visibleW >= width * 0.85f && visibleH >= height * 0.85f

internal val LocalReceiptRowAnchors = staticCompositionLocalOf<ReceiptRowAnchors?> { null }
internal val LocalReceiptAnchor = staticCompositionLocalOf<(() -> Rect?)?> { null }

@OptIn(ExperimentalMaterial3Api::class)
internal class ReceiptSheetDriver(val state: SheetState) {
    var heightPx by mutableIntStateOf(0)
}

internal val LocalReceiptSheetDriver = staticCompositionLocalOf<ReceiptSheetDriver?> { null }

/** Same physical progress for a drag, a cancellation spring, and a confirmed dismiss. */
internal fun receiptDragFraction(offset: Float, expandedOffset: Float, sheetHeight: Float): Float =
    if (!offset.isFinite() || !expandedOffset.isFinite() || sheetHeight <= 0f) 0f
    else ((offset - expandedOffset) / sheetHeight).coerceIn(0f, 1f)

internal fun receiptAvatarPose(from: Rect, to: Rect, dragFraction: Float): Rect {
    // Reach the destination just before the sheet exits. Hand off pixels to the real row.
    val t = (dragFraction / 0.87f).coerceIn(0f, 1f)
    fun mix(a: Float, b: Float): Float = a + (b - a) * t
    return Rect(mix(from.left, to.left), mix(from.top, to.top), mix(from.right, to.right), mix(from.bottom, to.bottom))
}

internal fun receiptAvatarOpacity(dragFraction: Float): Float =
    (1f - (dragFraction - 0.87f) / 0.13f).coerceIn(0f, 1f)

private class ReceiptAvatarGhost : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val target = RectF()
    private var bitmap: Bitmap? = null
    private val screenLocation = IntArray(2)

    fun update(host: View, data: Bitmap, rect: Rect, opacity: Float) {
        host.getLocationOnScreen(screenLocation)
        target.set(
            rect.left - screenLocation[0], rect.top - screenLocation[1],
            rect.right - screenLocation[0], rect.bottom - screenLocation[1],
        )
        // Limit decor invalidation to the moving avatar; the dimmed ledger is not repainted.
        setBounds(
            floor(target.left).toInt(), floor(target.top).toInt(),
            ceil(target.right).toInt(), ceil(target.bottom).toInt(),
        )
        bitmap = data
        paint.alpha = (255 * opacity).toInt().coerceIn(0, 255)
        invalidateSelf()
    }

    fun clear() {
        if (bitmap == null) return
        bitmap = null
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        bitmap?.let { canvas.drawBitmap(it, null, target, paint) }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private data class ReceiptNativeFrame(val canTrack: Boolean, val offset: Float, val height: Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Modifier.receiptAvatarReturn(portraitKey: Any?): Modifier {
    val source = LocalReceiptAnchor.current ?: return this
    val driver = LocalReceiptSheetDriver.current ?: return this
    if (rememberReduceMotion()) return this

    val composeView = LocalView.current
    // The modal uses a separate window. The decor overlay renders above its scrim and
    // rounded surface, and contributes neither touch handling nor accessibility nodes.
    val decor = (composeView.parent as? DialogWindowProvider)?.window?.decorView ?: return this
    val layer = rememberGraphicsLayer()
    val ghost = remember(decor) { ReceiptAvatarGhost() }
    val heroCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val epsilon = with(LocalDensity.current) { 0.5.dp.toPx() }
    var ghostVisible by remember(decor, portraitKey) { mutableStateOf(false) }

    DisposableEffect(decor, ghost) {
        decor.overlay.add(ghost)
        onDispose {
            ghost.clear()
            decor.overlay.remove(ghost)
        }
    }

    LaunchedEffect(decor, driver, portraitKey, source) {
        // A snapshot of only the merchant icon, in memory, not a screenshot of the receipt.
        var avatar: Bitmap? = null
        var returnStart: Rect? = null
        var armed = false
        fun resetGhost() {
            ghost.clear()
            ghostVisible = false
            returnStart = null
        }
        try {
            snapshotFlow {
                ReceiptNativeFrame(
                    canTrack = driver.state.currentValue == SheetValue.Expanded,
                    offset = try { driver.state.requireOffset() } catch (_: IllegalStateException) { Float.NaN },
                    height = driver.heightPx,
                )
            }.collect { frame ->
                val rootHeight = composeView.height
                if (!frame.offset.isFinite() || frame.height <= 0 || rootHeight <= 0) {
                    resetGhost()
                    return@collect
                }
                val expandedOffset = (rootHeight - frame.height).coerceAtLeast(0).toFloat()
                val drag = receiptDragFraction(frame.offset, expandedOffset, frame.height.toFloat())
                val displacement = drag * frame.height
                if (frame.canTrack && displacement <= epsilon) {
                    armed = true
                    resetGhost()
                    if (avatar == null && layer.size.width > 0 && layer.size.height > 0) {
                        avatar = try {
                            layer.toImageBitmap().asAndroidBitmap()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null // Renderer has not recorded a layer; retain the normal sheet.
                        }
                    }
                    return@collect
                }
                val to = source()
                val data = avatar
                if (!armed || to == null || data == null) {
                    resetGhost()
                    return@collect
                }
                val from = returnStart ?: heroCoordinates[0]?.visibleReceiptBounds()?.let { current ->
                    Rect(current.left, current.top - displacement, current.right, current.bottom - displacement)
                }?.also { returnStart = it }
                if (from == null) {
                    resetGhost()
                    return@collect
                }
                ghost.update(decor, data, receiptAvatarPose(from, to, drag), receiptAvatarOpacity(drag))
                ghostVisible = true
            }
        } finally {
            resetGhost()
        }
    }

    return onGloballyPositioned { heroCoordinates[0] = it }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            if (!ghostVisible) drawLayer(layer)
        }
}
