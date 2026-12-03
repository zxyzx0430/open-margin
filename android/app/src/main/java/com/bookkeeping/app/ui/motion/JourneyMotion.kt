package com.bookkeeping.app.ui.motion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.bookkeeping.app.ui.theme.rememberReduceMotion
import kotlin.math.roundToLong

internal val JourneyEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
internal const val JourneyResponse = 200
internal const val JourneyTransfer = 290

internal fun journeyCentsAt(from: Long, to: Long, fraction: Float): Long = when {
    fraction <= 0f -> from
    fraction >= 1f -> to
    else -> (from.toDouble() + (to.toDouble() - from.toDouble()) * fraction)
        .roundToLong().coerceIn(minOf(from, to), maxOf(from, to))
}

/** Show a trustworthy value on first composition; animate only changes of the same comparison. */
@Composable
internal fun rememberJourneyAmount(
    target: Long,
    context: Any? = Unit,
    enabled: Boolean = true,
): Long {
    val reduced = rememberReduceMotion()
    var shown by remember(context, enabled, reduced) { mutableLongStateOf(target) }
    LaunchedEffect(context, target, enabled, reduced) {
        val from = shown
        if (!enabled || reduced || from == target) {
            shown = target
            return@LaunchedEffect
        }
        var lastSample = 0L
        animate(0f, 1f, animationSpec = tween(JourneyResponse, easing = JourneyEase)) { fraction, _ ->
            val now = System.nanoTime()
            if (now - lastSample >= 40_000_000L) {
                val next = journeyCentsAt(from, target, fraction)
                if (next != shown) shown = next
                lastSample = now
            }
        }
        shown = target
    }
    return if (enabled && !reduced) shown else target
}

@Composable
internal fun Modifier.journeyPulse(event: Any?, active: Boolean, onFirst: Boolean = false): Modifier {
    val reduced = rememberReduceMotion()
    val pulse = remember { Animatable(0f) }
    var previous by remember { mutableStateOf(if (onFirst) Any() else event) }
    LaunchedEffect(event, active, reduced) {
        val changed = previous != event
        previous = event
        if (!active || reduced) pulse.snapTo(0f)
        else if (changed) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, tween(JourneyTransfer, easing = JourneyEase))
        }
    }
    return if (active && !reduced) graphicsLayer {
        val scale = 1f + 0.075f * pulse.value
        scaleX = scale
        scaleY = scale
    } else this
}

@Composable
internal fun JourneyFold(visible: Boolean, content: @Composable () -> Unit) {
    val reduced = rememberReduceMotion()
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(if (reduced) snap() else tween(JourneyResponse, easing = JourneyEase)) +
            fadeIn(if (reduced) snap() else tween(160)),
        exit = shrinkVertically(if (reduced) snap() else tween(160, easing = JourneyEase)) +
            fadeOut(if (reduced) snap() else tween(100)),
    ) { content() }
}

internal val LocalJourneyAvatarOrigin = staticCompositionLocalOf<Rect?> { null }

/** Screen coordinates bridge the separate Android windows without reparenting the modal sheet. */
internal fun LayoutCoordinates.journeyScreenBounds(): Rect? {
    if (!isAttached || size.width <= 0 || size.height <= 0) return null
    val origin = localToScreen(Offset.Zero)
    if (origin == Offset.Unspecified || !origin.x.isFinite() || !origin.y.isFinite()) return null
    return Rect(origin.x, origin.y, origin.x + size.width, origin.y + size.height)
}

@Composable
internal fun Modifier.journeyAvatarEntry(origin: Rect?): Modifier {
    val reduced = rememberReduceMotion()
    if (origin == null || reduced) return this
    val maxX = with(LocalDensity.current) { 180.dp.toPx() }
    val maxY = with(LocalDensity.current) { 92.dp.toPx() }
    val progress = remember(origin) { Animatable(0f) }
    var target by remember(origin) { mutableStateOf<Rect?>(null) }
    LaunchedEffect(origin, target != null) {
        if (target != null) progress.animateTo(1f, tween(JourneyTransfer, easing = JourneyEase))
    }
    return onGloballyPositioned { if (target == null) target = it.journeyScreenBounds() }
        .graphicsLayer {
            val destination = target
            if (destination != null) {
                val remaining = 1f - progress.value
                val offset = origin.center - destination.center
                translationX = offset.x.coerceIn(-maxX, maxX) * remaining
                translationY = offset.y.coerceIn(-maxY, maxY) * remaining
                val ratio = if (destination.width > 0f) (origin.width / destination.width).coerceIn(0.6f, 1f) else 1f
                scaleX = 1f - (1f - ratio) * remaining
                scaleY = scaleX
            }
        }
}

/** The drag and snap physics remain owned by the drawer; this only introduces it. */
@Composable
internal fun Modifier.journeyDrawerEntry(): Modifier {
    val reduced = rememberReduceMotion()
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    val rise = with(LocalDensity.current) { 24.dp.toPx() }
    LaunchedEffect(reduced) {
        if (reduced) progress.snapTo(1f)
        else progress.animateTo(1f, tween(JourneyResponse, easing = JourneyEase))
    }
    return if (reduced) this else graphicsLayer {
        translationY = (1f - progress.value) * rise
        alpha = 0.68f + 0.32f * progress.value
    }
}
