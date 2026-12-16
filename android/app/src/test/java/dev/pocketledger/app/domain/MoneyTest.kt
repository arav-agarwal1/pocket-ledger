package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * `docs/SPEC.md` §19: *"Indian digit grouping and paise rounding at boundary values."*
 *
 * **Grouping is not asserted here.** Indian lakh grouping needs two group sizes and is an ICU
 * capability; `java.text.DecimalFormat` holds a single `groupingSize` and cannot express it under
 * any pattern. Android has backed `java.text` with ICU since API 24 so it is correct on every
 * supported device, but this JVM formats ₹1,23,45,678 as `₹12,345,678`. Asserting grouping here
 * would test the desktop JDK's locale data, which the app never runs against. `MoneyFormatTest` in
 * `androidTest` carries those assertions, on a device.
 *
 * What is here is everything that does not depend on the runtime's locale data: the paise rule, the
 * magnitude rule, parsing, and the edit-field round trip.
 *
 * Assertions strip the currency symbol and its spacing for the same reason — those come from locale
 * data too, and a test that pins them is a claim about the runtime rather than about §14.
 */
class MoneyTest {
    private fun grouping(formatted: String): String = formatted.filter { it.isDigit() || it == ',' || it == '.' }

    @Nested
    @DisplayName("runtime-independent formatting")
    inner class Formatting {
        @Test
        fun `the first group break is at a thousand`() {
            assertEquals("999", grouping(Money.format(99_900)))
            assertEquals("1,000", grouping(Money.format(100_000)))
        }

        @Test
        fun `zero formats as zero rather than as an empty string`() {
            assertEquals("0", grouping(Money.format(0)))
        }
    }

    @Nested
    @DisplayName("paise")
    inner class Paise {
        @Test
        fun `whole rupees carry no decimal at all`() {
            assertEquals("1,234", grouping(Money.format(123_400)))
        }

        @Test
        fun `a non-zero paise value shows both digits`() {
            assertEquals("1,234.50", grouping(Money.format(123_450)))
        }

        @Test
        fun `a single paise is not rounded away`() {
            assertEquals("0.01", grouping(Money.format(1)))
            assertEquals("1,234.01", grouping(Money.format(123_401)))
        }

        @Test
        fun `a value with paise keeps exactly two decimal places`() {
            assertEquals("0.50", grouping(Money.format(50)))
        }

        @Test
        fun `99 paise stays under a rupee`() {
            assertEquals("0.99", grouping(Money.format(99)))
        }
    }

    @Nested
    @DisplayName("magnitude, never a sign")
    inner class Magnitude {
        /**
         * P6 puts direction in the colour and the label. A minus sign would be a second encoding of
         * the same thing, and on a khata it reads as an error rather than as "you owe him".
         */
        @Test
        fun `a payable formats identically to the same receivable`() {
            assertEquals(Money.format(123_400), Money.format(-123_400))
        }
    }

    @Nested
    @DisplayName("parsing what the merchant typed")
    inner class Parsing {
        @Test
        fun `whole rupees become paise`() {
            assertEquals(50_000L, Money.parseToPaise("500"))
        }

        @Test
        fun `two decimal places are paise`() {
            assertEquals(50_050L, Money.parseToPaise("500.50"))
            assertEquals(50_005L, Money.parseToPaise("500.05"))
        }

        @Test
        fun `one decimal place is tenths of a rupee, not paise`() {
            assertEquals(50_050L, Money.parseToPaise("500.5"))
        }

        /**
         * Rejected rather than rounded. Silently turning ₹10.555 into ₹10.56 changes a figure the
         * merchant entered, and invariant 10 has no representation for a third decimal.
         */
        @Test
        fun `three decimal places are rejected, not rounded`() {
            assertNull(Money.parseToPaise("10.555"))
        }

        @Test
        fun `grouping separators and a pasted rupee symbol are tolerated`() {
            assertEquals(12_345_600L, Money.parseToPaise("1,23,456"))
            assertEquals(50_000L, Money.parseToPaise("₹500"))
        }

        @Test
        fun `text, blanks and negatives are not amounts`() {
            assertNull(Money.parseToPaise(""))
            assertNull(Money.parseToPaise("   "))
            assertNull(Money.parseToPaise("abc"))
            // §7.5 has no negative amounts; direction is a column, not a sign.
            assertNull(Money.parseToPaise("-500"))
        }

        @Test
        fun `zero parses, because it is validation that rejects it and not the parser`() {
            assertEquals(0L, Money.parseToPaise("0"))
        }
    }

    @Nested
    @DisplayName("the edit field round-trips")
    inner class RoundTrip {
        /**
         * Opening an entry to edit it puts [Money.rupeesInput] in the field; saving runs
         * [Money.parseToPaise] over it. If those two ever disagree, editing an entry without touching
         * the amount silently changes it.
         */
        @Test
        fun `every boundary value survives paise to field to paise`() {
            listOf(0L, 1L, 99L, 100L, 12_345L, 100_000L, 12_345_600L, 1_234_567_800L).forEach { paise ->
                assertEquals(paise, Money.parseToPaise(Money.rupeesInput(paise)), "round trip failed for $paise")
            }
        }

        @Test
        fun `the field carries no symbol and no grouping`() {
            assertEquals("123456", Money.rupeesInput(12_345_600))
            assertEquals("1234.5", Money.rupeesInput(123_450))
        }
    }
}
