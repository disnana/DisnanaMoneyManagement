package com.disnana.manechan.nativeapp.flows

import java.io.BufferedReader
import java.time.LocalDate
import java.time.YearMonth

internal fun readJapaneseHolidays(reader: BufferedReader): Map<String, String> =
    reader.lineSequence().filter { it.isNotBlank() && !it.startsWith('#') }.associate { line ->
        val (date, name) = line.split('\t', limit = 2)
        date to name
    }

internal fun calendarDates(month: YearMonth): List<LocalDate?> {
    val offset = month.atDay(1).dayOfWeek.value - 1
    val length = month.lengthOfMonth()
    val weeks = (offset + length + 6) / 7
    return List(weeks * 7) { cell ->
        val day = cell - offset + 1
        if (day in 1..length) month.atDay(day) else null
    }
}

internal fun selectedCalendarDate(month: YearMonth, picked: String, today: LocalDate): LocalDate {
    if (picked.startsWith("$month-")) return LocalDate.parse(picked)
    return if (YearMonth.from(today) == month) today else month.atDay(1)
}

internal fun calendarDateLabel(date: LocalDate, holiday: String?): String {
    val label = "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    return if (holiday == null) label else "$label（$holiday）"
}
