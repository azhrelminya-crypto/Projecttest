package com.example.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

class PlanDateUtilsTest {

    @Test
    fun parseMonthAndYearInputs_enforcesStrictBoundsAndRejectsInvalidValues() {
        // Valid month boundaries
        assertTrue(PlanDateUtils.isValidMonth(1))
        assertTrue(PlanDateUtils.isValidMonth(12))
        assertEquals(1, PlanDateUtils.parseMonthInput("1"))
        assertEquals(12, PlanDateUtils.parseMonthInput(" 12 "))

        // Invalid months
        assertFalse(PlanDateUtils.isValidMonth(null))
        assertFalse(PlanDateUtils.isValidMonth(0))
        assertFalse(PlanDateUtils.isValidMonth(13))
        assertFalse(PlanDateUtils.isValidMonth(-1))
        assertNull(PlanDateUtils.parseMonthInput(""))
        assertNull(PlanDateUtils.parseMonthInput("   "))
        assertNull(PlanDateUtils.parseMonthInput("abc"))
        assertNull(PlanDateUtils.parseMonthInput("0"))
        assertNull(PlanDateUtils.parseMonthInput("13"))

        // Valid year boundaries
        assertTrue(PlanDateUtils.isValidYear(PlanDateUtils.MIN_YEAR))
        assertTrue(PlanDateUtils.isValidYear(PlanDateUtils.MAX_YEAR))
        assertEquals(2024, PlanDateUtils.parseYearInput("2024"))
        assertEquals(2100, PlanDateUtils.parseYearInput(" 2100 "))

        // Invalid years
        assertFalse(PlanDateUtils.isValidYear(null))
        assertFalse(PlanDateUtils.isValidYear(2023))
        assertFalse(PlanDateUtils.isValidYear(2101))
        assertNull(PlanDateUtils.parseYearInput(""))
        assertNull(PlanDateUtils.parseYearInput("abc"))
        assertNull(PlanDateUtils.parseYearInput("2023"))
        assertNull(PlanDateUtils.parseYearInput("2101"))
    }

    @Test
    fun parseStrictDateToMillis_rejectsImpossibleCalendarDatesAndAcceptsValidLeapDates() {
        // Impossible calendar dates must be rejected strictly (lenient = false)
        assertNull(PlanDateUtils.parseStrictDateToMillis("2026/02/30"))
        assertNull(PlanDateUtils.parseStrictDateToMillis("2026/04/31"))
        assertNull(PlanDateUtils.parseStrictDateToMillis("2025/02/29")) // 2025 is not leap
        assertNull(PlanDateUtils.parseStrictDateToMillis("2026/13/01"))
        assertNull(PlanDateUtils.parseStrictDateToMillis("2026/00/10"))
        assertNull(PlanDateUtils.parseStrictDateToMillis("2023/12/31")) // below MIN_YEAR
        assertNull(PlanDateUtils.parseStrictDateToMillis("2101/01/01")) // above MAX_YEAR
        assertNull(PlanDateUtils.parseStrictDateToMillis("15/05/2026")) // wrong format
        assertNull(PlanDateUtils.parseStrictDateToMillis(""))

        // Valid dates including 2024 leap day & hyphen separator
        val leapDay = PlanDateUtils.parseStrictDateToMillis("2024/02/29")
        assertNotNull(leapDay)
        assertEquals("2024/02/29", PlanDateUtils.formatDateIso(leapDay!!))
        assertTrue(PlanDateUtils.isValidTargetDateMillis(leapDay))

        val hyphenDate = PlanDateUtils.parseStrictDateToMillis("2026-05-01")
        assertNotNull(hyphenDate)
        assertEquals("2026/05/01", PlanDateUtils.formatDateIso(hyphenDate!!))
        assertEquals(CalendarDayKey(2026, 5, 1), PlanDateUtils.toCalendarDayKey(hyphenDate))
    }

