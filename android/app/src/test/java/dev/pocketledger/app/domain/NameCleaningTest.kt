package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * [cleanName] — what actually reaches `customer.name` and `account.owner_name`.
 *
 * The screens cap while the merchant types, which is the right place for it and is not the same
 * thing as the value being clean: a name can also arrive from the contact picker, from a paste, or
 * with a space the merchant left on the end and cannot see. This is the one function every one of
 * those paths goes through.
 */
@DisplayName("Names on their way to the ledger")
class NameCleaningTest {
    @Test
    fun `edges are trimmed`() {
        assertEquals("Ramesh", cleanName("  Ramesh  "))
    }

    @Test
    fun `inner spacing is the merchant's and is left alone`() {
        assertEquals("Ramesh Kumar Gupta", cleanName("Ramesh Kumar Gupta"))
    }

    @Test
    fun `a name longer than the column is cut rather than refused`() {
        val long = "र".repeat(CUSTOMER_NAME_MAX_LENGTH + 40)

        val cleaned = cleanName(long)

        // §2 sizes the column at 120 and the server refuses above it. Refusing here instead would
        // need a string for "name too long", which the deck does not have and should not need.
        assertEquals(CUSTOMER_NAME_MAX_LENGTH, cleaned.length)
    }

    @Test
    fun `trimming happens before the cut, so trailing space never costs a character`() {
        val padded = " " + "a".repeat(CUSTOMER_NAME_MAX_LENGTH) + " "

        assertEquals(CUSTOMER_NAME_MAX_LENGTH, cleanName(padded).length)
        assertTrue(cleanName(padded).all { it == 'a' })
    }

    @Test
    fun `whitespace alone is not a name, and the form is what says so`() {
        // `cleanName` reduces it to empty; `isCustomerNameValid` is what refuses it, and the two
        // are separate because the merchant has to be told *before* the write, in his own language.
        assertEquals("", cleanName("   "))
        assertFalse(isCustomerNameValid("   "))
    }
}
