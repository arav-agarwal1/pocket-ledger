package dev.pocketledger.app.domain

import java.time.LocalDate

/*
 * `docs/SPEC.md` §7.5, plus §5's phone format.
 *
 * These return a reason, never a message. Invariant 11 keeps the words in `strings.xml` and the
 * screen maps a reason to a key — which is also what lets §3.1's `validation_failed` stay unusable
 * as display text: phase 1 put the failing field in `message`, and `message` is for logs. Every
 * field-level error a merchant reads is produced here, on the device, before anything is written.
 */

/** §7.5's rules for one entry. [Valid] carries nothing; the caller already holds the values. */
sealed interface EntryProblem {
    /** §7.5 `amount_paise > 0`. The field is empty or reads zero — `entry_error_zero`. */
    data object AmountMissing : EntryProblem

    /** Not a number the formatter can take — `error_amount_invalid`. */
    data object AmountUnparseable : EntryProblem

    /**
     * Above [MAX_AMOUNT_PAISE] — `error_amount_invalid`, the same string as an unparseable one.
     *
     * A distinct reason with a shared message, deliberately: the two are different facts and the
     * domain should be able to tell them apart, but *"Enter a valid amount"* is already the right
     * thing to say about ₹200 crore of udhaar, and inventing a second string to say it differently
     * would be copy for a case no real merchant reaches.
     */
    data object AmountTooLarge : EntryProblem

    /** §7.5: `entry_date` must not be in the future — `entry_error_future_date`. D8 allows backdating. */
    data object FutureDate : EntryProblem
}

/**
 * The ceiling on one entry, matching `schemas.sync.MAX_AMOUNT_PAISE` on the server.
 *
 * ₹100 crore, which is four orders of magnitude past any khata this app is for. It is not a
 * judgement about how much udhaar a shop can carry — it is that a balance is a sum of these in a
 * `Long`, so entries near that type's ceiling overflow the figure at the top of the customer screen
 * rather than merely looking absurd. [AmountEntry] keeps the keypad below it, so a merchant typing
 * with his thumb can never reach this; the check is for the paste into the opening-balance field,
 * which is a plain text box.
 */
const val MAX_AMOUNT_PAISE = 100_000_000_000L

/**
 * Validates an entry against §7.5, in the order the merchant filled the form in.
 *
 * [today] comes from an injected clock rather than `LocalDate.now()`. A merchant whose phone clock
 * is a day fast would otherwise be blocked from recording today's sale, which is the one thing the
 * app exists to do — §19 tests exactly this case. The check stays because future-dating is a real
 * mistake, but nothing about it may depend on a clock this code reads for itself.
 */
fun validateEntry(
    amountInput: String,
    entryDate: LocalDate,
    today: LocalDate,
): EntryProblem? {
    val paise = Money.parseToPaise(amountInput)
    return when {
        amountInput.isBlank() -> EntryProblem.AmountMissing
        paise == null -> EntryProblem.AmountUnparseable
        paise <= 0L -> EntryProblem.AmountMissing
        paise > MAX_AMOUNT_PAISE -> EntryProblem.AmountTooLarge
        entryDate.isAfter(today) -> EntryProblem.FutureDate
        else -> null
    }
}

/** §7.5: `note` max 160 characters, matching `entry.note VARCHAR(160)` in §2. */
const val NOTE_MAX_LENGTH = 160

/** §2: `customer.name VARCHAR(120)`. */
const val CUSTOMER_NAME_MAX_LENGTH = 120

/** `customer_error_name_empty`. A name is the only thing a customer row cannot do without. */
fun isCustomerNameValid(name: String): Boolean = name.isNotBlank()

/**
 * What actually gets written for a name the merchant typed.
 *
 * Trimmed, because a field is easy to lead with a space and *"  Ramesh"* sorts before every real
 * name on P5's list; capped, because the column is `VARCHAR(120)` and the server refuses above it.
 * The screens cap while typing too — this is the second place, for the path a screen forgets, and
 * for `AddPhoneSheet`, which fills the field from the contact picker rather than the keyboard.
 */
fun cleanName(raw: String): String = raw.trim().take(CUSTOMER_NAME_MAX_LENGTH)

/**
 * §5: E.164, India only in v1 — `+91`, 10 digits, first digit 6 to 9.
 *
 * Takes what the merchant typed into a national-format field and returns E.164, or `null`. The
 * `+91` is prepended here and never by the screen, because `add_phone_country_code` is a label the
 * merchant reads and not a value the app builds a number out of.
 */
fun toE164(nationalInput: String): String? {
    val digits = nationalInput.filter { it.isDigit() }
    val national = digits.removePrefix("91").takeIf { digits.length == 12 && digits.startsWith("91") } ?: digits
    if (national.length != INDIA_NATIONAL_DIGITS) return null
    if (national.first() !in '6'..'9') return null
    return "+91$national"
}

/** Strips `+91` for display in a national-format field beside `add_phone_country_code`. */
fun toNationalDigits(e164: String?): String = e164?.removePrefix("+91").orEmpty()

/**
 * Does [e164] match the number §4.4's SIGN_IN_TO_RESTORE is asking for?
 *
 * [expectedLastFour] is §4.3's `phone_masked` — the last four digits, exactly as probe sent them and
 * never sliced on the client. `restore_signin_body` has already put
 * them on screen: *"Enter the number ending %1$s."*
 *
 * The check exists so an ordinary typo never reaches the server. Without it a mistyped digit costs
 * an SMS, one of §3.2's three sends per fifteen minutes, and ends in a `404` the app can only
 * describe with `error_generic`, which records both the
 * refusal and the copy that is missing from it.
 *
 * A null expectation means there is nothing to check against: the add-number and change-number flows
 * are the merchant declaring a number, not confirming one.
 */
fun matchesExpectedNumber(
    e164: String,
    expectedLastFour: String?,
): Boolean {
    if (expectedLastFour.isNullOrBlank()) return true
    return e164.endsWith(expectedLastFour)
}

private const val INDIA_NATIONAL_DIGITS = 10
