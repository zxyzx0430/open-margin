package com.qingheng.app.ui.navigation

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.rememberReduceMotion

@OptIn(ExperimentalSharedTransitionApi::class)
internal data class QingLedgerTransition(
    val scope: SharedTransitionScope,
    val visibility: AnimatedVisibilityScope,
    val id: Long,
)

@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalQingLedgerTransition = staticCompositionLocalOf<QingLedgerTransition?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.qingLedgerContainer(id: Long): Modifier {
    val transition = LocalQingLedgerTransition.current ?: return this
    if (transition.id != id || rememberReduceMotion()) return this
    val transform = BoundsTransform { _, _ -> QingMotionTokens.motionStandard.spec(false) }
    return with(transition.scope) {
        this@qingLedgerContainer.sharedBounds(
            sharedContentState = rememberSharedContentState("ledger-container:$id"),
            animatedVisibilityScope = transition.visibility,
            boundsTransform = transform,
            // reduceMotion 在上面的 early return 里已经拦掉整条共享元素路径，
            // 这里的 false 不会被任何动画分支看到。
            enter = QingMotionTokens.fadeEnter(reduceMotion = false, QingMotionTokens.durationQuick),
            exit = QingMotionTokens.fadeExit(reduceMotion = false, QingMotionTokens.durationHairline),
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(18.dp)),
        )
    }
}
