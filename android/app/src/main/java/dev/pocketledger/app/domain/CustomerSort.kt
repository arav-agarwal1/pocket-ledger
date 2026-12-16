package dev.pocketledger.app.domain

/**
 * How the khata screen orders its customers — `docs/SPEC.md` §7.7.
 *
 * P7 is the default and is unchanged: *"customers sort by amount outstanding, descending; settled
 * stay visible and dimmed"*. It answers "who owes me most", which is the right question to answer
 * by default and the wrong only one to offer once a merchant has two hundred customers and is
 * looking for one by name, or chasing whoever he has not seen the longest.
 *
 * [key] is what `app_state.customer_sort` holds and what §12a's `customer_sort_options` names. It
 * is persisted, so it is a contract: renaming a member is fine, renaming a key strands every device
 * that stored the old one on the default.
 */
enum class CustomerSort(
    val key: String,
) {
    /** P7. Settled last, then most owed first. */
    OUTSTANDING("outstanding"),

    /** A–Z on the name, settled rows sorting where their name puts them. */
    NAME("name"),

    /** Most recent activity first — who I have seen lately. */
    RECENT_ACTIVITY("recent_activity"),

    /** Oldest activity first — who I have not seen in months, which is who to chase. */
    OLDEST_ACTIVITY("oldest_activity"),

    /** Newest customer first. `created_at`, so a row that has not synced sorts last. */
    NEWEST("newest"),
    ;

    companion object {
        /** P7, and what every list shows until the merchant chooses otherwise. */
        val DEFAULT = OUTSTANDING

        /**
         * A stored or server-sent key back into an ordering, or null.
         *
         * Null rather than [DEFAULT] because the two callers want different things from a bad
         * value: a stored key that no longer exists should fall back to the default, and a key in
         * `customer_sort_options` that this build does not know should be dropped from the list
         * rather than silently become a second copy of the default.
         */
        fun fromKey(key: String?): CustomerSort? = entries.firstOrNull { it.key == key }
    }
}
