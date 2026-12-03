package com.bookkeeping.app.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import com.bookkeeping.app.ui.motion.LocalReceiptSheetDriver
import com.bookkeeping.app.ui.motion.ReceiptSheetDriver
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import com.bookkeeping.app.ui.theme.QingRadiusTokens
import com.bookkeeping.app.ui.theme.qingColors

@OptIn(ExperimentalMaterial3Api::class)
internal fun qingSheetCanChange(target: SheetValue, canDismiss: Boolean): Boolean =
    target != SheetValue.Hidden || canDismiss

/** One modal physics model. Material3 nested scroll hands downward overscroll
 * from the content to the panel and settles with the release velocity.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QingGestureSheet(
    onDismissRequest: () -> Unit,
    canDismiss: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    QingGestureSheetImpl(onDismissRequest, canDismiss, false) { content() }
}

/** Receipt variant still uses Material3 to own the scroll/drag, scrim and Back behavior. */
@Composable
internal fun QingReceiptGestureSheet(
    onDismissRequest: () -> Unit,
    canDismiss: Boolean,
    trackAvatar: Boolean,
    content: @Composable ColumnScope.(requestClose: () -> Unit) -> Unit,
) {
    QingGestureSheetImpl(onDismissRequest, canDismiss, trackAvatar, content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QingGestureSheetImpl(
    onDismissRequest: () -> Unit,
    canDismiss: Boolean,
    trackReceipt: Boolean,
    content: @Composable ColumnScope.(requestClose: () -> Unit) -> Unit,
) {
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    val latestCanDismiss by rememberUpdatedState(canDismiss)
    val state = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { qingSheetCanChange(it, latestCanDismiss) },
    )
    val driver = remember(state, trackReceipt) { if (trackReceipt) ReceiptSheetDriver(state) else null }
    val scope = rememberCoroutineScope()
    val closeJob = remember(state) { arrayOfNulls<Job>(1) }
    val close: () -> Unit = {
        if (latestCanDismiss && closeJob[0]?.isActive != true) {
            closeJob[0] = scope.launch {
                state.hide()
                if (!state.isVisible && latestCanDismiss) latestDismiss()
            }
        }
    }
    ModalBottomSheet(
        modifier = if (driver != null) Modifier.onSizeChanged { driver.heightPx = it.height } else Modifier,
        onDismissRequest = { if (latestCanDismiss) latestDismiss() },
        sheetState = state,
        shape = RoundedCornerShape(topStart = QingRadiusTokens.radiusHero, topEnd = QingRadiusTokens.radiusHero),
        containerColor = qingColors.surfaceSheet,
        scrimColor = Color.Black.copy(alpha = 0.32f),
        dragHandle = { QingSheetGrabber() },
        content = {
            CompositionLocalProvider(LocalReceiptSheetDriver provides driver) {
                content(close)
            }
        },
    )
}
