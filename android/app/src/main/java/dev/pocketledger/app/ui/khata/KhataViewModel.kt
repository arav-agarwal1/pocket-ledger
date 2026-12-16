package dev.pocketledger.app.ui.khata

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.repo.CustomerRepository
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.FeatureFlagKeys
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.KhataPreferencesRepository
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.repo.NudgeRepository
import dev.pocketledger.app.data.repo.ProfileRepository
import dev.pocketledger.app.data.repo.RemoteSettingsRepository
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.repo.SummaryRepository
import dev.pocketledger.app.data.repo.emitBestEffort
import dev.pocketledger.app.domain.CustomerSort
import dev.pocketledger.app.domain.NudgeTrigger
import dev.pocketledger.app.domain.Search
import dev.pocketledger.app.domain.ShopTotals
import dev.pocketledger.app.ui.photos.OwnerPhotoSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

/**
 * The khata screen: who owes what, and the two shop totals above it.
 *
 * Everything on it comes from local SQLite (D1, invariant 1). Nothing here can fail because the
 * network is down, because nothing here touches the network.
 */
@HiltViewModel
class KhataViewModel
    @Inject
    constructor(
        private val shopRepository: ShopRepository,
        private val customerRepository: CustomerRepository,
        private val summaryRepository: SummaryRepository,
        private val profileRepository: ProfileRepository,
        private val nudgeRepository: NudgeRepository,
        private val preferences: KhataPreferencesRepository,
        private val ownerPhoto: OwnerPhotoSource,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
        featureFlags: FeatureFlagRepository,
        remoteSettings: RemoteSettingsRepository,
    ) : ViewModel() {
        private val queryInput = MutableStateFlow("")
        private var searchEventJob: Job? = null
        val query: StateFlow<String> = queryInput.asStateFlow()

        /**
         * §7.7's control: whether it exists, and which orderings it offers.
         *
         * Both are instant local reads taken once — §12's flag and §12a's setting, against maps the
         * cold start already loaded. Nothing here suspends, and invariant 7 is why: a merchant
         * whose `/config` timed out gets his khata with P7's ordering, which is the shipped
         * default and a perfectly good list.
         */
        private val sortEnabled =
            featureFlags.isEnabled(
                FeatureFlagKeys.CUSTOMER_SORT_ENABLED,
                default = FeatureFlagKeys.CUSTOMER_SORT_ENABLED_DEFAULT,
            )
        private val sortOptions = remoteSettings.current().customerSortOptions()

        @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
        private val context: StateFlow<KhataContext> =
            combine(
                shopRepository.observeActiveShop(),
                shopRepository.observeShops(),
                // §7.6's 200 ms debounce, applied only while the merchant is typing. Clearing the
                // field is not typing, and making him wait 200 ms to get his full list back would be
                // a delay with nothing behind it.
                queryInput.debounce { typed -> if (typed.isEmpty()) 0L else Search.DEBOUNCE_MILLIS },
                profileRepository.observeOwnerName(),
                // §7.7. Part of the context rather than separate state because the list is a
                // function of it: a sort change has to re-page exactly as a shop switch does.
                preferences.observeCustomerSort(),
            ) { shop, shops, typed, ownerName, sort -> KhataContext(shop, shops, typed, ownerName, sort) }
                .stateIn(
                    viewModelScope,
                    SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
                    KhataContext(null, emptyList(), "", null, CustomerSort.DEFAULT),
                )

        @OptIn(ExperimentalCoroutinesApi::class)
        val customers: kotlinx.coroutines.flow.Flow<PagingData<CustomerBalanceRow>> =
            context
                .flatMapLatest { context ->
                    context.shop?.let { shop ->
                        customerRepository.pageCustomers(shop.id, context.query, resolveSort(context.sort))
                    } ?: flowOf(PagingData.empty())
                }.cachedIn(viewModelScope)

        @OptIn(ExperimentalCoroutinesApi::class)
        val state: StateFlow<KhataState> =
            context
                .flatMapLatest { context ->
                    context.shop?.let { shop ->
                        combine(
                            // Unfiltered, deliberately: the totals are the shop's, not the search
                            // result's. A merchant searching for one name must not watch his
                            // receivable drop to that customer's balance.
                            summaryRepository.observeShopTotals(shop.id),
                            customerRepository.observeCustomerCount(shop.id, ""),
                            customerRepository.observeCustomerCount(shop.id, context.query),
                            customerRepository.observeDeletedCustomerCount(shop.id),
                            // §9's `owner` slot. Account-scoped, so it does not re-resolve on a
                            // shop switch — it is in here rather than in its own state because
                            // P7's circle is part of the header this flow already describes.
                            ownerPhoto.observe(),
                        ) { totals, allCount, visibleCount, deletedCount, photo ->
                            KhataState(
                                loading = false,
                                shopId = shop.id,
                                shopName = shop.name,
                                shops = context.shops,
                                ownerName = context.ownerName,
                                ownerPhoto = photo,
                                totals = totals,
                                isSearching = context.query.isNotBlank(),
                                visibleCustomerCount = visibleCount,
                                hasCustomers = allCount > 0,
                                hasDeletedCustomers = deletedCount > 0,
                                today = LocalDate.now(clock),
                                sort = resolveSort(context.sort),
                                sortOptions = if (sortEnabled) sortOptions else emptyList(),
                            )
                        }
                    } ?: flowOf(KhataState(loading = false))
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), KhataState())

        private val activeNudge = MutableStateFlow<NudgeTrigger?>(null)
        val nudge: StateFlow<NudgeTrigger?> = activeNudge.asStateFlow()
        private val nudgeClaimLock = Mutex()

        fun onQueryChange(value: String) {
            // §7.6 searches `customer.name`, which is `VARCHAR(120)`, so nothing longer than a name
            // can match one — and no phone number comes near it either. Beyond that the query is a
            // `LIKE` argument re-run on every keystroke after the debounce, and there is no reason
            // for it to be unbounded.
            queryInput.value = value.take(SEARCH_QUERY_MAX_LENGTH)
            searchEventJob?.cancel()
            if (value.isBlank()) return
            searchEventJob =
                viewModelScope.launch {
                    delay(Search.DEBOUNCE_MILLIS + EVENT_SETTLE_MILLIS)
                    events.emit("search_used", mapOf("result_count" to state.value.visibleCustomerCount))
                }
        }

        suspend fun refreshNudge() {
            nudgeClaimLock.withLock {
                if (activeNudge.value == null) {
                    activeNudge.value = nudgeRepository.claimNextEligible()
                }
            }
        }

        fun dismissNudge() {
            val trigger = activeNudge.value ?: return
            activeNudge.value = null
            viewModelScope.launch { nudgeRepository.dismissed(trigger) }
        }

        fun acceptNudge() {
            val trigger = activeNudge.value ?: return
            activeNudge.value = null
            viewModelScope.launch { nudgeRepository.accepted(trigger) }
        }

        fun switchShop(shopId: String) {
            viewModelScope.launch {
                shopRepository.setActiveShop(shopId)
                queryInput.value = ""
            }
        }

        /**
         * §7.7's chosen ordering.
         *
         * Persisted, not held in memory: a merchant who set his list to A–Z has said something
         * about how he reads it, and making him say it again after every cold start would be a
         * preference that is not one.
         */
        fun setSort(sort: CustomerSort) {
            if (sort !in sortOptions) return
            viewModelScope.launch {
                preferences.setCustomerSort(sort)
                events.emitBestEffort("customer_sort_changed", mapOf("sort" to sort.key))
            }
        }

        /**
         * What the stored preference actually resolves to right now.
         *
         * A stored ordering survives both a flag being switched off and an operator narrowing
         * `customer_sort_options`, and in either case it must not keep governing the list — the
         * merchant would be left in an ordering the control can no longer describe or reach. It
         * falls back to P7's default, which is the state the screen is in when nobody has chosen,
         * and the preference itself is left on disk so that restoring the option restores his
         * choice with it.
         */
        private fun resolveSort(stored: CustomerSort): CustomerSort =
            if (sortEnabled && stored in sortOptions) stored else CustomerSort.DEFAULT

        private companion object {
            /** §7.6 matches `customer.name`, which §2 sizes at 120. Nothing longer can match one. */
            const val SEARCH_QUERY_MAX_LENGTH = 120

            const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
            const val EVENT_SETTLE_MILLIS = 50L
        }
    }

