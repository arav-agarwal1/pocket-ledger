package dev.pocketledger.app.platform.share

import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a generated file should say when it is eventually shared.
 *
 * `docs/SPEC.md` §8.2 selects the message body from the same signed closing balance the PDF renders,
 * and the preview screen sits between the two. The screen knows
 * which file it is showing and nothing about the balance behind it, so the sharer that produced the
 * file leaves the message here rather than the route carrying a sentence of Hindi through a URL.
 */
data class ShareRequest(
    val mimeType: String,
    val message: String?,
    val preferWhatsApp: Boolean,
    /**
     * §10's event for this share, if it has one, minus the outcome.
     *
     * Travels with the request for the same reason the message does: the screen that performs the
     * share cannot know whether it is showing a customer's statement or a shop summary, and
     * `statement_shared` distinguishes them by `scope`. The `channel` property is added by whoever
     * emits it, because only the share itself knows whether WhatsApp took it.
     */
    val event: ShareEvent? = null,
)

/** §10's name and properties for a share, carried from the thing that generated the file. */
data class ShareEvent(
    val name: String,
    val properties: Map<String, Any?>,
)

/**
 * The share each freshly generated file is waiting to make, held between generating it and the
 * merchant tapping share on the preview.
 *
 * Keyed by file name rather than path because that is what the route carries. In-memory only and
 * deliberately so: the files themselves live in `cacheDir` and are deleted on every app start, so an
 * entry that outlived the process would describe a file that no longer exists. When there is no
 * entry — a back stack restored after process death is the real case — [requestFor] falls back to
 * the file's own type with no message, which shares the right file and merely loses a sentence.
 */
@Singleton
class PendingShares
    @Inject
    constructor() {
        private val lock = Any()
        private val byFileName = mutableMapOf<String, ShareRequest>()

        fun remember(
            file: File,
            request: ShareRequest,
        ) {
            synchronized(lock) { byFileName[file.name] = request }
        }

        fun requestFor(file: File): ShareRequest =
            synchronized(lock) { byFileName[file.name] } ?: ShareRequest(
                mimeType = mimeTypeOf(file),
                message = null,
                preferWhatsApp = true,
            )

        private fun mimeTypeOf(file: File): String =
            when (file.extension.lowercase()) {
                "pdf" -> PDF
                "json" -> JSON
                "xlsx" -> XLSX
                else -> OCTET_STREAM
            }

        private companion object {
            const val PDF = "application/pdf"
            const val JSON = "application/json"

            /** The OOXML workbook type. WhatsApp and every file manager map it to a spreadsheet icon. */
            const val XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            const val OCTET_STREAM = "application/octet-stream"
        }
    }
