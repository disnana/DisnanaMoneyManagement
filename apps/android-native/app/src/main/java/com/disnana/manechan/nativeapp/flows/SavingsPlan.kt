package com.disnana.manechan.nativeapp.flows

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

internal data class SavingsPlan(
    val remaining: Double,
    val overdue: Boolean,
    val monthlyRequired: Double?,
    val monthlyShortfall: Double?,
    val monthsToGoal: Long?,
)

internal fun planSavings(
    target: Double,
    saved: Double,
    monthlyContribution: Double,
    targetDate: String?,
    today: LocalDate,
): SavingsPlan {
    val remaining = (target - saved).coerceAtLeast(0.0)
    val deadline = targetDate?.takeIf { it.length == 10 }?.let { value ->
        runCatching { LocalDate.parse(value) }.getOrNull()
    }
    val required = deadline?.takeUnless { it.isBefore(today) }?.let {
        val months = ChronoUnit.MONTHS.between(YearMonth.from(today), YearMonth.from(it)) + 1
        ceil(remaining / months)
    }
    val monthsToGoal = when {
        remaining == 0.0 -> 0L
        monthlyContribution > 0 -> ceil(remaining / monthlyContribution).toLong()
        else -> null
    }
    return SavingsPlan(
        remaining = remaining,
        overdue = remaining > 0 && deadline?.isBefore(today) == true,
        monthlyRequired = required,
        monthlyShortfall = required?.let { (it - monthlyContribution).coerceAtLeast(0.0) },
        monthsToGoal = monthsToGoal,
    )
}