    @Test
    fun dateParsingFormattingAndSameDayComparison_invariantAcrossTimeZones() {
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Riyadh")) // UTC+3
            val riyadhParsed = PlanDateUtils.parseStrictDateToMillis("2026/05/10")!!
            val riyadhFormatted = PlanDateUtils.formatDateIso(riyadhParsed)
            val riyadhKey = PlanDateUtils.toCalendarDayKey(riyadhParsed)

            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles")) // UTC-7/-8
            val laParsed = PlanDateUtils.parseStrictDateToMillis("2026/05/10")!!
            val laFormatted = PlanDateUtils.formatDateIso(laParsed)
            val laKey = PlanDateUtils.toCalendarDayKey(laParsed)

            assertEquals(riyadhParsed, laParsed)
            assertEquals("2026/05/10", riyadhFormatted)
            assertEquals(riyadhFormatted, laFormatted)
            assertEquals(CalendarDayKey(2026, 5, 10), riyadhKey)
            assertEquals(riyadhKey, laKey)

            // Same Cairo calendar day at 00:05 Cairo vs 23:55 Cairo must match, next day must not
            val morningCairo = cairoMillis(2026, 5, 10, 0, 5)
            val nightCairo = cairoMillis(2026, 5, 10, 23, 55)
            val nextDayCairo = cairoMillis(2026, 5, 11, 0, 5)

            assertTrue(PlanDateUtils.isSameCalendarDay(morningCairo, nightCairo))
            assertFalse(PlanDateUtils.isSameCalendarDay(nightCairo, nextDayCairo))
            assertEquals("2026/05/10", PlanDateUtils.formatDateIso(morningCairo))
            assertEquals("2026/05/10", PlanDateUtils.formatDateIso(nightCairo))
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun cairoWinterAndSummerDst_earlyMorningZeroToTwoFiftyNine_mapsToCairoCalendarDayNotUtcPreviousDay() {
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("Africa/Cairo", PlanDateUtils.CANONICAL_TIME_ZONE.id)

            // Winter in Egypt (Jan = UTC+2): 2026-01-15 01:30 Cairo == 2026-01-14 23:30 UTC
            val winterEarlyCairo = cairoMillis(2026, 1, 15, 1, 30)
            val winterNoonCairo = cairoMillis(2026, 1, 15, 12, 0)
            assertEquals(CalendarDayKey(2026, 1, 15), PlanDateUtils.toCalendarDayKey(winterEarlyCairo))
            assertEquals("2026-01-15", PlanDateUtils.toCairoDayKeyString(winterEarlyCairo))
            assertEquals("2026/01/15", PlanDateUtils.formatDateIso(winterEarlyCairo))
            assertTrue(PlanDateUtils.isSameCalendarDay(winterEarlyCairo, winterNoonCairo))

            // Summer DST in Egypt (July = UTC+3): 2026-07-20 02:30 Cairo == 2026-07-19 23:30 UTC
            val summerEarlyCairo = cairoMillis(2026, 7, 20, 2, 30)
            val summerNoonCairo = cairoMillis(2026, 7, 20, 12, 0)
            val summerBeforeMidnightCairo = cairoMillis(2026, 7, 19, 23, 55)
            assertEquals(CalendarDayKey(2026, 7, 20), PlanDateUtils.toCalendarDayKey(summerEarlyCairo))
            assertEquals("2026-07-20", PlanDateUtils.toCairoDayKeyString(summerEarlyCairo))
            assertEquals("2026/07/20", PlanDateUtils.formatDateIso(summerEarlyCairo))
            assertTrue(PlanDateUtils.isSameCalendarDay(summerEarlyCairo, summerNoonCairo))
            assertFalse(PlanDateUtils.isSameCalendarDay(summerBeforeMidnightCairo, summerEarlyCairo))

            // Verify Egypt DST offsets explicitly (modern tzdata: Jan = +2h EET, Jul = +3h EEST)
            val janOffset = PlanDateUtils.CANONICAL_TIME_ZONE.getOffset(winterNoonCairo)
            val julOffset = PlanDateUtils.CANONICAL_TIME_ZONE.getOffset(summerNoonCairo)
            assertEquals(2 * 3600_000, janOffset)
            assertEquals(3 * 3600_000, julOffset)
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun cairoFirstDayOfMonthAndYear_earlyMorningZeroToTwoFiftyNine_doesNotShiftToPreviousMonthOrYear() {
        // First day of year (Winter UTC+2): 2026-01-01 00:45 Cairo == 2025-12-31 22:45 UTC
        val janFirstEarlyCairo = cairoMillis(2026, 1, 1, 0, 45)
        assertEquals(CalendarDayKey(2026, 1, 1), PlanDateUtils.toCalendarDayKey(janFirstEarlyCairo))
        assertEquals("2026-01-01", PlanDateUtils.toCairoDayKeyString(janFirstEarlyCairo))
        assertEquals("2026/01/01", PlanDateUtils.formatDateIso(janFirstEarlyCairo))
        assertTrue(PlanDateUtils.isValidTargetDateMillis(janFirstEarlyCairo))

        // First day of month in Summer (UTC+3): 2026-08-01 02:59 Cairo == 2026-07-31 23:59 UTC
        val augFirstEarlyCairo = cairoMillis(2026, 8, 1, 2, 59)
        val julyLastLateCairo = cairoMillis(2026, 7, 31, 23, 59)
        assertEquals(CalendarDayKey(2026, 8, 1), PlanDateUtils.toCalendarDayKey(augFirstEarlyCairo))
        assertEquals("2026-08-01", PlanDateUtils.toCairoDayKeyString(augFirstEarlyCairo))
        assertFalse(PlanDateUtils.isSameCalendarDay(julyLastLateCairo, augFirstEarlyCairo))

        // Default target date for a plan (day 10 at 12:00 Cairo) keeps exact year & month
        val defaultTargetJan = PlanDateUtils.calculateDefaultTargetDateMillis(2026, 1)
        assertEquals(CalendarDayKey(2026, 1, 10), PlanDateUtils.toCalendarDayKey(defaultTargetJan))
    }

    @Test
    fun legacyUtcStoredInstants_remainConsistentWithoutDateShiftUnderCairoTimezone() {
        // Legacy instants stored as UTC midnight (00:00 UTC = 02:00/03:00 Cairo) & UTC noon (12:00 UTC = 14:00/15:00 Cairo)
        val legacyUtcMidnightJan = explicitTzMillis("UTC", 2025, 1, 1, 0, 0)
        val legacyUtcNoonJan = explicitTzMillis("UTC", 2025, 1, 1, 12, 0)
        assertEquals(CalendarDayKey(2025, 1, 1), PlanDateUtils.toCalendarDayKey(legacyUtcMidnightJan))
        assertEquals(CalendarDayKey(2025, 1, 1), PlanDateUtils.toCalendarDayKey(legacyUtcNoonJan))
        assertTrue(PlanDateUtils.isSameCalendarDay(legacyUtcMidnightJan, legacyUtcNoonJan))
        assertEquals("2025/01/01", PlanDateUtils.formatDateIso(legacyUtcMidnightJan))

        val legacyUtcMidnightJuly = explicitTzMillis("UTC", 2025, 7, 1, 0, 0)
        val legacyUtcNoonJuly = explicitTzMillis("UTC", 2025, 7, 1, 12, 0)
        assertEquals(CalendarDayKey(2025, 7, 1), PlanDateUtils.toCalendarDayKey(legacyUtcMidnightJuly))
        assertEquals(CalendarDayKey(2025, 7, 1), PlanDateUtils.toCalendarDayKey(legacyUtcNoonJuly))
        assertTrue(PlanDateUtils.isSameCalendarDay(legacyUtcMidnightJuly, legacyUtcNoonJuly))
    }

    @Test
    fun canonicalUtcDayKey_isDeterministicAcrossDstBoundariesMidnightWindowAndRollovers() {
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))

            // Invalid/non-positive timestamps produce empty key and never match
            assertEquals("", PlanDateUtils.toCanonicalUtcDayKeyString(0L))
            assertEquals("", PlanDateUtils.toCanonicalUtcDayKeyString(-1000L))
            assertFalse(PlanDateUtils.isSameCanonicalUtcDay(0L, 0L))
            assertFalse(PlanDateUtils.isSameCanonicalUtcDay(-5L, utcMillis(2026, 5, 10, 12, 0)))

            // The 21:00-21:59 UTC window that was ambiguous under dual UTC+2/UTC+3 checks
            // must ALWAYS map to exactly one canonical UTC dayKey.
            val dstSpringEve = utcMillis(2026, 4, 23, 21, 30)   // 23:30 EET (UTC+2)
            val dstSpringStart = utcMillis(2026, 4, 23, 22, 0)  // 01:00 EEST Apr 24 (UTC+3)
            val dstFallBefore = utcMillis(2026, 10, 29, 20, 30) // 23:30 EEST (UTC+3)
            val dstFallWindow = utcMillis(2026, 10, 29, 21, 30) // 23:30 EET (UTC+2)
            val summerMidnightWindow = utcMillis(2027, 5, 10, 21, 30) // 00:30 EEST May 11
            val monthRollover = utcMillis(2026, 4, 30, 21, 30)  // 00:30 EEST May 1
            val yearRollover = utcMillis(2026, 12, 31, 21, 30)  // 23:30 EET Dec 31
            val yearRolloverUtcNext = utcMillis(2027, 1, 1, 0, 0)

            assertEquals("2026-04-23", PlanDateUtils.toCanonicalUtcDayKeyString(dstSpringEve))
            assertEquals("2026-04-23", PlanDateUtils.toCanonicalUtcDayKeyString(dstSpringStart))
            assertEquals("2026-10-29", PlanDateUtils.toCanonicalUtcDayKeyString(dstFallBefore))
            assertEquals("2026-10-29", PlanDateUtils.toCanonicalUtcDayKeyString(dstFallWindow))
            assertEquals("2027-05-10", PlanDateUtils.toCanonicalUtcDayKeyString(summerMidnightWindow))
            assertEquals("2026-04-30", PlanDateUtils.toCanonicalUtcDayKeyString(monthRollover))
            assertEquals("2026-12-31", PlanDateUtils.toCanonicalUtcDayKeyString(yearRollover))
            assertEquals("2027-01-01", PlanDateUtils.toCanonicalUtcDayKeyString(yearRolloverUtcNext))
            assertFalse(PlanDateUtils.isSameCanonicalUtcDay(yearRollover, yearRolloverUtcNext))

            // Normalized UI dates (12:00 Cairo = 09:00 or 10:00 UTC) match in BOTH Cairo and UTC
            val winterInput = PlanDateUtils.parseStrictDateToMillis("2026/01/15")!!
            val summerInput = PlanDateUtils.parseStrictDateToMillis("2026/07/20")!!
            assertEquals(PlanDateUtils.toCairoDayKeyString(winterInput), PlanDateUtils.toCanonicalUtcDayKeyString(winterInput))
            assertEquals(PlanDateUtils.toCairoDayKeyString(summerInput), PlanDateUtils.toCanonicalUtcDayKeyString(summerInput))
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    private fun cairoMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        return explicitTzMillis("Africa/Cairo", year, month, day, hour, minute)
    }

    private fun explicitTzMillis(tzId: String, year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        return GregorianCalendar(TimeZone.getTimeZone(tzId)).apply {
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        return explicitTzMillis("UTC", year, month, day, hour, minute)
    }
}
