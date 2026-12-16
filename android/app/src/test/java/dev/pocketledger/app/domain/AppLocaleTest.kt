package dev.pocketledger.app.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Invariant 9's language choice.
 *
 * > **English is the default language.** `values/` is English; `values-hi/` and future locales are
 * > opt-in. **No auto-switching on device locale.**
 *
 * The tag is the value that travels: it goes in `account.locale` (§2, `VARCHAR(8)`), in
 * `app_state.locale`, and into the platform's locale APIs. The three have to agree or the choice
 * does not survive a cold start.
 */
@DisplayName("The app locale")
class AppLocaleTest {
    @Test
    fun `English is the default`() {
        assertEquals(AppLocale.ENGLISH, AppLocale.DEFAULT)
    }

    @Test
    fun `tags are BCP-47 language codes and fit account locale`() {
        AppLocale.entries.forEach { locale ->
            assertEquals(true, locale.tag.length <= ACCOUNT_LOCALE_MAX_LENGTH)
            assertEquals(locale.tag.lowercase(), locale.tag)
        }
    }

    @Test
    fun `a stored tag round-trips`() {
        AppLocale.entries.forEach { locale ->
            assertEquals(locale, AppLocale.fromTag(locale.tag))
        }
    }

    /**
     * A tag this build does not know is not an error.
     *
     * `account.locale` is server-mirrored, so a newer app version can write a language this one
     * cannot render — and the honest answer is the one language `values/` always has.
     */
    @Test
    fun `an unknown tag falls back to English rather than failing`() {
        assertEquals(AppLocale.ENGLISH, AppLocale.fromTag("mr"))
        assertEquals(AppLocale.ENGLISH, AppLocale.fromTag(""))
        assertEquals(AppLocale.ENGLISH, AppLocale.fromTag(null))
    }

    /** §2's `account.locale VARCHAR(8)`. */
    private companion object {
        const val ACCOUNT_LOCALE_MAX_LENGTH = 8
    }
}
