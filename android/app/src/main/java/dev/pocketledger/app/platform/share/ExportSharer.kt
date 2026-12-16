package dev.pocketledger.app.platform.share

import dev.pocketledger.app.data.repo.ExportFormat
import dev.pocketledger.app.data.repo.ExportRepository
import dev.pocketledger.app.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §8.3's bundle, in whichever of its three formats the merchant asked for.
 *
 * `backup_export_body` says what it is for: *"Send a copy of everything to yourself on WhatsApp."*
 * The merchant is the recipient, which is why WhatsApp is preferred — a note to himself is where an
 * Indian shopkeeper actually keeps a file he wants to find again — and why there is no message body:
 * the file is the message.
 *
 * The PDF goes through the preview screen and shares from there; the JSON and the workbook have
 * nothing to preview and go straight out. Both paths call
 * [ExportRepository.writeExportFile], so all three formats still come off one bundle.
 */
@Singleton
class ExportSharer
    @Inject
    constructor(
        private val exports: ExportRepository,
        private val share: FileProviderShare,
        private val pendingShares: PendingShares,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) {
        /** Generates the file and returns it, unshared — what the preview screen is handed. */
        suspend fun prepareExport(format: ExportFormat): File =
            withContext(io) {
                exports.writeExportFile(format).also { file ->
                    // No message and no event: the export's own `export_generated` is emitted where
                    // it is generated, because a merchant who reviews a PDF and then decides not to
                    // send it has still exported his khata. The mime type is inferred from the
                    // extension, which is exactly right for all three formats.
                    pendingShares.remember(
                        file,
                        ShareRequest(mimeType = mimeType(format), message = null, preferWhatsApp = true),
                    )
                }
            }

        /** Generates and hands straight to the share sheet — the formats with nothing to look at. */
        suspend fun shareExport(format: ExportFormat): ShareOutcome =
            withContext(io) {
                share.shareFile(
                    file = prepareExport(format),
                    mimeType = mimeType(format),
                    message = null,
                    preferWhatsApp = true,
                )
            }

        private fun mimeType(format: ExportFormat): String =
            when (format) {
                ExportFormat.JSON -> JSON
                ExportFormat.PDF -> PDF
                ExportFormat.EXCEL -> XLSX
            }

        private companion object {
            const val JSON = "application/json"
            const val PDF = "application/pdf"

            /** OOXML's own type. WhatsApp and every file manager map it to a spreadsheet icon. */
            const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        }
    }
