package com.disnana.manechan.nativeapp.flows

import kotlin.math.abs

internal enum class MonthSwipeIntent { Pending, Claimed, Rejected }

private const val baselineEdgeDp = 24f
private const val baselineHorizontalActivationDp = 11f
private const val baselineVerticalFailDp = 17f
private const val horizontalDominance = 1.15f
private const val turnDistanceDp = 28f
private const val flickDistanceDp = 12f
private const val flickSpeedDpPerSecond = 340f

internal fun monthSwipeCanStart(
    startXDp: Float,
    widthDp: Float,
    systemLeftDp: Float,
    systemRightDp: Float,
    pointers: Int,
): Boolean {
    if (pointers != 1 || !startXDp.isFinite() || !widthDp.isFinite() ||
        !systemLeftDp.isFinite() || !systemRightDp.isFinite()) return false
    val left = maxOf(baselineEdgeDp, systemLeftDp)
    val right = widthDp - maxOf(baselineEdgeDp, systemRightDp)
    return right > left && startXDp >= left && startXDp <= right
}

internal fun monthSwipeIntent(
    previous: MonthSwipeIntent,
    xDp: Float,
    yDp: Float,
    platformSlopDp: Float,
    pointers: Int,
    consumed: Boolean,
): MonthSwipeIntent {
    if (previous == MonthSwipeIntent.Rejected || pointers != 1 || consumed ||
        !xDp.isFinite() || !yDp.isFinite() || !platformSlopDp.isFinite()) return MonthSwipeIntent.Rejected
    if (previous == MonthSwipeIntent.Claimed) return previous
    val x = abs(xDp)
    val y = abs(yDp)
    if (y > baselineVerticalFailDp) return MonthSwipeIntent.Rejected
    if (x > maxOf(baselineHorizontalActivationDp, platformSlopDp) && x > y * horizontalDominance) {
        return MonthSwipeIntent.Claimed
    }
    return MonthSwipeIntent.Pending
}

/** Only an un-cancelled release of the already claimed gesture can select a month. */
internal fun finishedMonthSwipe(
    intent: MonthSwipeIntent,
    xDp: Float,
    yDp: Float,
    velocityXDpPerSecond: Float,
    cancelled: Boolean,
): Int? {
    if (cancelled || intent != MonthSwipeIntent.Claimed || !xDp.isFinite() || !yDp.isFinite() ||
        !velocityXDpPerSecond.isFinite()) return null
    val distance = abs(xDp)
    val flick = distance >= flickDistanceDp && abs(velocityXDpPerSecond) >= flickSpeedDpPerSecond
    if ((!flick && distance < turnDistanceDp) || distance <= abs(yDp) * horizontalDominance) return null
    return if (xDp > 0) -1 else 1
}
