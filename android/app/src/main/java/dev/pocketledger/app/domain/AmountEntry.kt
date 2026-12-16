package dev.pocketledger.app.domain

/**
 * The keypad on P6's entry screen, as a pure function.
 *
 * P6 shows a keypad drawn by the app rather than the system keyboard, and `cd_delete_digit` —
 * *"Delete last digit"* — is in the shipped string deck, which is what makes the custom keypad a
 * specified thing rather than a preference. §4 of the product spec explains why: *"Entry speed
 * decides whether the product lives. Tap customer, type amount, save."* A keypad that is already on
 * screen removes the keyboard animation from the critical path and stops a stray letter reaching an
 * amount field at all.
 *
 * The rules live here, in `domain/`, rather than in the composable, because every one of them is a
 * decision that can be got wrong and none of them needs a device to test. Invariant 10 is the
 * reason they exist at all: money is integer paise end to end, so what the merchant types is
 * constrained to something [Money.parseToPaise] can turn into one.
 */
object AmountEntry {
    /**
     * The most rupees the keypad will take, chosen so the keypad cannot produce an amount the
     * server refuses.
     *
     * It was 15 — what [Money] can parse — which made the keypad's own limit a property of `Long`
     * rather than a decision. `MAX_AMOUNT_PAISE` is ₹100 crore, and nine integer digits tops out at
     * ₹99,99,99,999.99, which is just under it. So every amount reachable by thumb is an amount
     * `sync/push` accepts, and the ceiling in `validateEntry` is left guarding the one field that
     * does not go through this keypad: the opening balance, which is a plain text box a merchant
     * can paste into.
     */
    private const val MAX_INTEGER_DIGITS = 9

    /** Invariant 10: paise. Two decimal places and not one more. */
    private const val MAX_DECIMAL_DIGITS = 2

    const val DECIMAL_SEPARATOR = '.'

    /**
     * Applies one key press to what is already typed.
     *
     * Every rejected press returns [current] unchanged rather than throwing or beeping — a keypad
     * that silently declines the sixteenth digit is doing what the merchant expects, and there is no
     * string for "that is too many digits" precisely because there should never be a need for one.
     */
    fun press(
        current: String,
        key: KeypadKey,
    ): String =
        when (key) {
            is KeypadKey.Digit -> appendDigit(current, key.value)
            KeypadKey.Decimal -> appendDecimal(current)
            KeypadKey.Backspace -> current.dropLast(1)
        }

    private fun appendDigit(
        current: String,
        digit: Char,
    ): String {
        val separator = current.indexOf(DECIMAL_SEPARATOR)
        if (separator >= 0) {
            val decimals = current.length - separator - 1
            return if (decimals >= MAX_DECIMAL_DIGITS) current else current + digit
        }
        // A leading zero is replaced rather than kept: "0" then "5" is ₹5, never ₹05. The exception
        // is a zero that is about to become "0.something", which appendDecimal handles.
        if (current == "0") return digit.toString()
        if (current.length >= MAX_INTEGER_DIGITS) return current
        return current + digit
    }

    private fun appendDecimal(current: String): String =
        when {
            current.contains(DECIMAL_SEPARATOR) -> current
            // "." on an empty field means "0." — a merchant entering 50 paise types . 5 0 and
            // means ₹0.50, and leaving it as ".50" would not parse.
            current.isEmpty() -> "0$DECIMAL_SEPARATOR"
            else -> current + DECIMAL_SEPARATOR
        }
}

/** The twelve keys P6 draws, and no others. */
sealed interface KeypadKey {
    data class Digit(
        val value: Char,
    ) : KeypadKey

    data object Decimal : KeypadKey

    data object Backspace : KeypadKey
}
