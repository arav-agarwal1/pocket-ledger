package dev.pocketledger.app.ui.onboarding

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.repo.OnboardingRepository
import dev.pocketledger.app.data.repo.ProfileRepository
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.domain.AppLocale
import dev.pocketledger.app.platform.locale.LocaleApplier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * P1 and P2 — the language choice, and the shop name that ends onboarding.
 *
 * One view model for both screens because they are one step from the merchant's side: he opens the
 * app, picks a language if English is not his, names his shop, and is in his khata. §6.1 counts
 * every screen before the first entry as a place people are lost.
 */
@HiltViewModel
class OnboardingViewModel
    @Inject
    constructor(
        private val profileRepository: ProfileRepository,
        private val onboardingRepository: OnboardingRepository,
        private val shopRepository: ShopRepository,
        private val localeApplier: LocaleApplier,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        val locale: StateFlow<AppLocale> =
            profileRepository
                .observeLocale()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), AppLocale.DEFAULT)

        private val formState = MutableStateFlow(ShopSetupState())
        val shopSetup: StateFlow<ShopSetupState> = formState.asStateFlow()

        /**
         * Invariant 9: the merchant's choice, applied and persisted. Never the device's language.
         *
         * The apply and the persist are separate on purpose. [LocaleApplier] changes what the
         * resource loader resolves and survives a restart on its own; [ProfileRepository] is what
         * puts the choice in `account.locale` so it reaches the server and comes back on the next
         * phone. Neither substitutes for the other.
         */
        fun toggleLocale() {
            val next = if (locale.value == AppLocale.ENGLISH) AppLocale.HINDI else AppLocale.ENGLISH
            selectLocale(next)
        }

        fun selectLocale(next: AppLocale) {
            localeApplier.apply(next)
            viewModelScope.launch { profileRepository.setLocale(next) }
        }

        fun screenViewed(index: Int) {
            viewModelScope.launch {
                events.emit("onboarding_screen_view", mapOf("index" to index))
            }
        }

        fun onShopNameChange(value: String) = formState.update { it.copy(name = value, error = null) }

        fun onCityChange(value: String) = formState.update { it.copy(city = value) }

        /**
         * P2's `shop_setup_cta`.
         *
         * §4.2 already created the shop, with `name = ''` — so this is a
         * rename, not a create, and it goes through [ShopRepository] which enqueues `upsert_shop`.
         * The empty name is what "not yet named" means everywhere in the app, and
         * `shop_setup_error_empty` is what stops it staying that way.
         */
        fun saveShop(onDone: () -> Unit) {
            val current = formState.value
            if (current.name.isBlank()) {
                formState.update { it.copy(error = R.string.shop_setup_error_empty) }
                return
            }
            if (current.saving) return
            formState.update { it.copy(saving = true) }
            viewModelScope.launch {
                val shopId = shopRepository.activeShopId()
                if (shopId == null) {
                    // No shop on the device means the cold start has not finished minting one.
                    // Nothing to write into, and nothing invented — the merchant taps again.
                    formState.update { it.copy(saving = false, error = R.string.error_server) }
                    return@launch
                }
                shopRepository.rename(shopId = shopId, name = current.name, city = current.city)
                onboardingRepository.markComplete()
                formState.update { it.copy(saving = false) }
                onDone()
            }
        }

        private companion object {
            const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
        }
    }

data class ShopSetupState(
    val name: String = "",
    val city: String = "",
    val saving: Boolean = false,
    @param:StringRes val error: Int? = null,
)
