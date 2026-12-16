package dev.pocketledger.app.domain

/**
 * The languages the app offers — `docs/SPEC.md` invariant 9.
 *
 * > **English is the default language.** `values/` is English; `values-hi/` and future locales are
 * > opt-in. No auto-switching on device locale. Persist the choice locally and to `account.locale`.
 *
 * Hindi has a complete `values-hi/strings.xml`; the existing selector persists, syncs and applies
 * it. Product's required native-speaker review is a launch sign-off on the resource copy.
 *
 * [tag] is a BCP-47 language tag: it is what goes in `account.locale` (§2, `VARCHAR(8)`), what
 * `app_state.locale` holds, and what the platform's own locale APIs speak. The three agreeing is
 * what makes the choice survive a cold start and a new phone.
 */
enum class AppLocale(
    val tag: String,
) {
    ENGLISH("en"),
    HINDI("hi"),
    ;

    companion object {
        /** Invariant 9: English, always. Never the device's language. */
        val DEFAULT = ENGLISH

        /**
         * A stored tag back into a language, falling back to English.
         *
         * A tag this build does not know is not an error: `account.locale` is a server-mirrored
         * column and a newer app version may have written a language this one cannot render. Falling
         * back shows English, which is the one language `values/` always has.
         */
        fun fromTag(tag: String?): AppLocale = entries.firstOrNull { it.tag == tag } ?: DEFAULT
    }
}
