package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * `docs/SPEC.md` §7.2's shop totals, §7.4's periods, §7.5's validation and §7.6's search inputs.
 *
 * The SQL half of each of these lives in a DAO and is tested on a device. What is here is the part
 * that is pure and that a wrong answer in would be invisible.
 */
class LedgerRulesTest {
    @Nested
    @DisplayName("shop totals (§7.2)")
    inner class Totals {
        /**
         * *"Never net them into one figure."* A merchant with ₹10,000 out and ₹10,000 in is not a
         * merchant with nothing happening, and one number would say he is.
         */
        @Test
        fun `receivable and payable are separate and never cancel`() {
            val totals = ShopTotals.of(listOf(1_000_00, -1_000_00))

            assertEquals(1_000_00, totals.receivablePaise)
            assertEquals(1_000_00, totals.payablePaise)
        }

        @Test
        fun `payable is reported as a positive magnitude`() {
            val totals = ShopTotals.of(listOf(-500_00, -250_00))

            assertEquals(0, totals.receivablePaise)
            assertEquals(750_00, totals.payablePaise, "the label carries the direction, not the sign")
        }

        @Test
        fun `settled customers contribute to neither total`() {
            assertEquals(ShopTotals(0, 0), ShopTotals.of(listOf(0, 0, 0)))
        }

        @Test
        fun `an empty shop is two zeroes`() {
            assertEquals(ShopTotals.EMPTY, ShopTotals.of(emptyList()))
        }
    }

    @Nested
    @DisplayName("customer ordering (P7, §7.2)")
    inner class Ordering {
        @Test
        fun `zero is settled and nothing else is`() {
            assertTrue(isSettled(0))
            assertFalse(isSettled(1))
            assertFalse(isSettled(-1))
        }

        /**
         * P7's question is "who owes me most". The largest receivable is first, a customer the
         * merchant owes sorts below everyone who owes him, and a settled customer stays visible but
         * goes last — he carries no answer to the question at all.
         */
        @Test
        fun `largest receivable first, settled last, payables in between`() {
            val balances = listOf(0L, -500_00L, 100_00L, 900_00L)
            val sorted =
                balances.sortedWith(
                    compareBy({ customerSortKey(it).first }, { customerSortKey(it).second }),
                )
            assertEquals(listOf(900_00L, 100_00L, -500_00L, 0L), sorted)
        }
    }

    @Nested
    @DisplayName("summary periods (§7.4)")
    inner class Periods {
        // A Thursday.
        private val today = LocalDate.of(2026, 7, 23)

        @Test
        fun `today is a single day`() {
            assertEquals(today, SummaryPeriod.TODAY.startDate(today))
            assertEquals(today, SummaryPeriod.TODAY.endDate(today))
        }

        /** §7.4 says Monday start explicitly. `en-IN`'s first day of week is Sunday, which would be off by one. */
        @Test
        fun `the week starts on Monday, not on the locale's first day`() {
            val start = SummaryPeriod.WEEK.startDate(today)

            assertEquals(DayOfWeek.MONDAY, start.dayOfWeek)
            assertEquals(LocalDate.of(2026, 7, 20), start)
        }

        @Test
        fun `a Monday is its own week start`() {
            val monday = LocalDate.of(2026, 7, 20)
            assertEquals(monday, SummaryPeriod.WEEK.startDate(monday))
        }

        @Test
        fun `a Sunday belongs to the week that began six days earlier`() {
            val sunday = LocalDate.of(2026, 7, 26)
            assertEquals(LocalDate.of(2026, 7, 20), SummaryPeriod.WEEK.startDate(sunday))
        }

        /** Calendar month, not a rolling thirty days. */
        @Test
        fun `the month starts on the first`() {
            assertEquals(LocalDate.of(2026, 7, 1), SummaryPeriod.MONTH.startDate(today))
        }

        @Test
        fun `no period reports days that have not happened yet`() {
            SummaryPeriod.entries.forEach { assertEquals(today, it.endDate(today)) }
        }
    }

