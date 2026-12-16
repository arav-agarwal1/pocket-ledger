package dev.pocketledger.app.platform.locale

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import dev.pocketledger.app.domain.AppLocale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies the merchant's chosen language to the resource loader — `docs/SPEC.md` invariant 9.
 *
 * > **English is the default language.** `values/` is English; `values-hi/` and future locales are
 * > opt-in. **No auto-switching on device locale.** Persist the choice locally and to
 * > `account.locale`.
 *
 * `AppCompatDelegate.setApplicationLocales` is the per-app language API: on API 33+ it delegates to
 * the platform's `LocaleManager`, and below that AppCompat stores and re-applies the choice itself.
 * minSdk here is 24, so the backport is doing the work on most of the devices this segment uses.
 * That is the only reason `androidx.appcompat` is a dependency — nothing in the app uses an
 * AppCompat theme or `AppCompatActivity`.
 *
 * **Nothing calls this with the device's locale, ever.** Invariant 9 forbids auto-switching, and an
 * empty locale list — which is what AppCompat means by "follow the system" — is exactly that. So a
 * device that has never been told otherwise is put on English explicitly by [applyStored], rather
 * than left to follow a handset set to Marathi.
 *
 * `values-hi/strings.xml` now makes the resource change visible immediately. Product's
 * a native-speaker review of that copy is still recommended before release, independent of this locale path.
 */
@Singleton
class LocaleApplier
    @Inject
    constructor() {
        /** What the resource loader is currently resolving against, or null if it was never set. */
        fun current(): AppLocale? {
            val applied = AppCompatDelegate.getApplicationLocales()
            if (applied.isEmpty) return null
            val exactTag = applied.get(0)?.toLanguageTag()
            return AppLocale.entries.firstOrNull { it.tag == exactTag }
        }

        fun apply(locale: AppLocale) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(locale.tag))
        }

        /**
         * Puts the app on [stored] if it is not already there.
         *
         * Called once per cold start with `account.locale`, which is what makes the choice survive a
         * restore onto a new handset: the language rides back with the khata like every other
         * mirrored column (invariant 12), and this is what turns that column into what the merchant
         * actually sees.
         */
        fun applyStored(stored: AppLocale) {
            if (current() != stored) apply(stored)
        }
    }
