package dev.pocketledger.app.domain

/**
 * `docs/SPEC.md` §7.6 — search, and the whole of it.
 *
 * > Client-side only, over local SQLite. Case-insensitive substring on `customer.name`, plus
 * > exact-suffix match on the last 4 digits of `phone_e164`. Debounce 200 ms. No server search
 * > endpoint in v1.
 *
 * **The phone half is wider than §7.6 wrote it, deliberately.** The last four digits are what a
 * merchant remembers, but they are not what he types when he has the number in front of him — he
 * types the whole thing, or the first few digits, off a contact card or a bill. Four-digits-exactly
 * answered "no customer by that name" to a merchant looking at the customer's own number, which is
 * the one search result that makes the field look broken. So any run of digits now substring-matches
 * `phone_e164`: the last four still match as a suffix, a full 10-digit number matches inside the
 * stored `+91…`, and a prefix matches from the front.
 *
 * P8 is why it is always visible rather than behind an icon: merchants reach 50–200 customers
 * within weeks, and for this segment an icon is a barrier.
 *
 * The matching itself is SQL, in `CustomerDao`. What lives here is the part that must not be
 * written inside a query string: turning what the merchant typed into arguments that cannot change
 * the shape of the query.
 */
object Search {
    /** §7.6's debounce, in milliseconds. */
    const val DEBOUNCE_MILLIS = 200L

    /**
     * The shortest run of digits that is treated as a phone number rather than as a name.
     *
     * One or two digits is noise — it would match most of the numbers in the shop and put them in
     * front of a merchant who was typing something else. Three is where a query starts to be about
     * one customer.
     */
    private const val PHONE_MIN_DIGITS = 3

    /** What a merchant types between the digits of a number, and what a contact card pastes in. */
    private val PHONE_PUNCTUATION = setOf(' ', '-', '(', ')', '+')

    /** SQLite's default `LIKE` escape, declared with `ESCAPE '\'` in the DAO. */
    private const val ESCAPE = '\\'

    /**
     * Escapes `%`, `_` and the escape character itself so a merchant searching for a name
     * containing one of them gets a literal match rather than a wildcard.
     *
     * Room parameterises values, so this is not an injection defence — the query text is fixed and
     * cannot be rewritten by input. It is a correctness one: without it, typing `%` matches every
     * customer in the shop, which reads as a bug on the one screen the merchant uses most.
     */
    fun escapeLike(query: String): String =
        buildString(query.length) {
            for (character in query) {
                if (character == '%' || character == '_' || character == ESCAPE) append(ESCAPE)
                append(character)
            }
        }

    /**
     * The digits to match a phone against, or `null` when the query is not a number at all.
     *
     * A query counts as a number when it is made only of digits and the punctuation people put
     * between them — `98765 43210`, `+91 98765-43210` and `9876543210` are the same search — and
     * carries at least [PHONE_MIN_DIGITS] of them. The punctuation is dropped rather than matched,
     * because `phone_e164` is stored with none of it.
     *
     * A query with a letter in it is a name search and returns null here, even where it also
     * contains digits: "Shop 4821 Wale" is somebody's name.
     */
    fun phoneDigits(query: String): String? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.all { it.isDigit() || it in PHONE_PUNCTUATION }) return null
        return trimmed.filter(Char::isDigit).takeIf { it.length >= PHONE_MIN_DIGITS }
    }

    /**
     * [phoneDigits] as the `LIKE` argument `CustomerDao` takes, or null where the query is not a
     * number. Nothing is escaped because digits carry neither `%` nor `_`.
     */
    fun phonePattern(query: String): String? = phoneDigits(query)?.let { "%$it%" }
}
