package com.disnana.manechan.nativeapp.flows

private fun tracking(
    x: Float,
    y: Float,
    prior: MonthSwipeIntent = MonthSwipeIntent.Pending,
    slop: Float = 8f,
    pointers: Int = 1,
    consumed: Boolean = false,
) = monthSwipeIntent(prior, x, y, slop, pointers, consumed)

fun main() {
    val pending = MonthSwipeIntent.Pending
    val claimed = MonthSwipeIntent.Claimed
    val rejected = MonthSwipeIntent.Rejected

    val startsAt = listOf(0f, 23.99f, 24f, 180f, 336f, 336.01f)
    check(startsAt.map { monthSwipeCanStart(it, 360f, 0f, 0f, 1) } ==
        listOf(false, false, true, true, true, false))
    check(!monthSwipeCanStart(27f, 360f, 28f, 0f, 1))
    check(!monthSwipeCanStart(329f, 360f, 0f, 32f, 1))
    check(!monthSwipeCanStart(24f, 48f, 0f, 0f, 1))
    check(!monthSwipeCanStart(180f, 360f, 0f, 0f, 2))
    check(!monthSwipeCanStart(Float.NaN, 360f, 0f, 0f, 1))

    check(tracking(0f, 0f) == pending)
    check(tracking(11f, 0f) == pending)
    check(tracking(11.01f, 0f) == claimed)
    check(tracking(-16f, 1f) == claimed)
    check(tracking(15f, 0f, slop = 16f) == pending)
    check(tracking(16.01f, 0f, slop = 16f) == claimed)
    check(tracking(15f, 14f) == pending)
    check(tracking(30f, 17.01f) == rejected)
    check(tracking(32f, 17f) == claimed)
    check(tracking(30f, 1f, pointers = 2) == rejected)
    check(tracking(30f, 1f, consumed = true) == rejected)
    check(tracking(30f, 1f, prior = rejected) == rejected)
    check(tracking(20f, 30f, prior = claimed) == claimed)
    check(tracking(30f, 1f, prior = claimed, pointers = 2) == rejected)

    check(finishedMonthSwipe(pending, 50f, 0f, 500f, false) == null)
    check(finishedMonthSwipe(rejected, 50f, 0f, 500f, false) == null)
    check(finishedMonthSwipe(claimed, 50f, 0f, 500f, true) == null)
    check(finishedMonthSwipe(claimed, 0f, 0f, 500f, false) == null)
    check(finishedMonthSwipe(claimed, 27.99f, 0f, 200f, false) == null)
    check(finishedMonthSwipe(claimed, 28f, 0f, 0f, false) == -1)
    check(finishedMonthSwipe(claimed, -28f, 0f, 0f, false) == 1)
    check(finishedMonthSwipe(claimed, 11.99f, 0f, 500f, false) == null)
    check(finishedMonthSwipe(claimed, 12f, 0f, 339.99f, false) == null)
    check(finishedMonthSwipe(claimed, -12f, 0f, -340f, false) == 1)
    check(finishedMonthSwipe(claimed, 35f, 31f, 500f, false) == null)
    check(finishedMonthSwipe(claimed, 28f, 12f, Float.POSITIVE_INFINITY, false) == null)

    println("MONTH_SWIPE_CLASSIFIER_OK 32 checks covering edge, arbitration, direction, thresholds and cancellation")
}
