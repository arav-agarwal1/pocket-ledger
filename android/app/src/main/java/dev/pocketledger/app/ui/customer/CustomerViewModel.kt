package dev.pocketledger.app.ui.customer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.CustomerRepository
import dev.pocketledger.app.data.repo.EntryRepository
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.platform.share.SharedCacheDirectory
import dev.pocketledger.app.platform.share.StatementSharer
import dev.pocketledger.app.ui.share.SharePresenter
import dev.pocketledger.app.ui.share.ShareUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

/** One customer's khata: his balance, his repayment habit, and every entry against him. */
@HiltViewModel
class CustomerViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val customerRepository: CustomerRepository,
        private val entryRepository: EntryRepository,
        private val statementSharer: StatementSharer,
        private val clock: Clock,
    ) : ViewModel() {
        private val customerId: String = checkNotNull(savedStateHandle[ARG_CUSTOMER_ID])

        // Product Spec §10: deleted rows stay visible by default. The merchant may hide the trail,
        // but deletion never makes a row disappear as the immediate result of the action.
        private val showRemoved = MutableStateFlow(true)
        val removedShown: StateFlow<Boolean> = showRemoved.asStateFlow()

        /** §8.1's PDF and §8.2's intent, behind `customer_send_statement`. */
        private val sharing = SharePresenter()
        val shareState: StateFlow<ShareUiState> = sharing.state

        /** Read once per composition rather than per row, so the whole list dates from one instant. */
        val today: LocalDate = LocalDate.now(clock)

        @OptIn(ExperimentalCoroutinesApi::class)
        val entries: kotlinx.coroutines.flow.Flow<PagingData<dev.pocketledger.app.data.local.entity.EntryEntity>> =
            showRemoved
                .flatMapLatest { includeRemoved ->
                    entryRepository.pageEntries(customerId, includeRemoved)
                }.cachedIn(viewModelScope)

        @OptIn(ExperimentalCoroutinesApi::class)
        val state: StateFlow<CustomerState> =
            showRemoved
                .flatMapLatest { includeRemoved ->
                    combine(
                        customerRepository.observeCustomer(customerId),
                        entryRepository.observeBalance(customerId),
                        entryRepository.observeAverageRepaymentDays(customerId),
                        entryRepository.observeVisibleEntryCount(customerId, includeRemoved),
                    ) { customer, balance, averageDays, entryCount ->
                        CustomerState(
                            loading = false,
                            today = today,
                            customerId = customerId,
                            name = customer?.name.orEmpty(),
                            phoneE164 = customer?.phoneE164,
                            isDeleted = customer?.status == RecordStatus.DELETED,
                            balancePaise = balance,
                            entryCount = entryCount,
                            // §7.3: null means hide the row. It never means zero.
                            averageRepaymentDays = averageDays,
                        )
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), CustomerState())

        fun toggleRemoved() {
            showRemoved.value = !showRemoved.value
        }

        /**
         * P8's `customer_send_statement` — §8.1's statement, drawn and put in front of the merchant.
         *
         * Nothing about it touches the network: P13 puts the rendering on the device, and invariant 1
         * means a merchant with no signal can still hand a customer his hisaab. That is the moment
         * the money comes back, and it is the whole reason statements are in v1.
         *
         * The share itself happens on the preview screen, which
         * is also where `statement_shared` is emitted — the event records a share, and until he taps
         * send on the page he has just read, no share has happened.
         */
        fun sendStatement() {
            viewModelScope.launch {
                sharing.prepare(SharedCacheDirectory.STATEMENTS) {
                    statementSharer.prepareCustomerStatement(customerId)
                }
            }
        }

        fun previewOpened() = sharing.previewOpened()

        fun dismissShareNotice() = sharing.dismiss()

        fun deleteEntry(entryId: String) {
            viewModelScope.launch { entryRepository.delete(entryId) }
        }

        fun reverseEntry(entryId: String) {
            viewModelScope.launch { entryRepository.reverse(entryId) }
        }

        /**
         * P15's sheet, saved. The name and the number are one write because the sheet edits both —
         * §6.4 makes this the *customer's* number, a contact detail on a record and never verified.
         */
        fun updateContact(
            name: String,
            phoneE164: String?,
            source: String,
        ) {
            viewModelScope.launch {
                customerRepository.update(
                    customerId = customerId,
                    name = name,
                    phoneE164 = phoneE164,
                    phoneSource = source,
                )
            }
        }

        fun deleteCustomer(onDone: () -> Unit) {
            viewModelScope.launch {
                customerRepository.delete(customerId)
                onDone()
            }
        }

        companion object {
            const val ARG_CUSTOMER_ID = "customerId"
            private const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
        }
    }

data class CustomerState(
    val loading: Boolean = true,
    /** Read once, so every row on the screen dates from the same instant. */
    val today: LocalDate = LocalDate.EPOCH,
    val customerId: String = "",
    val name: String = "",
    val phoneE164: String? = null,
    val isDeleted: Boolean = false,
    val balancePaise: Long = 0,
    val entryCount: Int = 0,
    val averageRepaymentDays: Int? = null,
)
