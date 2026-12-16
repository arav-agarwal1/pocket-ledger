package dev.pocketledger.app.domain

import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/**
 * `docs/SPEC.md` §14 — money, through one formatter and only this one.
 *
 * > Always through one formatter. Indian grouping: `₹1,23,456`. Paise shown only when non-zero.
 * > Never string-concatenate a currency symbol.
 *
 * ```kotlin
 * NumberFormat.getCurrencyInstance(Locale("en", "IN"))
 * ```
 *
 * The symbol is never concatenated: it comes from the formatter, which is also what places it
 * correctly. Invariant 10 keeps every amount an integer paise value end to end, so nothing here
 * ever sees a float.
 *
 * **The locale is fixed at `en-IN` and does not follow the app's language.** Two rules force that
 * and they pull the same way: §14 requires Western Arabic digits in every locale including Hindi,
 * and Indian lakh/crore grouping is a property of the money, not of the reader — ₹1,23,456 is
 * grouped that way for a merchant reading Hindi exactly as it is for one reading English. Handing
 * the platform the device locale would give a merchant in a `hi` UI the same digits by luck rather
 * than by rule, and any locale added later would break it silently.
 *
 * **Lakh grouping is only correct on a device, and that is why it is tested on one.** Indian
 * grouping needs two group sizes — three digits, then twos — which is an ICU capability;
 * `java.text.DecimalFormat` carries a single `groupingSize` and cannot express it at all, whatever
 * pattern it is given. Android has backed `java.text` with ICU since API 24, so `en-IN` groups
 * correctly on every device this app supports, while the same call on a desktop JDK returns
 * `₹12,345,678`. The consequence is that §14's grouping rule cannot be verified by a JVM unit test:
 * `MoneyTest` covers everything runtime-independent and `MoneyFormatTest` in `androidTest` asserts
 * the grouping where a real ICU is running.
 */
object Money {
    private const val PAISE_PER_RUPEE = 100L

    /**
     * `en-IN` rather than the device locale, and rather than [Locale.getDefault]. §14 names
     * `Locale("en", "IN")`; the language-tag form is the same locale without the deprecated
     * constructor.
     */
    private val indianLocale: Locale = Locale.forLanguageTag("en-IN")
    private val rupee: Currency = Currency.getInstance("INR")

    /**
     * Formats the **magnitude** of an amount — `₹1,23,456`, or `₹1,23,456.50` when there are paise.
     *
     * There is deliberately no signed variant. P6 puts direction in the colour and the label
     * (`home_receivable` / `home_payable`, green / red) on every screen that shows money, so a
     * minus sign would be a second, weaker encoding of something the merchant is already being
     * told — and one that reads as an error rather than as "you owe him".
     */
    fun format(paise: Long): String {
        val magnitude = if (paise < 0) -paise else paise
        val formatter =
            NumberFormat.getCurrencyInstance(indianLocale).apply {
                currency = rupee
                // §14: paise shown only when non-zero. A khata is kept in whole rupees almost
                // always, and ".00" on every row is noise the merchant has to read past.
                val fractionDigits = if (magnitude % PAISE_PER_RUPEE == 0L) 0 else 2
                minimumFractionDigits = fractionDigits
                maximumFractionDigits = fractionDigits
            }
        return formatter.format(magnitude.toBigDecimal().movePointLeft(2))
    }

    /**
     * Parses what the merchant typed into the amount field into integer paise, or `null` if it is
     * not a usable amount.
     *
     * Accepts whole rupees and up to two decimal places. Grouping separators are tolerated because
     * a keyboard and a paste can both produce them; anything beyond two decimals is rejected rather
     * than rounded, since silently turning ₹10.555 into ₹10.56 changes a figure the merchant
     * entered. §7.5's `amount_paise > 0` is checked by the caller, not here — zero parses fine, it
     * just fails validation, and the two produce different messages.
     */
    fun parseToPaise(input: String): Long? {
        val cleaned =
            input
                .trim()
                .replace(",", "")
                .replace("₹", "")
                .trim()
        if (cleaned.isEmpty()) return null
        if (!cleaned.matches(AMOUNT_PATTERN)) return null
        return runCatching {
            cleaned.toBigDecimal().movePointRight(2).longValueExact()
        }.getOrNull()
    }

    /**
     * What P6's keypad shows while the merchant is still typing.
     *
     * [format] cannot do this job: it takes a settled amount, and a half-typed one has states no
     * `Long` can hold — an empty field, a trailing separator, a single decimal digit that is not yet
     * two. Rounding those to the nearest paise and formatting them would make digits appear and
     * disappear under the merchant's thumb.
     *
     * So the integer part goes through the same `NumberFormat` as everything else — §14's *"always
     * through one formatter"*, and the symbol is placed by the formatter rather than concatenated —
     * and the fractional part the merchant has typed so far is appended to it as typed. The
     * separator is a numeric one, not a word: `docs/CONVENTIONS.md` forbids composing a *sentence* by
     * concatenation because Hindi word order differs, and a decimal point has no word order.
     */
    fun formatTyped(raw: String): String {
        if (raw.isEmpty()) return format(0)
        val separator = raw.indexOf('.')
        if (separator < 0) {
            return format((raw.toLongOrNull() ?: return format(0)) * PAISE_PER_RUPEE)
        }
        val rupees = raw.substring(0, separator).ifEmpty { "0" }.toLongOrNull() ?: return format(0)
        val typedDecimals = raw.substring(separator + 1)
        return format(rupees * PAISE_PER_RUPEE) + decimalSeparator() + typedDecimals
    }

    /** The locale's own decimal separator, read from the formatter rather than assumed to be a dot. */
    private fun decimalSeparator(): Char =
        (NumberFormat.getCurrencyInstance(indianLocale) as? java.text.DecimalFormat)
            ?.decimalFormatSymbols
            ?.decimalSeparator
            ?: '.'

    /**
     * The inverse of [parseToPaise]: paise back into what the amount field should contain when the
     * merchant opens an existing entry to edit it.
     *
     * Plain digits — no symbol, no grouping, no locale. This is the *contents of an input field*,
     * not text a merchant reads, and it has to round-trip through [parseToPaise] unchanged. §14's
     * formatter is for display; putting `₹1,23,456` in an editable field would mean the app parsing
     * back its own presentation.
     */
    fun rupeesInput(paise: Long): String {
        val magnitude = if (paise < 0) -paise else paise
        return magnitude
            .toBigDecimal()
            .movePointLeft(2)
            .stripTrailingZeros()
            .toPlainString()
    }

    /** Digits, optionally a decimal point and one or two more digits. No sign: §7.5 has no negative amounts. */
    private val AMOUNT_PATTERN = Regex("""^\d{1,15}(\.\d{1,2})?$""")
}
