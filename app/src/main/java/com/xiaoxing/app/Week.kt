package com.xiaoxing.app

import java.time.LocalDate

internal fun calendarWeek(day: LocalDate): List<LocalDate> {
    val monday = day.minusDays(day.dayOfWeek.value - 1L)
    return List(7) { monday.plusDays(it.toLong()) }
}

internal fun shortDate(day: LocalDate) = "${day.monthValue} 月 ${day.dayOfMonth} 日"
