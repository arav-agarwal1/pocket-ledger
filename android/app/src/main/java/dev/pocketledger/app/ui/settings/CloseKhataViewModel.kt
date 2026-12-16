package dev.pocketledger.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.identity.AccountCloser
import dev.pocketledger.app.data.identity.ClosureOutcome
import dev.pocketledger.app.data.identity.ClosureReason
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.ExportFormat
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.platform.share.ExportSharer
import dev.pocketledger.app.ui.share.SharePresenter
import dev.pocketledger.app.ui.share.ShareUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** §15's closure request, with §15.1's export offered first. */
@HiltViewModel
class CloseKhataViewModel
    @Inject
    constructor(
        private val accountCloser: AccountCloser,
        private val exportSharer: ExportSharer,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(CloseKhataState())
        val state: StateFlow<CloseKhataState> = mutableState.asStateFlow()

        private val sharing = SharePresenter()
        val shareState: StateFlow<ShareUiState> = sharing.state

        /**
         * §15.1, and §8.3's bundle — generated on the device, so it works with no signal.
         *
         * **Deliberately the JSON**, now that the export has three formats. This is the copy a
         * merchant is left holding when he closes his khata, and §8.3 pins the JSON as the complete
         * record: it carries `format_version`, every field, and the `superseded` and `deleted` rows
         * a rendered page summarises. §11.2's *"right to a copy"* is met by the lossless one. He can
         * take a PDF or a workbook from the backup screen as well, and this offer is not the place
         * to ask a man mid-decision which file format he would like.
         */
        fun exportFirst() {
            viewModelScope.launch {
                sharing.share {
                    exportSharer.shareExport(ExportFormat.JSON).also {
                        events.emit("export_generated", mapOf("format" to "json"))
                    }
                }
            }
        }

        fun selectReason(reason: ClosureReason) {
            // Clears the failure with it: the merchant changing his answer and pressing send again
            // should not be reading the error from the previous attempt while he does it.
            mutableState.value = mutableState.value.copy(reason = reason, failure = null)
        }

        /**
         * Capped here as well as in the field, so a paste cannot exceed §15.2's 500.
         *
         * `take` rather than a guard that returns: refusing the whole change meant a merchant
         * pasting a long complaint watched the box stay empty with nothing to explain it, and §15.2
         * says over-length is a refusal *the server* makes on what the app sends — not a reason for
         * the app to accept nothing at all.
         */
        fun updateNote(note: String) {
            mutableState.value = mutableState.value.copy(note = note.take(NOTE_MAX_LENGTH))
        }

        fun submit() {
            val current = mutableState.value
            val reason = current.reason ?: return
            if (current.working) return
            viewModelScope.launch {
                // The event name is unchanged: §10's catalogue is a shipped contract, and what it
                // records — the merchant asked to close his khata — is what it always recorded.
                events.emit("account_delete_requested")
                mutableState.value = current.copy(working = true, failure = null)
                when (val outcome = accountCloser.requestClosure(reason, current.note)) {
                    ClosureOutcome.SENT ->
                        mutableState.value = CloseKhataState(reason = reason, sent = true)
                    // Nothing local has been touched — the server call is what decides, and it
                    // failed. The merchant's khata is exactly where it was.
                    else ->
                        mutableState.value =
                            current.copy(working = false, failure = outcome)
                }
            }
        }

        fun dismissShareNotice() = sharing.dismiss()

        companion object {
            /** §15.2's `reason_note VARCHAR(500)`. */
            const val NOTE_MAX_LENGTH = 500
        }
    }

data class CloseKhataState(
    /** Null until the merchant picks one, which is what keeps submit disabled. */
    val reason: ClosureReason? = null,
    val note: String = "",
    val working: Boolean = false,
    val sent: Boolean = false,
    val failure: ClosureOutcome? = null,
) {
    val canSubmit: Boolean get() = reason != null && !working
}
