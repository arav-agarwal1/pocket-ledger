package dev.pocketledger.app.ui.customer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.repo.EntryRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

/** Exposes exactly one immutable supersession chain, newest value followed by every prior value. */
@HiltViewModel
class EntryHistoryViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        entryRepository: EntryRepository,
        clock: Clock,
    ) : ViewModel() {
        private val entryId: String = checkNotNull(savedStateHandle[ARG_ENTRY_ID])

        val state: StateFlow<EntryHistoryState> =
            entryRepository
                .observeEditHistory(entryId)
                .map { entries ->
                    EntryHistoryState(
                        loading = false,
                        today = LocalDate.now(clock),
                        entries = entries,
                    )
                }.stateIn(
                    viewModelScope,
                    SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS),
                    EntryHistoryState(),
                )

        companion object {
            const val ARG_ENTRY_ID = "entryId"
            private const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
        }
    }

data class EntryHistoryState(
    val loading: Boolean = true,
    val today: LocalDate = LocalDate.EPOCH,
    val entries: List<EntryEntity> = emptyList(),
)
