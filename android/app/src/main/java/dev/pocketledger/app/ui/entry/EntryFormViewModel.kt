package dev.pocketledger.app.ui.entry

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.R
import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.repo.EntryRepository
import dev.pocketledger.app.domain.AmountEntry
import dev.pocketledger.app.domain.EntryProblem
import dev.pocketledger.app.domain.KeypadKey
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.NOTE_MAX_LENGTH
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.NoteSource
import dev.pocketledger.app.domain.validateEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * `entry_new_title` and `entry_edit_title`.
 *
 * Saving an edit is not an update — §7.1 supersedes the old row and writes a new one — but the form
 * is the same form, because from the merchant's side both are "what this entry says".
 */
@HiltViewModel
class EntryFormViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val entryRepository: EntryRepository,
        private val entryDao: EntryDao,
        private val customerDao: CustomerDao,
        private val clock: Clock,
    ) : ViewModel() {
        private val customerId: String? = savedStateHandle[ARG_CUSTOMER_ID]
        private val entryId: String? = savedStateHandle[ARG_ENTRY_ID]

        val today: LocalDate = LocalDate.now(clock)

        private val formState = MutableStateFlow(EntryFormState(isEdit = entryId != null, entryDate = today))
        val state: StateFlow<EntryFormState> = formState.asStateFlow()
        private val saveInFlight = AtomicBoolean(false)

        init {
            // P6 puts the customer's name at the top of the entry screen: the merchant taps a name,
            // then an amount, and the screen has to keep saying whose khata he is writing in.
            viewModelScope.launch {
                val id = customerId ?: entryId?.let { entryDao.find(it)?.customerId }
                val name = id?.let { customerDao.find(it)?.name }.orEmpty()
                formState.update { it.copy(customerName = name) }
            }

            if (entryId != null) {
                viewModelScope.launch {
                    val existing = entryDao.find(entryId) ?: return@launch
                    formState.update {
                        it.copy(
                            direction = existing.direction,
                            // Shown in rupees, held as paise. The merchant edits what he sees.
                            amount = Money.rupeesInput(existing.amountPaise),
                            entryDate = existing.entryDate,
                            note = existing.note.orEmpty(),
                            // Carried forward, or editing an entry would rewrite how its note got
                            // there. §7.1 makes a save a supersede — a whole new row — so the form
                            // supplies every column, and a form that started this flag at false
                            // wrote `typed` over a `voice` note whenever the merchant changed the
                            // amount and never touched the words. `onNoteChange` still clears it,
                            // which is the case the flag is actually for.
                            noteWasSpoken = existing.noteSource == NoteSource.VOICE,
                        )
                    }
                }
            }
        }

        fun onDirectionChange(direction: Direction) = formState.update { it.copy(direction = direction, error = null) }

        /**
         * One press on P6's keypad. Every rule about what a press does lives in [AmountEntry], which
         * needs no device to test; this only holds the result.
         */
        fun onKey(key: KeypadKey) = formState.update { it.copy(amount = AmountEntry.press(it.amount, key), error = null) }

        /** D10's voice note. The recogniser returns text; the merchant can still edit it afterwards. */
        fun onNoteSpoken(spoken: String) = formState.update { it.copy(note = spoken.take(NOTE_MAX_LENGTH), noteWasSpoken = true) }

        fun onDateChange(value: LocalDate) = formState.update { it.copy(entryDate = value, error = null) }

        fun onNoteChange(value: String) = formState.update { it.copy(note = value, noteWasSpoken = false) }

        /**
         * §7.5's validation, then the write.
         *
         * `today` comes from the injected clock and is passed into [validateEntry] rather than read
         * inside it. §19 tests this path with a wrong device clock: a merchant whose phone is a day
         * fast must still be able to record today's sale, which is the single thing the app exists to
         * do.
         */
        fun save(onSaved: () -> Unit) {
            val current = formState.value

            val problem = validateEntry(current.amount, current.entryDate, today)
            if (problem != null) {
                formState.update { it.copy(error = problem.messageRes()) }
                return
            }
            val paise = Money.parseToPaise(current.amount) ?: return
            if (!saveInFlight.compareAndSet(false, true)) return
            formState.update { it.copy(isSaving = true, error = null) }

            viewModelScope.launch {
                try {
                    val savedId =
                        if (entryId != null) {
                            entryRepository.edit(
                                entryId = entryId,
                                direction = current.direction,
                                amountPaise = paise,
                                entryDate = current.entryDate,
                                note = current.note,
                                noteSource = current.noteSource(),
                            )
                        } else {
                            entryRepository.create(
                                customerId = customerId ?: return@launch,
                                direction = current.direction,
                                amountPaise = paise,
                                entryDate = current.entryDate,
                                note = current.note,
                                noteSource = current.noteSource(),
                            )
                        }
                    if (savedId != null) onSaved()
                } finally {
                    saveInFlight.set(false)
                    formState.update { it.copy(isSaving = false) }
                }
            }
        }

        /**
         * §10's `entry_created` logs `note_source`, and D10 is why the note exists.
         *
         * A note that does not exist has no source at all rather than a defaulted one. A note the
         * recogniser produced is `VOICE` until the merchant edits it, at which point it is his
         * typing and the flag is cleared — the field records how the text on screen got there, and
         * a corrected transcription got there by hand.
         */
        private fun EntryFormState.noteSource(): NoteSource? =
            when {
                note.isBlank() -> null
                noteWasSpoken -> NoteSource.VOICE
                else -> NoteSource.TYPED
            }

        @StringRes
        private fun EntryProblem.messageRes(): Int =
            when (this) {
                EntryProblem.AmountMissing -> R.string.entry_error_zero
                // Two reasons, one string. `error_amount_invalid` — *"Enter a valid amount"* — is
                // already the right thing to say about ₹200 crore of udhaar, and a second string
                // would be copy for a case the keypad cannot reach.
                EntryProblem.AmountUnparseable, EntryProblem.AmountTooLarge -> R.string.error_amount_invalid
                EntryProblem.FutureDate -> R.string.entry_error_future_date
            }

        companion object {
            const val ARG_CUSTOMER_ID = "customerId"
            const val ARG_ENTRY_ID = "entryId"
        }
    }

data class EntryFormState(
    val isEdit: Boolean = false,
    /** Whose khata this entry is going into. Data, not copy — it is the customer's own name. */
    val customerName: String = "",
    val direction: Direction = Direction.GIVEN,
    /** What the keypad has produced so far: plain digits and at most one separator. */
    val amount: String = "",
    val entryDate: LocalDate = LocalDate.EPOCH,
    val note: String = "",
    val noteWasSpoken: Boolean = false,
    /** True from the accepted tap until the one local mutation has completed. */
    val isSaving: Boolean = false,
    @param:StringRes val error: Int? = null,
)
