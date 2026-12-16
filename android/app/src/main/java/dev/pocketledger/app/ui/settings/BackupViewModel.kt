package dev.pocketledger.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.ExportFormat
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.platform.share.ExportSharer
import dev.pocketledger.app.platform.share.SharedCacheDirectory
import dev.pocketledger.app.ui.share.SharePresenter
import dev.pocketledger.app.ui.share.ShareUiState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * P14's export, behind `backup_export` — `docs/SPEC.md` §8.3, generated on the device.
 *
 * Three formats off one bundle. The PDF is the one with
 * something to look at, so it goes to the preview screen; the JSON and the workbook go straight to
 * the share sheet, because a merchant who asked for a spreadsheet wants it in a spreadsheet app and
 * there is nothing this app could usefully show him first.
 */
@HiltViewModel
class BackupViewModel
    @Inject
    constructor(
        private val exportSharer: ExportSharer,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        private val sharing = SharePresenter()
        val shareState: StateFlow<ShareUiState> = sharing.state

        fun exportKhata(format: ExportFormat) {
            viewModelScope.launch {
                if (format == ExportFormat.PDF) {
                    sharing.prepare(SharedCacheDirectory.EXPORTS) {
                        exportSharer.prepareExport(format).also { emitGenerated(format) }
                    }
                } else {
                    sharing.share {
                        exportSharer.shareExport(format).also { emitGenerated(format) }
                    }
                }
            }
        }

        fun previewOpened() = sharing.previewOpened()

        fun dismissShareNotice() = sharing.dismiss()

        /**
         * §11.2's *"right to a copy"* is met the moment the file exists, not when it is sent — a
         * merchant who exports a PDF, reads it and keeps it to himself has exported his khata. So
         * this is emitted at generation, and carries which format he chose.
         */
        private suspend fun emitGenerated(format: ExportFormat) {
            events.emit("export_generated", mapOf("format" to format.name.lowercase()))
        }
    }
