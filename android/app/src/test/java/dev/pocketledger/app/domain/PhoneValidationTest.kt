package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * `docs/SPEC.md` §5's phone format, and the precheck phase 6 puts in front of it.
 *
 * Both run on the device before anything leaves it, which is the same principle §7.5 established at
 * phase 3: every field-level error a merchant reads is produced here, because §3.1's envelope has no
 * field slot and its `message` is for logs.
 */
class PhoneValidationTest {
    @Nested
    @DisplayName("§5: E.164, India only, first digit 6-9")
    inner class Format {
        @Test
        fun `a ten-digit mobile becomes E164`() {
            assertEquals("+919876543210", toE164("9876543210"))
        }

        @Test
        fun `separators and spacing are what a merchant actually types`() {
            assertEquals("+919876543210", toE164("98765 43210"))
            assertEquals("+919876543210", toE164("98765-43210"))
            assertEquals("+919876543210", toE164("+91 98765 43210"))
            assertEquals("+919876543210", toE164("919876543210"))
        }

        @Test
        fun `a landline or a short number is refused`() {
            assertNull(toE164("5876543210"), "§5: the first digit must be 6-9")
            assertNull(toE164("987654321"), "nine digits")
            assertNull(toE164("98765432101"), "eleven digits")
            assertNull(toE164(""))
            assertNull(toE164("not a number"))
        }

        @Test
        fun `every valid first digit is accepted`() {
            for (first in listOf('6', '7', '8', '9')) {
                assertEquals("+91${first}876543210", toE164("${first}876543210"))
            }
        }

        @Test
        fun `the national form round-trips for display`() {
            assertEquals("9876543210", toNationalDigits("+919876543210"))
            assertEquals("", toNationalDigits(null))
        }
    }

    /**
     * The last-four-digits precheck.
     *
     * It is not cosmetic. Without it a mistyped digit on §4.4's SIGN_IN_TO_RESTORE spends an SMS and
     * one of §3.2's three sends per fifteen minutes, and arrives at a `404` the app can only describe
     * with `error_generic`.
     */
    @Nested
    @DisplayName("the sign-in precheck against §4.3's phone_masked")
    inner class Precheck {
        @Test
        fun `the number the khata is actually behind passes`() {
            assertTrue(matchesExpectedNumber("+919876543210", "3210"))
        }

        @Test
        fun `a mistyped digit is caught before an SMS is spent`() {
            assertFalse(matchesExpectedNumber("+919876543211", "3210"))
            assertFalse(matchesExpectedNumber("+919812345678", "3210"))
        }

        /**
         * The add-number and change-number flows are a merchant *declaring* a number, not confirming
         * one, so there is nothing to check against and the check must not block them.
         */
        @Test
        fun `no expectation means nothing to check`() {
            assertTrue(matchesExpectedNumber("+919876543210", null))
            assertTrue(matchesExpectedNumber("+919876543210", ""))
        }

        /** §4.3's `phone_masked` is the last four digits and is never sliced on the client. */
        @Test
        fun `only the ending is compared, never the whole number`() {
            assertTrue(matchesExpectedNumber("+919999993210", "3210"))
        }
    }
}
