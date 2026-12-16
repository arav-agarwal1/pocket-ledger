package dev.pocketledger.app.domain

import dev.pocketledger.app.domain.model.Direction
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/*
 * `docs/SPEC.md` §7.3 — average repayment days.
 *
 * > FIFO-match `received` entries against `given` entries for a customer, ordered by `entry_date`.
 * > For each matched paise the gap is `received.entry_date - given.entry_date`. Take the
 * > amount-weighted mean, ignore negative gaps, and require at least two settled cycles before
 * > showing a figure — below that, hide the row entirely rather than show a misleading number.
 *
 * **This runs on the client and only on the client**, which
 * struck "Computed server-side on pull" from §7.3. Invariant 12 puts every entry row on the
 * device, so there is no larger dataset upstream to compute over; invariant 1 forbids one figure on
 * the summary screen blocking on network while the other three are local sums.
 *
 * S5 is why this exists: the gap between money out and money back is the receivables cycle, and it
 * is a health signal for the business that no other app on his phone can produce.
 *
 * Every function here is pure. Dates are bare local calendar dates (§14) — the gap between two
 * `entry_date` values is a count of days, never a duration between instants, so no timezone,
 * daylight-saving rule or device clock can move it.
 */

/** One active entry, reduced to the three fields the match needs. */
data class RepaymentEntry(
    val entryDate: LocalDate,
    val direction: Direction,
    val amountPaise: Long,
)

/**
 * One matched slice of money: [amountPaise] of a `given` entry dated [givenDate], repaid by a
 * `received` entry dated [receivedDate].
 *
 * A single `given` can produce several pairs — a merchant repaid in instalments — and a single
 * `received` can settle several old debts at once. That is what FIFO matching over amounts means,
 * and it is why the mean is weighted by amount rather than counted by entry.
 */
data class RepaymentPair(
    val givenDate: LocalDate,
    val receivedDate: LocalDate,
    val amountPaise: Long,
    /** True when this pair is the one that finished off its `given` entry — a completed cycle. */
    val completedCycle: Boolean,
) {
    /** Negative when a receipt is dated before the debt it settles. §7.3 ignores those. */
    val gapDays: Long get() = ChronoUnit.DAYS.between(givenDate, receivedDate)
}

/** §7.3's "at least two settled cycles". Below this the row is hidden, never shown as zero. */
const val MINIMUM_SETTLED_CYCLES = 2

/**
 * FIFO-matches one customer's active entries and returns every matched slice.
 *
 * Ordering is by `entry_date`, and ties are broken by the order the caller supplied — which is
 * `client_created_at` from the DAO. Two entries on the same date have no true sequence in the
 * ledger, so the recording order is the only stable answer available; without a deterministic tie
 * break the same data would produce a different figure on two runs.
 *
 * Unmatched `given` is simply outstanding, and unmatched `received` is an advance. Neither is an
 * error and neither appears in the result.
 */
fun matchRepayments(entries: List<RepaymentEntry>): List<RepaymentPair> {
    // Each element is a `given` entry with however much of it is still unpaid.
    val open = ArrayDeque<OpenDebt>()
    val pairs = mutableListOf<RepaymentPair>()

    for (entry in entries.sortedBy { it.entryDate }) {
        when (entry.direction) {
            Direction.GIVEN -> open.addLast(OpenDebt(entry.entryDate, entry.amountPaise))

            Direction.RECEIVED -> {
                var unapplied = entry.amountPaise
                while (unapplied > 0 && open.isNotEmpty()) {
                    val debt = open.first()
                    val applied = minOf(unapplied, debt.remainingPaise)
                    debt.remainingPaise -= applied
                    unapplied -= applied

                    val cleared = debt.remainingPaise == 0L
                    if (cleared) open.removeFirst()
                    pairs +=
                        RepaymentPair(
                            givenDate = debt.givenDate,
                            receivedDate = entry.entryDate,
                            amountPaise = applied,
                            completedCycle = cleared,
                        )
                }
            }
        }
    }
    return pairs
}

/**
 * §7.3's figure, in whole days, or `null` when it must not be shown.
 *
 * `null` means **hide the row**, and it is returned in three cases: fewer than
 * [MINIMUM_SETTLED_CYCLES] completed cycles, no pairs at all, and every pair carrying a negative
 * gap. §19 tests the first of these explicitly — below two cycles the row must disappear, not read
 * zero, because "0 days" is a claim about a customer's behaviour and one repayment is not evidence
 * of a habit.
 *
 * Negative gaps are dropped from the mean but still count toward the cycle threshold: the money did
 * settle the debt, so the cycle completed. What a negative gap cannot do is contribute a repayment
 * *duration*, because it does not describe one — it describes a backdated entry, a receipt recorded
 * against an older debt, or a merchant correcting his book.
 */
fun averageRepaymentDays(pairs: List<RepaymentPair>): Int? {
    if (pairs.count { it.completedCycle } < MINIMUM_SETTLED_CYCLES) return null

    var weightedDays = 0L
    var weight = 0L
    for (pair in pairs) {
        val gap = pair.gapDays
        if (gap < 0) continue
        weightedDays += gap * pair.amountPaise
        weight += pair.amountPaise
    }
    if (weight == 0L) return null

    // Round half up on the paise-weighted mean. The figure is displayed through plural_days, which
    // takes a whole number.
    return ((weightedDays + weight / 2) / weight).toInt()
}

private class OpenDebt(
    val givenDate: LocalDate,
    var remainingPaise: Long,
)