    @Nested
    @DisplayName("entry validation (§7.5)")
    inner class Validation {
        private val today = LocalDate.of(2026, 7, 27)

        @Test
        fun `a valid entry has no problem`() {
            assertNull(validateEntry("500", today, today))
        }

        @Test
        fun `an empty or zero amount is amount_missing`() {
            assertEquals(EntryProblem.AmountMissing, validateEntry("", today, today))
            assertEquals(EntryProblem.AmountMissing, validateEntry("0", today, today))
            assertEquals(EntryProblem.AmountMissing, validateEntry("0.00", today, today))
        }

        @Test
        fun `an unparseable amount is distinguished from a missing one`() {
            assertEquals(EntryProblem.AmountUnparseable, validateEntry("abc", today, today))
        }

        /** D8: backdating is allowed. A merchant catching up on a week of paper entries depends on it. */
        @Test
        fun `backdating is allowed, however far back`() {
            assertNull(validateEntry("500", today.minusYears(2), today))
        }

        @Test
        fun `future-dating is blocked`() {
            assertEquals(EntryProblem.FutureDate, validateEntry("500", today.plusDays(1), today))
        }

        /**
         * §19's wrong-clock case, from the writing side. `today` is whatever the injected clock says,
         * so a merchant whose phone is a day fast can still record today's sale — the validation
         * compares two values from the same clock rather than one from a clock and one from reality.
         */
        @Test
        fun `a phone whose clock is a day fast can still record today's sale`() {
            val phoneThinksItIs = today.plusDays(1)
            assertNull(validateEntry("500", phoneThinksItIs, phoneThinksItIs))
        }

        @Test
        fun `the amount is checked before the date, so an empty form reports the amount`() {
            assertEquals(EntryProblem.AmountMissing, validateEntry("", today.plusDays(5), today))
        }
    }

    @Nested
    @DisplayName("phone numbers (§5)")
    inner class Phones {
        @Test
        fun `a ten-digit mobile becomes E164`() {
            assertEquals("+919876543210", toE164("9876543210"))
        }

        @Test
        fun `spaces and separators are ignored`() {
            assertEquals("+919876543210", toE164("98765 43210"))
            assertEquals("+919876543210", toE164("98765-43210"))
        }

        @Test
        fun `a number already carrying 91 is not doubled`() {
            assertEquals("+919876543210", toE164("919876543210"))
        }

        /** §5: India only in v1 — 10 digits, first digit 6 to 9. A landline is not a mobile. */
        @Test
        fun `a first digit below six is rejected`() {
            assertNull(toE164("5876543210"))
            assertNull(toE164("1234567890"))
        }

        @Test
        fun `the wrong number of digits is rejected`() {
            assertNull(toE164("98765"))
            assertNull(toE164("98765432101"))
            assertNull(toE164(""))
        }

        @Test
        fun `the national form round-trips back into the field`() {
            assertEquals("9876543210", toNationalDigits("+919876543210"))
            assertEquals("", toNationalDigits(null))
        }
    }

    @Nested
    @DisplayName("search inputs (§7.6)")
    inner class SearchInputs {
        /**
         * Without escaping, a merchant typing `%` matches every customer in the shop — which reads as
         * a bug on the screen he uses most.
         */
        @Test
        fun `wildcards in what the merchant typed are escaped`() {
            assertEquals("""100\%""", Search.escapeLike("100%"))
            assertEquals("""a\_b""", Search.escapeLike("a_b"))
            assertEquals("""a\\b""", Search.escapeLike("""a\b"""))
        }

        @Test
        fun `an ordinary name passes through untouched`() {
            assertEquals("Ram", Search.escapeLike("Ram"))
        }

        /**
         * The phone rule fires on any run of digits: the last four a merchant remembers, the whole
         * number he reads off a contact card, and the prefix he gets halfway through typing.
         */
        @Test
        fun `the phone rule fires on any run of at least three digits`() {
            assertEquals("4821", Search.phoneDigits("4821"))
            assertEquals("4821", Search.phoneDigits(" 4821 "))
            assertEquals("482", Search.phoneDigits("482"))
            assertEquals("9876543210", Search.phoneDigits("9876543210"))
        }

        /** The separators a number is written with are dropped — `phone_e164` carries none of them. */
        @Test
        fun `punctuation between the digits is not matched against the stored number`() {
            assertEquals("9876543210", Search.phoneDigits("98765 43210"))
            assertEquals("919876543210", Search.phoneDigits("+91 98765-43210"))
            assertEquals("9876543210", Search.phoneDigits("(98765)43210"))
        }

        /** Anything with a letter in it is a name, and one or two digits is noise rather than a number. */
        @Test
        fun `a name and a fragment too short to be a number never reach the phone column`() {
            assertNull(Search.phoneDigits("48a1"))
            assertNull(Search.phoneDigits("Shop 4821 Wale"))
            assertNull(Search.phoneDigits("48"))
            assertNull(Search.phoneDigits(""))
            assertNull(Search.phoneDigits("+ "))
        }

        /** What the DAO actually takes: the digits wrapped for a `LIKE` that matches anywhere. */
        @Test
        fun `the phone pattern matches anywhere in the stored number`() {
            assertEquals("%4821%", Search.phonePattern("4821"))
            assertNull(Search.phonePattern("Ramesh"))
        }
    }
}
