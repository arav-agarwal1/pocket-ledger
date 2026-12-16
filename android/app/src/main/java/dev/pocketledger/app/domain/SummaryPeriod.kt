package dev.pocketledger.app.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * `docs/SPEC.md` §7.4.
 *
 * > `today` / `this week` (Monday start) / `this month` (calendar). All on `entry_date`, never
 * > `created_at`. Fields: given, received, outstanding change, average repayment days.
 *
 * "All on `entry_date`, never `created_at`" is the load-bearing half. D7 splits the two questions
 * apart — when the money moved, and when it was recorded — and the hisaab screen answers the first.
 * A merchant catching up on Sunday evening for the whole week must see those entries land on the
 * days they happened, not all on Sunday.
 *
 * Both bounds are inclusive and both are bare calendar dates, so no timezone enters the calculation.
 */
enum class SummaryPeriod {
    TODAY,
    WEEK,
    MONTH,
    ;

    /** Inclusive first day of the period containing [today]. */
    fun startDate(today: LocalDate): LocalDate =
        when (this) {
            TODAY -> today
            // §7.4 says Monday start explicitly — not the locale's first day of week, which is
            // Sunday for `en-IN` and would silently move the boundary.
            WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            // Calendar month, not a rolling 30 days.
            MONTH -> today.withDayOfMonth(1)
        }

    /** Inclusive last day. Always [today]: a summary never reports days that have not happened. */
    fun endDate(today: LocalDate): LocalDate = today
}

/**
 * §7.4's four fields for one period.
 *
 * [outstandingChangePaise] is signed, and it is the one figure here that is: it is `given` minus
 * `received`, so a positive value means the merchant is further out of pocket than when the period
 * began and a negative one means he collected more than he lent. The screen renders the magnitude
 * with P6's colours, the same as every other amount.
 *
 * [averageRepaymentDays] is `null` when §7.3 says hide the row — fewer than two settled cycles.
 * Null is not zero and must never render as zero.
 */
data class PeriodSummary(
    val givenPaise: Long,
    val receivedPaise: Long,
    val averageRepaymentDays: Int?,
) {
    val outstandingChangePaise: Long get() = givenPaise - receivedPaise

    val isEmpty: Boolean get() = givenPaise == 0L && receivedPaise == 0L

    companion object {
        val EMPTY = PeriodSummary(givenPaise = 0, receivedPaise = 0, averageRepaymentDays = null)
    }
}