data class KhataState(
    val loading: Boolean = true,
    val shopId: String? = null,
    val shopName: String = "",
    val shops: List<ShopEntity> = emptyList(),
    /** P7's top-right circle falls back to an initial from here when there is no photo. */
    val ownerName: String? = null,
    /** §9's `owner` slot, decoded. Null until he uploads one — see [OwnerPhotoSource]. */
    val ownerPhoto: ImageBitmap? = null,
    val totals: ShopTotals = ShopTotals.EMPTY,
    /** Drives which empty state shows: `home_empty_*` for a new khata, `home_search_empty_*` for a miss. */
    val isSearching: Boolean = false,
    /** Exact SQL count for the active search, used by the analytics event and empty state. */
    val visibleCustomerCount: Int = 0,
    /** Whether the khata has any customer at all, regardless of the current search. */
    val hasCustomers: Boolean = false,
    /** Dedicated history remains reachable without putting deleted rows back in the active list. */
    val hasDeletedCustomers: Boolean = false,
    /** Read once per emission rather than per row, so the whole list dates from one instant. */
    val today: LocalDate = LocalDate.EPOCH,
    /** §7.7's ordering, already resolved against the flag and the offered options. */
    val sort: CustomerSort = CustomerSort.DEFAULT,
    /**
     * What the sort control offers. **Empty means no control at all** — `customer_sort_enabled` is
     * off, and §12's rule for a withdrawn feature is that it is absent rather than dimmed.
     */
    val sortOptions: List<CustomerSort> = emptyList(),
)

private data class KhataContext(
    val shop: ShopEntity?,
    val shops: List<ShopEntity>,
    val query: String,
    val ownerName: String?,
    val sort: CustomerSort,
)
