package dev.pocketledger.app.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * `docs/SPEC.md` §14 — how an `entry_date` reads on screen.
 *
 * > `entry_date` is a local calendar date with no timezone — store and transmit as `yyyy-MM-dd`,
 * > never as an instant. Display uses the `date_*` relative strings under 30 days, then `d MMM`
 * > (`22 Jul`), adding the year only when it is not the current year.
 *
 * This returns a [DateLabel] rather than a string, and that is invariant 11 doing its job: the copy
 * lives in `strings.xml` and the choice of *which* copy lives here, so the decision is unit-testable
 * on the JVM and the words stay translatable. [Absolute] carries no pattern for the same reason —
 * `d MMM` is rendered by the platform's own date formatter at the call site, which localises the
 * month name without a format string ever being written in Kotlin.
 */
sealed interface DateLabel {
    /** `common_today`. */
    data object Today : DateLabel

    /** `common_yesterday`. */
    data object Yesterday : DateLabel

    /** `date_days_ago`, 2 through 13. */
    data class DaysAgo(
        val days: Int,
    ) : DateLabel

    /** `date_weeks_ago`, 2 through 4. */
    data class WeeksAgo(
        val weeks: Int,
    ) : DateLabel

    /** `d MMM`, with the year only when [includeYear]. */
    data class Absolute(
        val date: LocalDate,
        val includeYear: Boolean,
    ) : DateLabel
}

/** §14's cutoff: at 30 days and beyond, a relative phrase stops being easier to read than a date. */
private const val RELATIVE_LIMIT_DAYS = 30L

/**
 * The shipped display contract uses day labels through day 13 and week labels from day 14. The
 * resources are plurals now, but lint remediation does not silently move that product boundary.
 */
private const val WEEKS_START_DAYS = 14L

/**
 * Maps a calendar date to the label §14 asks for, relative to [today].
 *
 * [today] is passed in rather than read from the system clock: a pure function is what makes §19's
 * "entry_date across a midnight boundary and with a wrong device clock" testable at all. The caller
 * supplies it from an injected [java.time.Clock].
 *
 * A date **after** [today] falls through to [DateLabel.Absolute]. §7.5 blocks future-dating at the
 * entry form, so a future date on screen means the phone's clock has moved backwards since the
 * entry was written — and in that state a relative phrase would compute "in 3 days" or, worse, read
 * as the past. The plain date is the one rendering that cannot be wrong.
 */
fun dateLabel(
    date: LocalDate,
    today: LocalDate,
): DateLabel {
    val daysAgo = ChronoUnit.DAYS.between(date, today)
    return when {
        daysAgo == 0L -> DateLabel.Today
        daysAgo == 1L -> DateLabel.Yesterday
        daysAgo in 2 until WEEKS_START_DAYS -> DateLabel.DaysAgo(daysAgo.toInt())
        daysAgo in WEEKS_START_DAYS until RELATIVE_LIMIT_DAYS -> DateLabel.WeeksAgo((daysAgo / 7).toInt())
        else -> DateLabel.Absolute(date, includeYear = date.year != today.year)
    }
}
