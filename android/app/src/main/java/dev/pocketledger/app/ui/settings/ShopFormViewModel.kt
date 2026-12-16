package dev.pocketledger.app.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.ShopRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** P11's shop form — a rename when it opens on a shop, a create when it does not. */
@HiltViewModel
class ShopFormViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val shopRepository: ShopRepository,
    ) : ViewModel() {
        /**
         * The route argument, which is either a shop id or the literal [ACTIVE].
         *
         * Settings edits "the shop the merchant is looking at" and does not otherwise hold its id,
         * so the route says `active` and this resolves it. A real id arrives from a shop list, which
         * is where a second shop becomes reachable.
         */
        private val routeArgument: String? = savedStateHandle[ARG_SHOP_ID]

        private var shopId: String? = null

        private val formState = MutableStateFlow(ShopFormState(isEdit = routeArgument != null))
        val state: StateFlow<ShopFormState> = formState.asStateFlow()

        init {
            if (routeArgument != null) {
                viewModelScope.launch {
                    val resolved =
                        if (routeArgument == ACTIVE) shopRepository.activeShopId() else routeArgument
                    shopId = resolved
                    val existing = resolved?.let { shopRepository.find(it) } ?: return@launch
                    formState.update { it.copy(name = existing.name, city = existing.city.orEmpty()) }
                }
            }
        }

        fun onNameChange(value: String) = formState.update { it.copy(name = value, error = null) }

        fun onCityChange(value: String) = formState.update { it.copy(city = value) }

        /**
         * `shop_setup_error_empty` guards both paths.
         *
         * The design makes an empty shop name the app's marker for *"not yet
         * named"*, so allowing one here would put a shop back into the state onboarding exists to
         * leave — and it is a shop name that goes on the statements P2 promises.
         */
        fun save(onDone: () -> Unit) {
            val current = formState.value
            if (current.name.isBlank()) {
                formState.update { it.copy(error = R.string.shop_setup_error_empty) }
                return
            }
            if (current.saving) return
            formState.update { it.copy(saving = true) }
            viewModelScope.launch {
                val existingId = shopId
                if (existingId != null) {
                    shopRepository.rename(shopId = existingId, name = current.name, city = current.city)
                } else {
                    // A merchant who has just named his second shop is looking at it.
                    shopRepository.createShop(name = current.name, city = current.city)?.let { newId ->
                        shopRepository.setActiveShop(newId)
                    }
                }
                formState.update { it.copy(saving = false) }
                onDone()
            }
        }

        companion object {
            const val ARG_SHOP_ID = "shopId"

            /** The settings row edits whichever shop is active; the route says so in one word. */
            const val ACTIVE = "active"
        }
    }

data class ShopFormState(
    val isEdit: Boolean = false,
    val name: String = "",
    val city: String = "",
    val saving: Boolean = false,
    @param:StringRes val error: Int? = null,
)
