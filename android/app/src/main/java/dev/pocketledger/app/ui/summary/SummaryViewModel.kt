package dev.pocketledger.app.ui.summary

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.repo.SummaryRepository
import dev.pocketledger.app.domain.PeriodSummary
import dev.pocketledger.app.domain.SummaryPeriod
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The hisaab tab — `docs/SPEC.md` §7.4's three periods and four figures, all computed locally. */
@HiltViewModel
class SummaryViewModel
    @Inject
    constructor(
        shopRepository: ShopRepository,
        private val summaryRepository: SummaryRepository,
        private val statementSharer: StatementSharer,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        private val selectedPeriod = MutableStateFlow(SummaryPeriod.TODAY)
        val period: StateFlow<SummaryPeriod> = selectedPeriod.asStateFlow()

        /** §8.1's shop summary, behind `summary_send`. */
        private val sharing = SharePresenter()
        val shareState: StateFlow<ShareUiState> = sharing.state

        init {
            viewModelScope.launch { emitViewed(SummaryPeriod.TODAY) }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        val state: StateFlow<SummaryState> =
            combine(shopRepository.observeActiveShopId(), selectedPeriod) { shopId, period -> shopId to period }
                .flatMapLatest { (shopId, period) ->
                    if (shopId == null) {
                        flowOf(SummaryState(loading = false))
                    } else {
                        summaryRepository.observeSummary(shopId, period).map { summary ->
                            SummaryState(loading = false, period = period, summary = summary)
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), SummaryState())

        fun onPeriodChange(period: SummaryPeriod) {
            selectedPeriod.value = period
            viewModelScope.launch { emitViewed(period) }
        }

        /**
         * P10's `summary_send` — §8.1's *"shop summary: period totals plus a per-customer outstanding
         * list"*, for whichever period the merchant is looking at.
         *
         * Drawn and shown; the share and its `statement_shared` event happen on the preview screen
         *.
         */
        fun sendSummary() {
            viewModelScope.launch {
                sharing.prepare(SharedCacheDirectory.STATEMENTS) {
                    statementSharer.prepareShopStatement(selectedPeriod.value)
                }
            }
        }

        fun previewOpened() = sharing.previewOpened()

        fun dismissShareNotice() = sharing.dismiss()

        private suspend fun emitViewed(period: SummaryPeriod) {
            events.emit("summary_viewed", mapOf("period" to period.name.lowercase()))
        }

        private companion object {
            const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
        }
    }

data class SummaryState(
    val loading: Boolean = true,
    val period: SummaryPeriod = SummaryPeriod.TODAY,
    val summary: PeriodSummary = PeriodSummary.EMPTY,
)
