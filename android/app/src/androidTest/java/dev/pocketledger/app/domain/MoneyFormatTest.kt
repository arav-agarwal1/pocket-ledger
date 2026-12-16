package dev.pocketledger.app.domain

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/**
 * `docs/SPEC.md` §14 — *"Indian grouping: `₹1,23,456`"* — and §19's *"Indian digit grouping and paise
 * rounding at boundary values."*
 *
 * **This is the only place those assertions can live.** Indian grouping needs two group sizes, three
 * digits and then twos, which is an ICU capability; `java.text.DecimalFormat` carries a single
 * `groupingSize` and cannot express it under any pattern. Android has backed `java.text` with ICU
 * since API 24, so `en-IN` groups correctly on every device this app supports, while the same call
 * on the desktop JDK that runs `MoneyTest` returns `₹12,345,678`. `MoneyTest` therefore covers
 * everything runtime-independent and this test covers the grouping, on a device, where a real ICU
 * is running.
 *
 * **Every assertion here is made under a hostile default locale.** [Locale.getDefault] is set to
 * Germany for the duration, which groups in threes with `.`, uses `,` as its decimal separator and
 * places the currency symbol as a suffix — three visible differences from `en-IN`. Changing
 * [Money] to `NumberFormat.getCurrencyInstance()` or to `Locale.getDefault()` therefore fails this
 * class rather than passing it silently on a developer's `en-IN` handset. §14 fixes the locale at
 * `en-IN` deliberately: lakh grouping is a property of the money, not of the reader.
 */
@RunWith(AndroidJUnit4::class)
class MoneyFormatTest {
    private lateinit var originalLocale: Locale

    /**
     * A currency formatter built the way §14 names it, used as the reference for what locale data
     * — not this app — says an INR amount looks like.
     */
    private fun reference(
        rupees: String,
        fractionDigits: Int,
    ): String =
        NumberFormat
            .getCurrencyInstance(INDIA)
            .apply {
                currency = Currency.getInstance("INR")
                minimumFractionDigits = fractionDigits
                maximumFractionDigits = fractionDigits
            }.format(rupees.toBigDecimal())

