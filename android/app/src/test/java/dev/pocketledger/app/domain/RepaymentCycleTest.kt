package dev.pocketledger.app.domain

import dev.pocketledger.app.domain.model.Direction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * `docs/SPEC.md` §7.3, and §19's *"Average repayment: fewer than two settled cycles must hide the
 * row, not show zero."*
 *
 * This calculation is now the client's alone — so these tests
 * are the only place it is checked anywhere in the system.
 */
class RepaymentCycleTest {
    private val day0 = LocalDate.of(2026, 6, 1)

    private fun given(
        dayOffset: Long,
        rupees: Long,
    ) = RepaymentEntry(day0.plusDays(dayOffset), Direction.GIVEN, rupees * 100)

    private fun received(
        dayOffset: Long,
        rupees: Long,
    ) = RepaymentEntry(day0.plusDays(dayOffset), Direction.RECEIVED, rupees * 100)

    @Nested
    @DisplayName("the two-cycle floor")
    inner class Floor {
        @Test
        fun `no entries at all hides the row`() {
            assertNull(averageRepaymentDays(matchRepayments(emptyList())))
        }

        @Test
        fun `udhaar with no repayment hides the row`() {
            assertNull(averageRepaymentDays(matchRepayments(listOf(given(0, 500), given(3, 200)))))
        }

        /**
         * The case §19 names. One completed cycle is not a habit, and "0 days" or "10 days" from a
         * single data point is a claim about a customer the merchant might act on.
         */
        @Test
        fun `one settled cycle hides the row rather than showing a figure`() {
            val entries = listOf(given(0, 500), received(10, 500))
            val pairs = matchRepayments(entries)

            assertEquals(1, pairs.count { it.completedCycle }, "one debt was cleared")
            assertNull(averageRepaymentDays(pairs), "one cycle is below the floor")
        }

        @Test
        fun `a partial repayment is not a settled cycle`() {
            // ₹500 lent, ₹200 back: the debt is still open, so no cycle has completed.
            val pairs = matchRepayments(listOf(given(0, 500), received(4, 200), given(6, 300), received(8, 300)))
            assertEquals(1, pairs.count { it.completedCycle })
            assertNull(averageRepaymentDays(pairs))
        }

        @Test
        fun `two settled cycles show a figure`() {
            val entries = listOf(given(0, 500), received(10, 500), given(20, 500), received(30, 500))
            assertEquals(10, averageRepaymentDays(matchRepayments(entries)))
        }
    }

    @Nested
    @DisplayName("FIFO matching")
    inner class Fifo {
        @Test
        fun `one payment settles the oldest debt first`() {
            val pairs = matchRepayments(listOf(given(0, 300), given(5, 700), received(10, 300)))

            assertEquals(1, pairs.size)
            assertEquals(day0, pairs.single().givenDate, "the older debt is settled first")
            assertEquals(30_000L, pairs.single().amountPaise)
        }

        @Test
        fun `one payment can settle two debts and split into two pairs`() {
            val pairs = matchRepayments(listOf(given(0, 300), given(5, 200), received(10, 500)))

            assertEquals(2, pairs.size)
            assertEquals(listOf(30_000L, 20_000L), pairs.map { it.amountPaise })
            assertEquals(listOf(10L, 5L), pairs.map { it.gapDays })
            assertEquals(2, pairs.count { it.completedCycle })
        }

        @Test
        fun `an overpayment leaves the surplus unmatched rather than inventing a debt`() {
            val pairs = matchRepayments(listOf(given(0, 300), received(2, 500)))
            assertEquals(30_000L, pairs.sumOf { it.amountPaise })
        }

        @Test
        fun `a payment before any udhaar is an advance and matches nothing`() {
            assertEquals(emptyList<RepaymentPair>(), matchRepayments(listOf(received(0, 500))))
        }

        @Test
        fun `entries are matched in entry_date order regardless of the order supplied`() {
            val chronological = matchRepayments(listOf(given(0, 300), given(5, 200), received(10, 500)))
            val shuffled = matchRepayments(listOf(received(10, 500), given(5, 200), given(0, 300)))
            assertEquals(chronological, shuffled)
        }
    }

    @Nested
    @DisplayName("the weighted mean")
    inner class WeightedMean {
        /**
         * §7.3 says amount-weighted, not an average of the gaps. ₹900 repaid after 10 days and ₹100
         * after 50 must not read as 30 days — that is the unweighted answer and it is wrong by 21.
         */
        @Test
        fun `the mean is weighted by amount, not by the number of repayments`() {
            val entries =
                listOf(
                    given(0, 900),
                    received(10, 900),
                    given(0, 100),
                    received(50, 100),
                )
            // (10*900 + 50*100) / 1000 = 14
            assertEquals(14, averageRepaymentDays(matchRepayments(entries)))
        }

        @Test
        fun `the mean rounds to the nearest whole day`() {
            // Gaps of 10 and 11 on equal amounts average to 10.5, which rounds up.
            val entries = listOf(given(0, 100), received(10, 100), given(0, 100), received(11, 100))
            assertEquals(11, averageRepaymentDays(matchRepayments(entries)))
        }

        @Test
        fun `same-day repayment is zero days, and zero is a real figure once two cycles exist`() {
            val entries = listOf(given(0, 100), received(0, 100), given(1, 100), received(1, 100))
            assertEquals(0, averageRepaymentDays(matchRepayments(entries)))
        }
    }

    /**
     * §7.3 says *"ignore negative gaps"*, and the interesting result is that its own ordering rule
     * makes them unreachable: matching walks entries in `entry_date` order, so every debt still open
     * when a receipt is processed is dated on or before that receipt. A receipt dated earlier than
     * every open debt is processed *first* and becomes an unmatched advance instead.
     *
     * The guard stays, and is tested where it can actually be exercised — on [averageRepaymentDays],
     * which is public and takes pairs. It is defence against a future change to the ordering, not
     * dead weight: if the match ever walked `client_created_at` instead, backdated entries would
     * produce negative gaps immediately and silently.
     */
    @Nested
    @DisplayName("negative gaps")
    inner class NegativeGaps {
        @Test
        fun `entry_date ordering means matching never produces one`() {
            val backdatedReceipt = listOf(given(10, 100), received(0, 100), given(20, 100), received(28, 100))
            val pairs = matchRepayments(backdatedReceipt)

            assertTrue(pairs.all { it.gapDays >= 0 }, "a gap went negative: ${pairs.map { it.gapDays }}")
            // The day-0 receipt precedes every debt, so it is an advance and matches nothing.
            assertEquals(1, pairs.size)
            assertEquals(18, pairs.single().gapDays)
        }

        @Test
        fun `a negative pair is dropped from the mean but still counts as a settled cycle`() {
            val pairs =
                listOf(
                    RepaymentPair(day0.plusDays(10), day0, 10_000, completedCycle = true),
                    RepaymentPair(day0.plusDays(20), day0.plusDays(28), 10_000, completedCycle = true),
                )
            assertEquals(8, averageRepaymentDays(pairs), "only the 8-day gap contributes to the mean")
        }

        @Test
        fun `when every pair is negative the row is hidden rather than shown as zero`() {
            val pairs =
                listOf(
                    RepaymentPair(day0.plusDays(10), day0, 10_000, completedCycle = true),
                    RepaymentPair(day0.plusDays(20), day0.plusDays(5), 10_000, completedCycle = true),
                )
            assertNull(averageRepaymentDays(pairs))
        }
    }
}
