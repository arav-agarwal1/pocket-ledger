package dev.pocketledger.app.ui.customer

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.CustomerRepository
import dev.pocketledger.app.data.repo.DuplicateMatch
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.FeatureFlagKeys
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.repo.emitBestEffort
import dev.pocketledger.app.domain.CUSTOMER_NAME_MAX_LENGTH
import dev.pocketledger.app.domain.MAX_AMOUNT_PAISE
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.cleanName
import dev.pocketledger.app.domain.isCustomerNameValid
import dev.pocketledger.app.domain.toE164
import dev.pocketledger.app.domain.toNationalDigits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * `customer_new_title` and `customer_edit_title` — one form, two modes.
 *
 * **The opening balance appears on create only.** §7.5 allows at most one per customer, and
 * `customer_opening_balance_help` frames it as what a merchant carries over from his paper book —
 * a thing that is true once, when the customer first goes into the app. Offering it on the edit
 * form would mean handling the already-has-one case with no string to explain the refusal, and
 * D9's actual purpose is served entirely by the create path.
 */
@HiltViewModel
class CustomerFormViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val customerRepository: CustomerRepository,
        private val shopRepository: ShopRepository,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
        featureFlags: FeatureFlagRepository,
    ) : ViewModel() {
        private val customerId: String? = savedStateHandle[ARG_CUSTOMER_ID]

        /**
         * §7.8's escape hatch — §12's `duplicate_customer_check_enabled`.
         *
         * This check stands between a merchant and saving a customer, which is the app's core
         * action. If the matching turns out to be wrong for some name shape nobody anticipated, an
         * operator takes it out of the path the same day rather than waiting on a release.
         */
        private val duplicateCheckEnabled =
            featureFlags.isEnabled(
                FeatureFlagKeys.DUPLICATE_CUSTOMER_CHECK_ENABLED,
                default = FeatureFlagKeys.DUPLICATE_CUSTOMER_CHECK_ENABLED_DEFAULT,
            )

        private val formState = MutableStateFlow(CustomerFormState(isEdit = customerId != null))
        val state: StateFlow<CustomerFormState> = formState.asStateFlow()
        private val saveInFlight = AtomicBoolean(false)

        /** The validated form behind §7.8's dialog, waiting on "save anyway". See [ValidatedCustomer]. */
        private var pending: ValidatedCustomer? = null

        /** The injected clock's date, read once so the picker's bound and the validation agree. */
        val today: LocalDate = LocalDate.now(clock)

        init {
            if (customerId != null) {
                viewModelScope.launch {
                    val existing = customerRepository.observeCustomer(customerId).first() ?: return@launch
                    formState.update {
                        it.copy(
                            name = existing.name,
                            phoneNational = toNationalDigits(existing.phoneE164),
                        )
                    }
                }
            }
        }

        fun onNameChange(value: String) = formState.update { it.copy(name = value.take(CUSTOMER_NAME_MAX_LENGTH), error = null) }

        /**
         * Digits only, and no more than a national number has.
         *
         * The filter was already here; the cap is new. Without it a paste puts an unbounded string
         * in state that `toE164` then rejects with `add_phone_error_invalid` — a correct refusal
         * arrived at the long way round, after the merchant has watched a field fill with something
         * that could never have been a number.
         */
        fun onPhoneChange(value: String) =
            formState.update {
                it.copy(phoneNational = value.filter(Char::isDigit).take(NATIONAL_DIGITS), error = null)
            }

        /**
         * The opening balance, which is the one amount field in the app with no keypad in front of
         * it — D9 puts it on a form the merchant fills once, not on P6's entry screen.
         *
         * Capped by length here and by value in [validateEntry]'s ceiling at save. Both are needed:
         * this stops the field itself from holding a paste of arbitrary size, and that stops a
         * fifteen-digit figure which is short enough to type from reaching the ledger.
         */
        fun onOpeningBalanceChange(value: String) =
            formState.update { it.copy(openingBalance = value.take(AMOUNT_INPUT_MAX_LENGTH), error = null) }

        fun onOpeningDateChange(value: LocalDate) = formState.update { it.copy(openingDate = value) }

        /**
         * Validates, writes, and reports where to go next.
         *
         * Every check here is client-side. §3.1's envelope has no field slot — phase 1 put the failing
         * field in `message` and `message` is never shown to a merchant — so field-level errors have
         * to be produced on the device or they cannot be produced at all.
         */
        fun save(onSaved: (String) -> Unit) {
            val current = formState.value

            if (!isCustomerNameValid(current.name)) {
                formState.update { it.copy(error = R.string.customer_error_name_empty) }
                return
            }
            // Trimmed here rather than as he types, so the space between two words he is still
            // typing survives. What reaches the ledger is the name without its edges.
            val name = cleanName(current.name)

            val phoneE164 =
                if (current.phoneNational.isBlank()) {
                    null
                } else {
                    toE164(current.phoneNational) ?: run {
                        formState.update { it.copy(error = R.string.add_phone_error_invalid) }
                        return
                    }
                }

            val openingPaise =
                if (current.openingBalance.isBlank()) {
                    null
                } else {
                    // `MAX_AMOUNT_PAISE` as well as `> 0`: this field has no keypad constraining
                    // what can arrive in it, so it is the one place a merchant can put an amount
                    // large enough to overflow the balance it feeds.
                    Money
                        .parseToPaise(current.openingBalance)
                        ?.takeIf { it > 0 && it <= MAX_AMOUNT_PAISE } ?: run {
                        formState.update { it.copy(error = R.string.error_amount_invalid) }
                        return
                    }
                }

            // D8: backdating is allowed, future-dating is not. The opening balance is a backdate by
            // definition, so only the future half of §7.5 can be violated here.
            val openingDate = current.openingDate ?: LocalDate.now(clock)
            if (openingPaise != null && openingDate.isAfter(LocalDate.now(clock))) {
                formState.update { it.copy(error = R.string.entry_error_future_date) }
                return
            }

            // **The guard `EntryFormViewModel` has and this one did not.** Creating a customer is
            // an insert with a fresh UUID, so two taps on a slow phone were two customers with the
            // same name — and D4 is that duplicates destroy trust faster than any other defect.
            // `compareAndSet` rather than a flag in state: the second tap arrives before the first
            // recomposition has been through, and reading `isSaving` off the state would race it.
            if (!saveInFlight.compareAndSet(false, true)) return
            formState.update { it.copy(isSaving = true) }

            viewModelScope.launch {
                try {
                    val shopId =
                        if (customerId != null) {
                            customerRepository.observeCustomer(customerId).first()?.shopId
                        } else {
                            shopRepository.observeActiveShopId().first()
                        }
                    if (shopId == null) {
                        // No shop means bootstrap has not completed on this device. There is
                        // nothing to attach a customer to and no string for it, so the form
                        // declines rather than writing an orphan.
                        formState.update { it.copy(error = R.string.error_generic) }
                        return@launch
                    }

                    // §7.8, before the write and never as part of it. A match parks the form on a
                    // dialog and returns; the merchant either overrules it (name only), opens who
                    // he already has, or cancels. `isSaving` is cleared in `finally` either way, so
                    // the CTA comes back live under the dialog rather than staying dead behind it.
                    val validated = ValidatedCustomer(shopId, name, phoneE164, openingPaise, openingDate)
                    if (duplicateCheckEnabled) {
                        val duplicate =
                            customerRepository.findDuplicate(
                                shopId = shopId,
                                name = name,
                                phoneE164 = phoneE164,
                                excludeCustomerId = customerId,
                            )
                        if (duplicate != null) {
                            // Held rather than re-derived from the form when he taps "save
                            // anyway": every check above ran once, on these values, and parsing
                            // the fields a second time is how the overruled path quietly stops
                            // agreeing with the one it overruled.
                            pending = validated
                            formState.update { it.copy(duplicate = duplicate) }
                            return@launch
                        }
                    }

                    commit(validated, onSaved)
                } finally {
                    saveInFlight.set(false)
                    formState.update { it.copy(isSaving = false) }
                }
            }
        }

        /**
         * "Save anyway" on §7.8's name warning.
         *
         * Reachable only from a [DuplicateMatch.Field.NAME] dialog — [CustomerFormState.canOverrule]
         * is what the screen draws the button from, and this re-checks the same condition rather
         * than trusting it. A phone clash has no save path anywhere, and the rule that says so
         * should not be stated only in the layer that draws buttons.
         */
        fun saveAnyway(onSaved: (String) -> Unit) {
            val duplicate = formState.value.duplicate ?: return
            if (duplicate.field != DuplicateMatch.Field.NAME) return
            val validated = pending ?: return
            if (!saveInFlight.compareAndSet(false, true)) return
            pending = null
            formState.update { it.copy(duplicate = null, isSaving = true) }

            viewModelScope.launch {
                try {
                    emitDuplicateOutcome(duplicate, "saved")
                    commit(validated, onSaved)
                } finally {
                    saveInFlight.set(false)
                    formState.update { it.copy(isSaving = false) }
                }
            }
        }

        /** "Open existing" — the option that actually helps a merchant who had forgotten. */
        fun openDuplicate(onOpen: (String) -> Unit) {
            val duplicate = formState.value.duplicate ?: return
            pending = null
            formState.update { it.copy(duplicate = null) }
            viewModelScope.launch { emitDuplicateOutcome(duplicate, "opened") }
            onOpen(duplicate.customerId)
        }

        fun dismissDuplicate() {
            val duplicate = formState.value.duplicate ?: return
            pending = null
            formState.update { it.copy(duplicate = null) }
            viewModelScope.launch { emitDuplicateOutcome(duplicate, "cancelled") }
        }

        /**
         * §10's `customer_duplicate_warned`, emitted on the **outcome** rather than on the warning.
         *
         * A count of dialogs shown says only that merchants reuse names. What is worth knowing is
         * what they did next, because that is what says whether the check is catching real
         * duplicates or getting in the way — and "saved anyway" running high on `name` is the
         * signal that the matching is too wide.
         */
        private suspend fun emitDuplicateOutcome(
            duplicate: DuplicateMatch,
            outcome: String,
        ) = events.emitBestEffort(
            "customer_duplicate_warned",
            mapOf("field" to duplicate.field.wire, "outcome" to outcome),
        )

        /** The write itself, shared by the clean path and by "save anyway". */
        private suspend fun commit(
            validated: ValidatedCustomer,
            onSaved: (String) -> Unit,
        ) {
            if (customerId != null) {
                customerRepository.update(customerId, validated.name, validated.phoneE164)
                onSaved(customerId)
            } else {
                val newId =
                    customerRepository.create(
                        shopId = validated.shopId,
                        name = validated.name,
                        phoneE164 = validated.phoneE164,
                        openingBalancePaise = validated.openingPaise,
                        openingBalanceDate = validated.openingDate,
                    )
                onSaved(newId)
            }
        }

        /**
         * A form that has passed every check in [save], held while §7.8's dialog is on screen.
         *
         * Not in [CustomerFormState]: this is not something the screen draws, and putting parsed
         * paise and an E.164 string in UI state invites a later reading that renders one of them.
         */
        private data class ValidatedCustomer(
            val shopId: String,
            val name: String,
            val phoneE164: String?,
            val openingPaise: Long?,
            val openingDate: LocalDate,
        )

        companion object {
            const val ARG_CUSTOMER_ID = "customerId"

            /** §5 is India-only in v1, so a national number is ten digits and never more. */
            private const val NATIONAL_DIGITS = 10

            /**
             * Long enough for `999999999.99` and the grouping separators a paste can carry, short
             * enough that the field is never holding a document.
             */
            private const val AMOUNT_INPUT_MAX_LENGTH = 20
        }
    }

data class CustomerFormState(
    val isEdit: Boolean = false,
    val name: String = "",
    val phoneNational: String = "",
    val openingBalance: String = "",
    val openingDate: LocalDate? = null,
    /** True from the accepted tap until the one local write has completed. */
    val isSaving: Boolean = false,
    /** §7.8's match, or null. Non-null is the dialog being on screen. */
    val duplicate: DuplicateMatch? = null,
    @param:StringRes val error: Int? = null,
) {
    /**
     * Whether §7.8 lets this one be overruled.
     *
     * A name can be; a number cannot. The screen draws "save anyway" from this, and
     * [CustomerFormViewModel.saveAnyway] checks the same thing again — a rule this load-bearing
     * should not live only in the layer that draws buttons.
     */
    val canOverrule: Boolean get() = duplicate?.field == DuplicateMatch.Field.NAME
}
