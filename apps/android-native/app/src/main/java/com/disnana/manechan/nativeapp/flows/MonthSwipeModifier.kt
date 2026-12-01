package com.disnana.manechan.nativeapp.flows

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import java.time.YearMonth

/**
 * Attach to the active finance screen body only. It never excludes Android system gestures,
 * consumes the first down, or emits a step from a pending/cancelled gesture.
 */
@Composable
internal fun Modifier.monthHorizontalSwipe(
    month: YearMonth,
    ownerKey: Any?,
    haptics: Boolean,
    onMonthChange: ((YearMonth) -> Unit)?,
): Modifier {
    if (onMonthChange == null) return this
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val view = LocalView.current
    val systemGestures = WindowInsets.systemGestures
    val dpScale = density.density
    val leftDp = systemGestures.getLeft(density, layoutDirection) / dpScale
    val rightDp = systemGestures.getRight(density, layoutDirection) / dpScale
    val changeMonth = rememberUpdatedState(onMonthChange)
    val vibrate = rememberUpdatedState(haptics)

    // A month changed by another control, window/inset change or screen disposal cancels this trace.
    return pointerInput(month, ownerKey, view, dpScale, leftDp, rightDp) {
        awaitEachGesture {
            val start = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val startCount = currentEvent.changes.count { it.pressed }
            if (start.type != PointerType.Touch || start.isConsumed ||
                !monthSwipeCanStart(start.position.x / dpScale, size.width / dpScale, leftDp, rightDp, startCount)) {
                return@awaitEachGesture
            }
            val tracker = VelocityTracker()
            tracker.addPosition(start.uptimeMillis, start.position)
            var intent = MonthSwipeIntent.Pending
            val platformSlopDp = viewConfiguration.touchSlop / dpScale

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == start.id } ?: break
                val hasOtherPointer = event.changes.any { it.id != start.id && (it.pressed || it.previousPressed) }
                if (hasOtherPointer || change.isConsumed) break
                val offset = change.position - start.position
                val xDp = offset.x / dpScale
                val yDp = offset.y / dpScale
                tracker.addPosition(change.uptimeMillis, change.position)

                if (!change.pressed) {
                    if (intent == MonthSwipeIntent.Claimed && change.previousPressed && event.type == PointerEventType.Release) {
                        change.consume()
                        val velocityDp = tracker.calculateVelocity().x / dpScale
                        finishedMonthSwipe(intent, xDp, yDp, velocityDp, cancelled = false)?.let {
                            if (vibrate.value) {
                                if (Build.VERSION.SDK_INT < 34 ||
                                    !view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                                ) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            changeMonth.value(month.plusMonths(it.toLong()))
                        }
                    }
                    break
                }

                intent = monthSwipeIntent(intent, xDp, yDp, platformSlopDp, pointers = 1, consumed = false)
                if (intent == MonthSwipeIntent.Rejected) break
                val moved = change.previousPosition != change.position
                if (intent == MonthSwipeIntent.Claimed && moved) {
                    // Initial pass prevents this deliberate drag turning into a click on release.
                    change.consume()
                } else if (moved) {
                    // An inner scroller can claim small/vertical movements during its Main pass.
                    // Ignore consumed down events: normal clickables often consume only the down.
                    val finalChange = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == start.id }
                    if (finalChange == null || finalChange.isConsumed) break
                }
            }
        }
    }
}