    @Before
    fun useAHostileDefaultLocale() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(HOSTILE)
    }

    @After
    fun restoreTheDefaultLocale() {
        Locale.setDefault(originalLocale)
    }

    /**
     * The premise of the whole class: the default locale really does format INR differently, so a
     * passing assertion below is evidence about `en-IN` and not a coincidence. If this ever fails,
     * the other tests here have stopped discriminating and the hostile locale needs replacing.
     */
    @Test
    fun theHostileDefaultLocaleFormatsRupeesDifferentlyFromIndia() {
        val underDefault =
            NumberFormat
                .getCurrencyInstance(Locale.getDefault())
                .apply { currency = Currency.getInstance("INR") }
                .format(123_456.toBigDecimal())
        assertFalse(
            "$HOSTILE must not group or place INR the way en-IN does, or this class proves nothing",
            underDefault.contains("1,23,456"),
        )
    }

    // ── §14 grouping, at the boundaries ──────────────────────────────────────

    /** Below the first break there is no separator at all: 99_900 paise is ₹999. */
    @Test
    fun underAThousandRupeesCarriesNoSeparator() {
        assertEquals(reference("999", 0), Money.format(99_900))
        assertTrue(Money.format(99_900).endsWith("999"))
    }

    /** The first break is a thousand and it is a group of three: 100_000 paise is ₹1,000. */
    @Test
    fun theFirstGroupBreakIsAThousandAndGroupsThreeDigits() {
        assertEquals(reference("1000", 0), Money.format(100_000))
        assertTrue(Money.format(100_000).endsWith("1,000"))
    }

    /**
     * The lakh break, and the one §14 writes out literally: 12_345_600 paise is `₹1,23,456` and
     * never `₹123,456`. Western grouping would produce a `123,456` tail here.
     */
    @Test
    fun aLakhGroupsInTwosAboveTheThousand() {
        assertEquals(reference("123456", 0), Money.format(12_345_600))
        assertTrue(Money.format(12_345_600).endsWith("1,23,456"))
        assertFalse(Money.format(12_345_600).contains("123,456"))
    }

    /**
     * The crore break: 1_234_567_800 paise is `₹1,23,45,678`. Two two-digit groups above the
     * thousand, which is the pattern no single `groupingSize` can produce.
     */
    @Test
    fun aCroreKeepsGroupingInTwos() {
        assertEquals(reference("12345678", 0), Money.format(1_234_567_800))
        assertTrue(Money.format(1_234_567_800).endsWith("1,23,45,678"))
        assertFalse(Money.format(1_234_567_800).contains("12,345,678"))
    }

    // ── §14 paise, shown only when non-zero ──────────────────────────────────

    @Test
    fun wholeRupeesCarryNoFractionAtAnyBoundary() {
        listOf(99_900L, 100_000L, 12_345_600L, 1_234_567_800L).forEach { paise ->
            val formatted = Money.format(paise)
            assertFalse("$paise showed a fraction it does not have: $formatted", formatted.contains("."))
        }
    }

    @Test
    fun paiseAppearWithBothDigitsAndKeepTheGrouping() {
        assertEquals(reference("123456.50", 2), Money.format(12_345_650))
        assertTrue(Money.format(12_345_650).endsWith("1,23,456.50"))
        assertEquals(reference("12345678.05", 2), Money.format(1_234_567_805))
        assertTrue(Money.format(1_234_567_805).endsWith("1,23,45,678.05"))
    }

    /**
     * The decimal separator is `.` because `en-IN` says so, not because the app assumes it. Under
     * the hostile default it would be `,`, which would also collide with the group separator.
     */
    @Test
    fun theDecimalSeparatorComesFromIndiaAndNotFromTheDefaultLocale() {
        assertTrue(Money.format(12_345_650).contains(".50"))
        assertFalse(Money.format(12_345_650).endsWith(",50"))
    }

    // ── §14 "never string-concatenate a currency symbol" ─────────────────────

    /**
     * The symbol is whatever `en-IN` locale data carries for INR, at the position that locale data
     * puts it, and the rest of the string is the reference formatter's output character for
     * character. A hand-placed symbol, a hardcoded `Rs.`, or the ISO fallback `INR` that appears
     * when a formatter is handed a currency it has no symbol for all fail here.
     */
    @Test
    fun theSymbolAndItsPlacementComeFromLocaleDataRatherThanFromTheApp() {
        val symbol = Currency.getInstance("INR").getSymbol(INDIA)
        val formatted = Money.format(12_345_600)

        assertEquals(reference("123456", 0), formatted)
        assertTrue("expected the en-IN INR symbol '$symbol' in $formatted", formatted.contains(symbol))
        assertEquals("the symbol is placed where en-IN places it", reference("123456", 0).indexOf(symbol), formatted.indexOf(symbol))
        assertFalse(formatted.contains("INR"))
        assertFalse(formatted.contains("Rs"))
    }

    /**
     * Zero is money too — it renders as an amount with a symbol, not as an empty field. The khata
     * home shows it for a settled customer.
     */
    @Test
    fun zeroIsFormattedAsAnAmountWithASymbol() {
        assertEquals(reference("0", 0), Money.format(0))
        assertTrue(Money.format(0).contains(Currency.getInstance("INR").getSymbol(INDIA)))
    }

    /**
     * P6 puts direction in the colour and the label, so [Money.format] renders the magnitude. The
     * grouping of a payable is the grouping of the same receivable.
     */
    @Test
    fun aPayableGroupsIdenticallyToTheSameReceivable() {
        assertEquals(Money.format(12_345_600), Money.format(-12_345_600))
    }

    private companion object {
        val INDIA: Locale = Locale.forLanguageTag("en-IN")

        /**
         * Germany differs from `en-IN` in all three of the things §14 pins: it groups in threes,
         * its group separator is `.` and its decimal separator is `,`, and it puts the currency
         * symbol after the number.
         */
        val HOSTILE: Locale = Locale.GERMANY
    }
}
