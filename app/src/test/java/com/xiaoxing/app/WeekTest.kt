package com.xiaoxing.app

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class WeekTest {
    @Test fun referenceWeekStartsMondayAndEndsSunday() {
        val expected = (7..13).map { LocalDate.of(2026, 12, it) }
        expected.forEach { assertEquals(expected, calendarWeek(it)) }
    }

    @Test fun yearBoundaryAndLeapDayRemainConsecutive() {
        listOf("2027-01-01", "2024-02-29", "2026-12-31").forEach { iso ->
            val day = LocalDate.parse(iso)
            val week = calendarWeek(day)
            assertEquals(7, week.size)
            assertEquals(DayOfWeek.MONDAY, week.first().dayOfWeek)
            assertEquals(day, week[day.dayOfWeek.value - 1])
            week.zipWithNext().forEach { (a, b) -> assertEquals(a.plusDays(1), b) }
        }
    }
}
