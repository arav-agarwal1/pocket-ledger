package dev.pocketledger.app.ui.settings

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.AccountRepository
import dev.pocketledger.app.data.repo.AnalyticsConsent
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.FeatureFlagKeys
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.repo.ProfileRepository
import dev.pocketledger.app.data.repo.RemoteSettingsRepository
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.repo.emitBestEffort
import dev.pocketledger.app.domain.AppLocale
import dev.pocketledger.app.domain.cleanName
import dev.pocketledger.app.platform.locale.LocaleApplier
import dev.pocketledger.app.ui.photos.OwnerPhotoSource
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * P15's state, all of it off the local mirror.
 *
 * Nothing here asks the server anything, which is invariant 1 applied to a settings screen: a
 * merchant with no signal still sees his shop name, his language and whether his khata is secured.
 *
 * **`phone_verified_at` and not `phone_e164` is what decides the security state.** An unverified
 * number is a string on a row; I8, §4.3's `requires_otp` and §13's nudge rule all turn on the
 * verification, not the digits.
 */
@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        accountRepository: AccountRepository,
        shopRepository: ShopRepository,
        private val profileRepository: ProfileRepository,
        private val localeApplier: LocaleApplier,
        private val analyticsConsent: AnalyticsConsent,
        private val ownerPhoto: OwnerPhotoSource,
        private val events: EventSink = NoOpEventSink,
        featureFlags: FeatureFlagRepository,
        remoteSettings: RemoteSettingsRepository,
    ) : ViewModel() {
        /**
         * §12: an instant local read against the map the cold start already loaded.
         *
         * Not a suspend call, not a network call, and nothing on this screen waits for it. Invariant
         * 7 is why: a merchant whose `/config` timed out must still get his settings, and a flag
         * that could block a screen would be a way to lock him out of his own ledger.
         */
        private val closureEnabled =
            featureFlags.isEnabled(
                FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
            )

        /**
         * §12a: which languages the operator currently offers, filtered to what this build has
         * resources for. Read once, the same instant local read the flags get.
         */
        private val locales = remoteSettings.current().enabledLocales()

        val state: StateFlow<SettingsState> =
            combine(
                accountRepository.observeAccount(),
                shopRepository.observeActiveShop(),
                analyticsConsent.observeEnabled(),
                // §9's `owner` slot. The header of this screen draws the same circle the khata
                // header does, because tapping his face to get here and then losing it reads as
                // having left his own settings.
                ownerPhoto.observe(),
            ) { account, shop, analyticsEnabled, photo ->
                SettingsState(
                    hasVerifiedNumber = account?.phoneVerifiedAt != null,
                    phoneE164 = account?.phoneE164,
                    ownerName = account?.ownerName,
                    ownerPhoto = photo,
                    shopName = shop?.name.orEmpty(),
                    referralCode = account?.referralCode,
                    locale = AppLocale.fromTag(account?.locale),
                    analyticsEnabled = analyticsEnabled,
                    closureEnabled = closureEnabled,
                    availableLocales = locales,
                )
            }.stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
                SettingsState(closureEnabled = closureEnabled, availableLocales = locales),
            )

        /**
         * Invariant 9's choice.
         *
         * The row advances through §12a's offered languages rather than flipping between a
         * hardcoded two. With `enabled_locales` at its default that is still one tap between
         * English and Hindi, which is what a merchant sees; what changed is that the *set* is the
         * operator's to shrink or grow, so withdrawing Hindi is a config change and not a release.
         *
         * A single offered language leaves the row inert rather than absent: [SettingsState] hides
         * it, and this returning early is the same decision defended twice, because a toggle that
         * cycles a list of one is a control that lies about having an effect.
         *
         * The apply is immediate and the persist rides the outbox — a merchant with no signal
         * still gets the language he picked, and the server hears about it when there is a network.
         */
        fun toggleLocale() {
            val offered = state.value.availableLocales
            if (offered.size < 2) return
            val next = offered[(offered.indexOf(state.value.locale) + 1) % offered.size]
            localeApplier.apply(next)
            viewModelScope.launch { profileRepository.setLocale(next) }
        }

        /**
         * P11's `settings_owner_name`, trimmed and capped on the way through.
         *
         * §2 sizes `account.owner_name` at 120 and the dialog stops the keyboard there, but a
         * trailing space is easy to leave and this name goes on §8.1's statement PDF. `cleanName`
         * is the same treatment a customer's name gets, for the same reason.
         */
        fun setOwnerName(name: String) {
            viewModelScope.launch { profileRepository.setOwnerName(cleanName(name)) }
        }

        /**
         * §10's consent toggle, and the one event that can only ever be recorded in one direction.
         *
         * Opting **out** deletes every queued event in the same transaction as the preference write
         * (§10), and every insertion after it is refused — so an `analytics_consent_changed` for
         * `enabled=false` would be written and immediately destroyed, or refused outright. That is
         * not a gap to work around: a merchant who has just told the app to stop collecting is
         * owed exactly that, and an event recording his refusal would be the one thing he asked
         * not to happen.
         *
         * Opting back in is recordable and is recorded. Emitted after the write so it lands under
         * the consent it describes.
         */
        fun setAnalyticsEnabled(enabled: Boolean) {
            viewModelScope.launch {
                analyticsConsent.setEnabled(enabled)
                if (enabled) {
                    events.emitBestEffort("analytics_consent_changed", mapOf("enabled" to true))
                }
            }
        }

        private companion object {
            const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
        }
    }

data class SettingsState(
    val hasVerifiedNumber: Boolean = false,
    val phoneE164: String? = null,
    val ownerName: String? = null,
    /** §9's `owner` slot, decoded. Null until he uploads one — see [OwnerPhotoSource]. */
    val ownerPhoto: ImageBitmap? = null,
    val shopName: String = "",
    /** §11's `refer_your_code`. Rendered on a dimmed row until phase 8 builds the referral screen. */
    val referralCode: String? = null,
    val locale: AppLocale = AppLocale.DEFAULT,
    /**
     * §12a's `enabled_locales`, already filtered to what this build ships resources for.
     *
     * The language row is hidden when this holds fewer than two: an operator who has withdrawn
     * every language but one has left nothing to choose between, and a row that names the only
     * language available reads as a control rather than as a label.
     */
    val availableLocales: List<AppLocale> = AppLocale.entries.toList(),
    val analyticsEnabled: Boolean = true,
    /**
     * §12's `account_closure_enabled`. False means the row is **absent**, not dimmed.
     *
     * Every other unavailable row in this screen is dimmed and left in place, deliberately — P7
     * dims settled customers rather than hiding them, and the layout stays the shipping layout for
     * `en-XA`. This one is the exception, and the reason is that it is not "unavailable": an
     * operator turning the flag off is withdrawing the feature, and a greyed-out row would still
     * be telling a merchant that closing his khata is a thing this app offers.
     */
    val closureEnabled: Boolean = true,
)
