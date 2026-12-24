package com.example.security

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

data class CalendarDayKey(
    val year: Int,
    val month: Int,
    val dayOfMonth: Int
)

/**
 * أداة موحدة لمعالجة وتنسيق وتحليل التواريخ والشهور والسنوات
 * لمنع اختلافات المنطقة الزمنية (Timezone Shift) أو التساهل في تحليل التواريخ غير الصالحة.
 */
object PlanDateUtils {
    const val MIN_MONTH = 1
    const val MAX_MONTH = 12
    const val MIN_YEAR = 2024
    const val MAX_YEAR = 2100

    /**
     * المنطقة الزمنية المرجعية المعتمدة لبيانات التواريخ التقويمية (Africa/Cairo)
     * مع دعم التوقيت الصيفي والشتوي ومراعاة الفترة من 00:00 إلى 02:59 بتوقيت القاهرة.
     */
    val CANONICAL_TIME_ZONE: TimeZone = TimeZone.getTimeZone("Africa/Cairo")
    val UTC_TIME_ZONE: TimeZone = TimeZone.getTimeZone("UTC")

    fun toCairoDayKeyString(millis: Long): String {
        if (millis <=  0L) return ""
        val key = toCalendarDayKey(millis)
        return String.format(Locale.US, "%04d-%02d-%02d", key.year, key.month, key.dayOfMonth)
    }

    /**
     * المفتاح اليومي القانوني الموحد (UTC) لربط أقفال التكليفات (plan_assignment_locks)
     * بقيمة وحيدة حتمية قابلة للتحقق الدقيق داخل Firestore Rules دون غموض التوقيت الصيفي (UTC+2/UTC+3).
     */
    fun toCanonicalUtcDayKeyString(millis: Long): String {
        if (millis <= 0L) return ""
        val cal = GregorianCalendar(UTC_TIME_ZONE).apply {
            timeInMillis = millis
        }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
    }

    fun isSameCanonicalUtcDay(firstMillis: Long, secondMillis: Long): Boolean {
        if (firstMillis <= 0L || secondMillis <= 0L) return false
        return toCanonicalUtcDayKeyString(firstMillis) == toCanonicalUtcDayKeyString(secondMillis)
    }

    private val STRICT_DATE_INPUT_REGEX = Regex("^\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}$")

    fun isValidMonth(month: Int?): Boolean = month != null && month in MIN_MONTH..MAX_MONTH

    fun isValidYear(year: Int?): Boolean = year != null && year in MIN_YEAR..MAX_YEAR

    fun parseMonthInput(raw: String): Int? = raw.trim().toIntOrNull()?.takeIf { it in MIN_MONTH..MAX_MONTH }

    fun parseYearInput(raw: String): Int? = raw.trim().toIntOrNull()?.takeIf { it in MIN_YEAR..MAX_YEAR }

    /**
     * تحليل صارم لتاريخ بصيغة yyyy/MM/dd أو yyyy-MM-dd مع رفض التواريخ المستحيلة تقويميًا
     * مثل 2026/02/30 أو 2026/04/31 أو السنوات خارج النطاق (2024..2100).
     */
    fun parseStrictDateToMillis(raw: String): Long? {
        val trimmed = raw.trim()
        if (!STRICT_DATE_INPUT_REGEX.matches(trimmed)) return null
        val parts = trimmed.split('/', '-')
        if (parts.size != 3) return null

        val year = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val day = parts[2].toIntOrNull() ?: return null

        if (!isValidYear(year) || !isValidMonth(month) || day !in 1..31) return null

        return try {
            val cal = GregorianCalendar(CANONICAL_TIME_ZONE).apply {
                isLenient = false
                clear()
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month - 1)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, 12)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            cal.timeInMillis.takeIf { it > 0L }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun isValidTargetDateMillis(millis: Long): Boolean {
        if (millis <= 0L) return false
        val cal = GregorianCalendar(CANONICAL_TIME_ZONE).apply {
            timeInMillis = millis
        }
        return cal.get(Calendar.YEAR) in MIN_YEAR..MAX_YEAR
    }

    fun toCalendarDayKey(millis: Long): CalendarDayKey {
        val cal = GregorianCalendar(CANONICAL_TIME_ZONE).apply {
            timeInMillis = millis
        }
        return CalendarDayKey(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1,
            dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun isSameCalendarDay(firstMillis: Long, secondMillis: Long): Boolean {
        if (firstMillis <= 0L || secondMillis <= 0L) return false
        return toCalendarDayKey(firstMillis) == toCalendarDayKey(secondMillis)
    }

    fun isDateInMonthAndYear(millis: Long, month: Int, year: Int): Boolean {
        if (millis <= 0L) return false
        val key = toCalendarDayKey(millis)
        return key.month == month && key.year == year
    }

    fun formatDateIso(millis: Long, locale: Locale = Locale.US): String {
        if (millis <= 0L) return ""
        val formatter = SimpleDateFormat("yyyy/MM/dd", locale).apply {
            timeZone = CANONICAL_TIME_ZONE
        }
        return formatter.format(Date(millis))
    }

    fun formatDateArabicDisplay(millis: Long): String {
        if (millis <= 0L) return "-"
        val formatter = SimpleDateFormat("yyyy/MM/dd", Locale.forLanguageTag("ar")).apply {
            timeZone = CANONICAL_TIME_ZONE
        }
        return formatter.format(Date(millis))
    }

    fun formatDateTimeArabicDisplay(
        millis: Long,
        timeZone: TimeZone = CANONICAL_TIME_ZONE
    ): String {
        if (millis <= 0L) return "-"
        val formatter = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.forLanguageTag("ar")).apply {
            this.timeZone = timeZone
        }
        return formatter.format(Date(millis))
    }

    fun formatDateTimeSecondsArabicDisplay(
        millis: Long,
        timeZone: TimeZone = CANONICAL_TIME_ZONE
    ): String {
        if (millis <= 0L) return "-"
        val formatter = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.forLanguageTag("ar")).apply {
            this.timeZone = timeZone
        }
        return formatter.format(Date(millis))
    }

    fun calculateDefaultTargetDateMillis(year: Int, month: Int): Long {
        val safeYear = year.coerceIn(MIN_YEAR, MAX_YEAR)
        val safeMonth = month.coerceIn(MIN_MONTH, MAX_MONTH)
        val cal = GregorianCalendar(CANONICAL_TIME_ZONE).apply {
            clear()
            set(Calendar.YEAR, safeYear)
            set(Calendar.MONTH, safeMonth - 1)
            set(Calendar.DAY_OF_MONTH, 1)
            val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
            set(Calendar.DAY_OF_MONTH, 10.coerceAtMost(maxDay))
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    fun currentCanonicalYear(): Int {
        return GregorianCalendar(CANONICAL_TIME_ZONE).get(Calendar.YEAR)
    }

    fun currentCanonicalMonth(): Int {
        return GregorianCalendar(CANONICAL_TIME_ZONE).get(Calendar.MONTH) + 1
    }
}
