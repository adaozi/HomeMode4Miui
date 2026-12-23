package com.galaxyrio.gracelauncher.ui.components

// 上游同步 2026-12-07（GraceLauncher v1.3.1）：手势整体重写，弃用 Material3 SwipeToDismissBox，
// 改用 DismissDragPhysics 的「阻尼 → 弹簧脱手 → 1:1 手指跟踪」三段式手感。
// 模块适配仅两处：① R 类走 com.homemode4miui ② 暂用原生 Text（待 D5 FontShadowText 就绪后切换）。

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
// D5 待办：上游此处为 `import com.galaxyrio.gracelauncher.ui.theme.FontShadowText as Text`
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.homemode4miui.R // P2：模块 namespace 为 com.homemode4miui，R 类随之（原版为 com.galaxyrio.gracelauncher.R）
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

internal enum class CardSwipeAction { Dismiss, Activate }

/** Shared bidirectional drag: resistance, spring breakaway, then direct finger tracking. */
@Composable
internal fun SwipeDismissContainer(
    itemKey: Any,
    onDismiss: () -> Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    canDismiss: Boolean = true,
    swipeLeft: CardSwipeAction? = CardSwipeAction.Dismiss,
    swipeRight: CardSwipeAction? = CardSwipeAction.Dismiss,
    onSwipe: suspend (right: Boolean) -> Boolean = { onDismiss() },
    resistance: Int = 75,
    thresholdDp: Int = 72,
    backgroundColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = MaterialTheme.colorScheme.primary,
    clipContent: Boolean = true,
    content: @Composable () -> Unit,
) {
    val maxThreshold = with(LocalDensity.current) { thresholdDp.coerceIn(24, 160).dp.toPx() }
    // A revision resets the gesture and cancels its jobs, not the child composition.
    // Media buttons and artwork keep their native ripples and transitions across updates.
    val scope = key(itemKey) { rememberCoroutineScope() }
    val currentDismiss by rememberUpdatedState(onDismiss)
    val currentSwipe by rememberUpdatedState(onSwipe)
    val leftAction by rememberUpdatedState(swipeLeft)
    val rightAction by rememberUpdatedState(swipeRight)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentCanDismiss by rememberUpdatedState(canDismiss)
    var width by remember { mutableIntStateOf(1) }
    val threshold = minOf(maxThreshold, width * .85f)
    var dragging by remember(itemKey) { mutableStateOf(false) }
    var settling by remember(itemKey) { mutableStateOf(false) }
    var travel by remember(itemKey) { mutableFloatStateOf(0f) }
    var breakaway by remember(itemKey) { mutableIntStateOf(0) }
    val gap = remember(itemKey) { Animatable(0f) }
    val restingOffset = remember(itemKey) { Animatable(0f) }
    val tracker = remember(itemKey) { VelocityTracker() }
    var lastMovementTime by remember(itemKey) { mutableLongStateOf(0L) }
    var catchUp by remember(itemKey) { mutableStateOf<Job?>(null) }
    val label = stringResource(R.string.notification_dismiss)

    fun actionAt(offset: Float) = (if (offset > 0f) rightAction else leftAction)
        ?.takeUnless { it == CardSwipeAction.Dismiss && !currentCanDismiss }
    fun canDismissAt(offset: Float) = actionAt(offset) == CardSwipeAction.Dismiss

    fun displayedOffset(): Float = if (!dragging) restingOffset.value else
        if (!canDismissAt(travel) || breakaway == 0) resistedDismissOffset(travel, threshold, resistance) else releasedDismissOffset(travel, gap.value)

    fun finishDrag(cancelled: Boolean) {
        if (!dragging || settling) return
        val from = displayedOffset()
        val action = actionAt(travel)?.takeIf { currentEnabled && shouldDismissDrag(travel, threshold, cancelled, true) }
        val dismiss = action == CardSwipeAction.Dismiss
        val direction = sign(travel)
        // The drag callback does not receive UP. Do not reuse a fling velocity after a held pause.
        val velocity = if (cancelled || SystemClock.uptimeMillis() - lastMovementTime > 100L) 0f
            else tracker.calculateVelocity().x.coerceIn(-width * 8f, width * 8f)
        catchUp?.cancel()
        settling = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Switch from finger space to spring space at the exact visible position.
            restingOffset.snapTo(from)
            dragging = false
            try {
                if (dismiss) {
                    restingOffset.animateTo(direction * width,
                        spring(dampingRatio = 1f, stiffness = 800f),
                        initialVelocity = if (velocity * direction > 0f) velocity else 0f)
                    // Data owns removal. If cancellation is rejected, return the same item.
                    val accepted = currentEnabled && canDismissAt(direction) && currentSwipe(direction > 0f)
                    if (accepted) delay(600)
                } else if (action == CardSwipeAction.Activate && currentEnabled && actionAt(direction) == action) {
                    currentSwipe(direction > 0f)
                }
                restingOffset.animateTo(0f, spring(dampingRatio = .8f, stiffness = 550f),
                    initialVelocity = if (dismiss) 0f else velocity * .45f)
            } finally {
                travel = 0f
                breakaway = 0
                settling = false
            }
        }
    }

    LaunchedEffect(itemKey, enabled) { if (!enabled) finishDrag(cancelled = true) }
    LaunchedEffect(itemKey, canDismiss) {
        if (!canDismiss) {
            catchUp?.cancel()
            breakaway = 0
        }
    }

    Box(modifier.graphicsLayer {
        shape = LauncherLayout.RowShape
        // The translated foreground and dismiss backdrop share a stationary rounded
        // boundary. Otherwise an unclipped cover hits the parent's rectangular edge.
        // Wallpaper-native media can still draw its shadow outside the row at rest.
        clip = clipContent || dragging || settling
    }
        .onSizeChanged { width = it.width.coerceAtLeast(1) }
        // This surface never translates: movement and velocity stay in finger coordinates.
        // Horizontal detection leaves vertical scrolling, clicks and long presses to children.
        .pointerInput(itemKey, enabled, width, maxThreshold, resistance) {
            detectHorizontalDragGestures(
                onDragStart = {
                    if (enabled && !settling) {
                        catchUp?.cancel()
                        tracker.resetTracking()
                        travel = 0f
                        breakaway = 0
                        dragging = true
                    }
                },
                onDragEnd = { finishDrag(cancelled = false) },
                onDragCancel = { finishDrag(cancelled = true) },
            ) { change, delta ->
                // Also consume non-clearable swipes, so they cannot turn into a message tap.
                change.consume()
                if (dragging && enabled) {
                    tracker.addPosition(change.uptimeMillis, change.position)
                    lastMovementTime = change.uptimeMillis
                    travel = (travel + delta).coerceIn(-width.toFloat(), width.toFloat())
                    val next = dismissBreakawayDirection(breakaway, travel, threshold, canDismissAt(travel))
                    if (next != breakaway) {
                        catchUp?.cancel()
                        if (next == 0) breakaway = 0 else {
                            val lag = travel - resistedDismissOffset(travel, threshold, resistance)
                            catchUp = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                gap.snapTo(lag)
                                breakaway = next
                                // Animate only the lag, never the live finger position. Once caught
                                // up, every movement is 1:1, with no trailing animation per frame.
                                gap.animateTo(0f, spring(dampingRatio = 1f, stiffness = 1800f))
                            }
                        }
                    }
                }
            }
        }
        .semantics {
            if (enabled && canDismiss) customActions = listOf(CustomAccessibilityAction(label) {
                currentEnabled && currentCanDismiss && currentDismiss()
            })
        },
    ) {
        val offset = displayedOffset()
        if (canDismissAt(offset) && abs(offset) > .5f) {
            Row(Modifier.matchParentSize().background(backgroundColor, LauncherLayout.RowShape).padding(horizontal = 16.dp),
                horizontalArrangement = if (offset > 0f) Arrangement.Absolute.Left else Arrangement.Absolute.Right,
                verticalAlignment = Alignment.CenterVertically) {
                // D5 待办：上游此处包了 `WithoutFontShadow { Text(label, ...) }`
                Text(label, color = contentColor, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(12.dp))
                Icon(painterResource(R.drawable.ms_close), null, Modifier.size(24.dp), tint = contentColor)
            }
        }
        Box(Modifier.fillMaxWidth().graphicsLayer {
            translationX = offset
            alpha = (1f - abs(offset) / width * .85f).coerceIn(0f, 1f)
        }) { content() }
    }
}
