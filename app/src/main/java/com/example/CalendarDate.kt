package com.example

import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.Locale

data class CalendarDate(
    val year: Int,
    val month: Int, // 1..12
    val day: Int    // 1..31
) {
    fun monthTwoDigits(): String = String.format(Locale.US, "%02d", month)

    fun dayTwoDigits(): String = String.format(Locale.US, "%02d", day)

    fun toKey(): String = String.format(Locale.US, "%04d-%02d-%02d", year, month, day)

    fun monthName(): String {
        val months = DateFormatSymbols(Locale.US).months
        return months.getOrElse(month - 1) { monthTwoDigits() }
    }

    fun shortMonthName(): String {
        val months = DateFormatSymbols(Locale.US).shortMonths
        return months.getOrElse(month - 1) { monthTwoDigits() }
    }

    fun formatDisplay(): String = "${shortMonthName()} $day, $year"

    fun formatMonthYear(): String = "${monthName()} $year"

    fun toCalendar(): Calendar = Calendar.getInstance().apply {
        clear()
        set(year, month - 1, day, 12, 0, 0)
    }

    fun addDays(delta: Int): CalendarDate {
        val cal = toCalendar()
        cal.add(Calendar.DAY_OF_MONTH, delta)
        return fromCalendar(cal)
    }

    fun addMonths(delta: Int): CalendarDate {
        val cal = toCalendar()
        cal.add(Calendar.MONTH, delta)
        return fromCalendar(cal)
    }

    companion object {
        fun today(): CalendarDate = fromCalendar(Calendar.getInstance())

        fun fromCalendar(cal: Calendar): CalendarDate = CalendarDate(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1,
            day = cal.get(Calendar.DAY_OF_MONTH)
        )

        fun parseKey(key: String?): CalendarDate? {
            if (key.isNullOrBlank()) return null
            val parts = key.split("-")
            if (parts.size != 3) return null
            val y = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val d = parts[2].toIntOrNull() ?: return null
            if (y < 1990 || y > 2100 || m !in 1..12 || d !in 1..31) return null
            return CalendarDate(y, m, d)
        }
    }
}
