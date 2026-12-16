package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * P6's keypad rules — `docs/SPEC.md` invariant 10 and §7.5, from the merchant's thumb.
 *
 * Everything here is about producing something [Money.parseToPaise] can turn into integer paise. The
 * keypad is the only way an amount enters the app, so a state it can reach that the parser rejects
 * is a save button that does nothing.
 */
@DisplayName("The amount keypad")
class AmountEntryTest {
    private fun type(keys: String): String =
        keys.fold("") { current, key ->
            AmountEntry.press(
                current,
                when (key) {
                    '.' -> KeypadKey.Decimal
                    '<' -> KeypadKey.Backspace
                    else -> KeypadKey.Digit(key)
                },
            )
        }

    @Test
    fun `types digits in order`() {
        assertEquals("250", type("250"))
    }

    @Test
    fun `backspace removes the last digit`() {
        assertEquals("25", type("250<"))
    }

    @Test
    fun `backspace on an empty field does nothing`() {
        assertEquals("", type("<<<"))
    }

    /** ₹05 is not a thing a merchant means. */
    @Test
    fun `a leading zero is replaced by the next digit`() {
        assertEquals("5", type("05"))
    }

    @Test
    fun `zero on its own survives, because it is a state on the way to something`() {
        assertEquals("0", type("0"))
    }

    /** 50 paise: the merchant types a separator first and means ₹0.50. */
    @Test
    fun `a separator on an empty field becomes a leading zero`() {
        assertEquals("0.50", type(".50"))
        assertEquals(50L, Money.parseToPaise(type(".50")))
    }

    @Test
    fun `a second separator is refused`() {
        assertEquals("2.5", type("2.5."))
    }

    /** Invariant 10: paise, so two decimal places and not a third. */
    @Test
    fun `a third decimal digit is refused rather than rounded`() {
        assertEquals("10.55", type("10.555"))
    }

    @Test
    fun `backspace crosses the separator`() {
        assertEquals("10", type("10.5<<"))
    }

    /**
     * Nine, not fifteen — see [AmountEntry]'s constant.
     *
     * The old limit was what `Money` could parse, which made it a property of `Long` rather than a
     * decision. Nine integer digits is ₹99,99,99,999.99, which is the largest amount that stays
     * under the server's `MAX_AMOUNT_PAISE`, so nothing reachable on this keypad is an amount
     * `sync/push` will reject.
     */
    @Test
    fun `the integer part stops where the server's amount ceiling starts`() {
        val nine = "1".repeat(9)
        assertEquals(nine, type(nine + "9"))
        // The guard is only worth having if the boundary itself still parses — and clears.
        val paise = Money.parseToPaise(nine)
        assertNotNull(paise)
        assertNull(validateEntry(nine, LocalDate.EPOCH, LocalDate.EPOCH))
    }

    @Test
    fun `an amount above the ceiling is refused even where it was pasted rather than typed`() {
        // The opening-balance field is a plain text box with no keypad in front of it, so this is
        // the state the keypad cannot reach but the form still has to answer for.
        assertEquals(
            EntryProblem.AmountTooLarge,
            validateEntry("2000000000", LocalDate.EPOCH, LocalDate.EPOCH),
        )
    }

    /**
     * Every state the keypad can reach either parses or is a prefix of one that does.
     *
     * The empty field and a trailing separator are the two that do not parse, and both are states
     * the merchant is passing through rather than states he can save from — §7.5's `amount_paise > 0`
     * is what refuses them, with `entry_error_zero` to say so.
     */
    @Test
    fun `an in-progress amount either parses or is a prefix of one that does`() {
        assertNull(Money.parseToPaise(type("")))
        assertNull(Money.parseToPaise(type("2.")))
        assertEquals(20_000L, Money.parseToPaise(type("200")))
        assertEquals(20_050L, Money.parseToPaise(type("200.50")))
    }

    private fun assertNotNull(value: Long?) = assertEquals(true, value != null)
}
