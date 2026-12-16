package dev.pocketledger.app.ui.pdf

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.di.IoDispatcher
import dev.pocketledger.app.platform.pdf.PdfPages
import dev.pocketledger.app.platform.share.FileProviderShare
import dev.pocketledger.app.platform.share.PendingShares
import dev.pocketledger.app.platform.share.ShareOutcome
import dev.pocketledger.app.platform.share.SharedCacheDirectory
import dev.pocketledger.app.platform.share.SharedCacheFiles
import dev.pocketledger.app.ui.share.SharePresenter
import dev.pocketledger.app.ui.share.ShareUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * The in-app viewer's state.
 *
 * Holds the open document for as long as the screen exists and closes it in [onCleared]. A
 * `PdfRenderer` owns a file descriptor, and leaking one per statement a merchant looks at is how an
 * app runs a handset out of them.
 */
@HiltViewModel
class PdfPreviewViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val files: SharedCacheFiles,
        private val pendingShares: PendingShares,
        private val share: FileProviderShare,
        @param:IoDispatcher private val io: CoroutineDispatcher,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        private val directory =
            SharedCacheDirectory.fromKey(savedStateHandle[ARG_DIRECTORY])
        private val fileName: String = savedStateHandle[ARG_FILE_NAME] ?: ""

        private val _state = MutableStateFlow(PdfPreviewState())
        val state: StateFlow<PdfPreviewState> = _state.asStateFlow()

        private val sharing = SharePresenter()
        val shareState: StateFlow<ShareUiState> = sharing.state

        private var file: File? = null

        init {
            viewModelScope.launch {
                val opened =
                    withContext(io) {
                        val target = directory?.let { files.resolve(it, fileName) }
                        file = target
                        target?.let { PdfPages.open(it) }
                    }
                _state.value =
                    PdfPreviewState(
                        loading = false,
                        pages = opened,
                        // The one failure the merchant can act on, and the honest description of it:
                        // `cacheDir` is emptied on app start, so a preview reached from a restored
                        // back stack is pointing at a file that no longer exists. Regenerating it is
                        // one tap back.
                        unavailable = opened == null,
                    )
            }
        }

        /**
         * §8.2's share, from the page the merchant has just read.
         *
         * The mime type, the message and the event all come from [PendingShares] — whatever produced
         * this file left them there. A preview reached after process death finds nothing and shares
         * the file with no message, which is the right file and one less sentence.
         */
        fun shareFile() {
            val target = file ?: return
            viewModelScope.launch {
                sharing.share {
                    val request = pendingShares.requestFor(target)
                    val outcome =
                        withContext(io) {
                            share.shareFile(
                                file = target,
                                mimeType = request.mimeType,
                                message = request.message,
                                preferWhatsApp = request.preferWhatsApp,
                            )
                        }
                    request.event?.takeIf { outcome != ShareOutcome.NOTHING_HANDLES_IT }?.let { event ->
                        events.emit(
                            event.name,
                            event.properties +
                                mapOf(
                                    "channel" to
                                        if (outcome == ShareOutcome.SHARED) "whatsapp" else "system_chooser",
                                ),
                        )
                    }
                    outcome
                }
            }
        }

        fun dismissShareNotice() = sharing.dismiss()

        override fun onCleared() {
            _state.value.pages?.close()
            super.onCleared()
        }

        companion object {
            /** Must match the route in `LedgerNavHost` — `SavedStateHandle` reads it by name. */
            const val ARG_DIRECTORY = "pdfDirectory"
            const val ARG_FILE_NAME = "pdfFileName"
        }
    }

data class PdfPreviewState(
    val loading: Boolean = true,
    val pages: PdfPages? = null,
    val unavailable: Boolean = false,
)
