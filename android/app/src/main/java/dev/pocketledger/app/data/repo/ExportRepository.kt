package dev.pocketledger.app.data.repo

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.di.IoDispatcher
import dev.pocketledger.app.domain.ExportBundle
import dev.pocketledger.app.domain.buildExportBundle
import dev.pocketledger.app.domain.exportFileStem
import dev.pocketledger.app.platform.excel.ExportWorkbookWriter
import dev.pocketledger.app.platform.pdf.ExportRenderer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The three shapes §8.3's one bundle is offered in.
 *
 * [JSON] is the contract §8.3 pins and the one a machine reads. [PDF] is what a merchant reads.
 * [EXCEL] is what he hands an accountant who wants to sort it.
 */
enum class ExportFormat {
    JSON,
    PDF,
    EXCEL,
}

/**
 * `docs/SPEC.md` §8.3 — the merchant's whole khata as one JSON file, written on the device.
 *
 * P14 puts this in settings rather than on the main screen: *"on the main screen it reads as
 * anxiety; in settings it reads as confidence."* §11.2 makes it the *"right to a copy"*, and §15.5
 * puts it in front of the delete-account confirmation, which is the case that decides where it is
 * generated — a merchant deleting his khata may well be doing it on a bus with no signal, and an
 * export that needed the network would fail him at exactly the moment it is the only copy he will
 * ever have.
 */
@Singleton
class ExportRepository
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val accountDao: AccountDao,
        private val shopDao: ShopDao,
        private val customerDao: CustomerDao,
        private val entryDao: EntryDao,
        private val pdf: ExportRenderer,
        private val workbook: ExportWorkbookWriter,
        private val clock: Clock,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) {
        /** The bundle itself, unwritten — separated so the shape can be asserted without a file. */
        suspend fun buildBundle(): ExportBundle =
            withContext(io) {
                // Every shop, removed ones included: §8.3 is the full record, and `allIds` is
                // already the unfiltered list `/sync/pull` walks for the same reason.
                val shops = shopDao.allIds().mapNotNull { shopDao.find(it) }
                val customersByShop = shops.associate { it.id to customerDao.allForShop(it.id) }
                val entriesByCustomer =
                    customersByShop.values
                        .flatten()
                        .associate { it.id to entryDao.allForCustomer(it.id) }

                buildExportBundle(
                    account = accountDao.find(),
                    shops = shops,
                    customersByShop = customersByShop,
                    entriesByCustomer = entriesByCustomer,
                    exportedAt = Instant.now(clock),
                )
            }

        /**
         * Writes the bundle to `cacheDir/exports/` in [format] and returns it, ready to be reviewed
         * and shared.
         *
         * The same cache directory the statements use, and emptied on app start for the same reason:
         * this file is the merchant's entire ledger in plain text, and it has no business outliving
         * the share that produced it. Regenerating costs a second and one query per customer.
         *
         * **All three formats come off one [buildBundle] call**.
         * §8.3 refused a second, server-side producer of this file because *"two producers of one
         * format would drift"*; three renderers reading three sets of queries would drift the same
         * way, and a merchant who exported the JSON and the PDF a minute apart would have two
         * answers with no way to tell which was right.
         */
        suspend fun writeExportFile(format: ExportFormat = ExportFormat.JSON): File =
            withContext(io) {
                val bundle = buildBundle()
                val on = Instant.now(clock).atZone(ZoneOffset.UTC).toLocalDate()
                when (format) {
                    ExportFormat.JSON -> writeJson(bundle, on)
                    ExportFormat.PDF -> pdf.render(bundle, on)
                    ExportFormat.EXCEL -> workbook.write(bundle, on)
                }
            }

        private fun writeJson(
            bundle: ExportBundle,
            on: LocalDate,
        ): File {
            val directory = File(context.cacheDir, EXPORTS_DIRECTORY).apply { mkdirs() }
            val file = File(directory, "${exportFileStem(on)}.json")
            file.writeText(EXPORT_JSON.encodeToString(ExportBundle.serializer(), bundle))
            return file
        }

        private companion object {
            const val EXPORTS_DIRECTORY = "exports"

            /**
             * The export's own `Json`, not the network one.
             *
             * The two want opposite things. The wire config sets `encodeDefaults = false` so an
             * absent key can mean "leave alone" (§3.4's `upsert_account_profile`); a file a merchant
             * may hand to an accountant needs every field present and readable. `prettyPrint` is for
             * the human at the other end — §8.3's whole purpose is that he can open it.
             */
            val EXPORT_JSON =
                Json {
                    prettyPrint = true
                    encodeDefaults = true
                }
        }
    }
