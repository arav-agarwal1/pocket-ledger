package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * `docs/SPEC.md` §14's date rendering, and §19's *"`entry_date` across a midnight boundary and with
 * a wrong device clock."*
 *
 * Both halves of that §19 line are only testable because [dateLabel] takes `today` as an argument
 * instead of reading a clock. That is the whole reason for the signature.
 */
class DateLabelTest {
    private val today = LocalDate.of(2026, 7, 27)

    private fun label(daysAgo: Long) = dateLabel(today.minusDays(daysAgo), today)

    @Nested
    @DisplayName("the relative window")
    inner class Relative {
        @Test
        fun `zero days is today and one is yesterday`() {
            assertEquals(DateLabel.Today, label(0))
            assertEquals(DateLabel.Yesterday, label(1))
        }

        @Test
        fun `two to thirteen days read as days`() {
            assertEquals(DateLabel.DaysAgo(2), label(2))
            assertEquals(DateLabel.DaysAgo(13), label(13))
        }

        @Test
        fun `weeks start at the locked fourteen-day boundary`() {
            assertEquals(DateLabel.DaysAgo(13), label(13))
            assertEquals(DateLabel.WeeksAgo(2), label(14))
            assertEquals(DateLabel.WeeksAgo(4), label(29))
        }

        @Test
        fun `thirty days leaves the relative window for a plain date`() {
            assertEquals(DateLabel.Absolute(today.minusDays(30), includeYear = false), label(30))
        }
    }

    @Nested
    @DisplayName("the year")
    inner class Year {
        @Test
        fun `a date in the current year carries no year`() {
            val label = dateLabel(LocalDate.of(2026, 1, 3), today)
            assertEquals(DateLabel.Absolute(LocalDate.of(2026, 1, 3), includeYear = false), label)
        }

        @Test
        fun `a date in another year carries one`() {
            val label = dateLabel(LocalDate.of(2025, 12, 30), today)
            assertEquals(DateLabel.Absolute(LocalDate.of(2025, 12, 30), includeYear = true), label)
        }

        /**
         * 40 days before 3 January 2026 is in 2025, so the year appears even though the gap is small.
         * §14 keys the year off the calendar year and not off the distance, which is right: "24 Nov"
         * with no year, read in January, is ambiguous by twelve months.
         */
        @Test
        fun `the year is decided by the calendar and not by the distance`() {
            val newYear = LocalDate.of(2026, 1, 3)
            assertEquals(
                DateLabel.Absolute(LocalDate.of(2025, 11, 24), includeYear = true),
                dateLabel(LocalDate.of(2025, 11, 24), newYear),
            )
        }
    }

    @Nested
    @DisplayName("a midnight boundary and a wrong clock")
    inner class Boundaries {
        /**
         * §19's midnight case. An entry written at 23:59 is "Today"; the same row read one minute
         * later is "Yesterday". Nothing about the row changed — only `today` did — which is exactly
         * what a bare calendar date should do and what an instant would get wrong by a timezone.
         */
        @Test
        fun `an entry rolls from today to yesterday when the date advances`() {
            val entryDate = LocalDate.of(2026, 7, 27)
            assertEquals(DateLabel.Today, dateLabel(entryDate, LocalDate.of(2026, 7, 27)))
            assertEquals(DateLabel.Yesterday, dateLabel(entryDate, LocalDate.of(2026, 7, 28)))
        }

        /**
         * §19's wrong-clock case. If the phone's clock moves backwards, a stored `entry_date` can sit
         * in the future even though §7.5 blocked future-dating when it was written. The plain date is
         * the only rendering that cannot be wrong — a relative phrase would either compute a negative
         * gap or, worse, read as the past.
         */
        @Test
        fun `a future date falls through to a plain date rather than a relative phrase`() {
            val tomorrow = today.plusDays(1)
            assertEquals(DateLabel.Absolute(tomorrow, includeYear = false), dateLabel(tomorrow, today))
        }

        @Test
        fun `a date far in the future still renders, with its year`() {
            val nextYear = LocalDate.of(2027, 2, 1)
            assertEquals(DateLabel.Absolute(nextYear, includeYear = true), dateLabel(nextYear, today))
        }
    }
}
