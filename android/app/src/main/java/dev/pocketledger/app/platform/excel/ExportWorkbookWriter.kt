package dev.pocketledger.app.platform.excel

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.ExportBundle
import dev.pocketledger.app.domain.ExportEntry
import dev.pocketledger.app.domain.exportFileStem
import dev.pocketledger.app.domain.isOpeningBalance
import dev.pocketledger.app.domain.ledger
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.RecordStatus
import java.io.File
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §8.3's bundle as a spreadsheet.
 *
 * Built from **the same [ExportBundle]** as the JSON and the PDF, for the reason §8.3 gives for
 * refusing a server-side producer: *"two producers of one format would drift."* Three formats from
 * one bundle cannot disagree with each other.
 *
 * **One worksheet per shop**, because that is how a merchant with two shops thinks about them, and
 * because a single flat sheet with a shop column is the thing every merchant immediately filters.
 * The full record is here, `superseded` and `deleted` rows included and labelled in their own
 * column — the same rule the PDF follows and the same one §8.3 sets.
 *
 * Amounts are numeric cells in rupees, so the merchant's own `SUM` works. Dates are real date cells,
 * so his own sort works. Both are what separate this from a `.csv` that merely opens.
 */
@Singleton
class ExportWorkbookWriter
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        fun write(
            bundle: ExportBundle,
            generatedOn: LocalDate,
        ): File {
            val workbook = Workbook()

            for (shop in bundle.shops) {
                val sheet = workbook.sheet(shop.name, COLUMN_WIDTHS)
                sheet.header(
                    listOf(
                        context.getString(R.string.export_column_customer),
                        context.getString(R.string.export_column_phone),
                        context.getString(R.string.entry_date),
                        context.getString(R.string.statement_note),
                        context.getString(R.string.entry_gave),
                        context.getString(R.string.entry_got),
                        context.getString(R.string.export_column_remarks),
                    ),
                )

                for (customer in shop.customers) {
                    // The same order the PDF prints, so the two formats of one export can be read
                    // side by side without the merchant having to reconcile them row by row. Every
                    // row, opening balance included: a flat table has nowhere else to put it, and
                    // the sheet has to hold as much as the JSON does.
                    for (entry in customer.ledger().allRows) {
                        sheet.row(row(customer.name, customer.phone, entry))
                    }
                }
            }

            val directory = File(context.cacheDir, EXPORTS_DIRECTORY).apply { mkdirs() }
            val file = File(directory, "${exportFileStem(generatedOn)}.$XLSX_EXTENSION")
            workbook.writeTo(file)
            return file
        }

        /**
         * One entry as a row.
         *
         * The amount goes in the column its direction names and the other column is left blank
         * rather than zeroed — P6 puts the direction in the column, and a `0.00` in the other one
         * would break the merchant's own SUM over it in the only way he would not notice.
         */
        private fun row(
            customerName: String,
            customerPhone: String?,
            entry: ExportEntry,
        ): List<Cell> {
            val given = entry.direction == Direction.GIVEN.wire
            val amount = Cell.rupees(entry.amountPaise)
            return listOf(
                Cell.Text(customerName),
                customerPhone?.let { Cell.Text(it) } ?: Cell.Blank,
                Cell.Date(LocalDate.parse(entry.entryDate)),
                entry.note?.takeIf { it.isNotBlank() }?.let { Cell.Text(it) } ?: Cell.Blank,
                if (given) amount else Cell.Blank,
                if (given) Cell.Blank else amount,
                remarksCell(entry),
            )
        }

        /**
         * What qualifies this row, and blank where nothing does.
         *
         * An ordinary `active` entry gets no remark — marking every unremarkable line would bury
         * the ones that need spotting. The record status outranks the opening-balance label when a
         * row could carry both: an opening balance that was corrected or removed is no longer the
         * customer's starting position, and saying so is the more important of the two facts.
         */
        private fun remarksCell(entry: ExportEntry): Cell =
            when (RecordStatus.fromWire(entry.status)) {
                RecordStatus.SUPERSEDED -> Cell.Text(context.getString(R.string.export_status_corrected))
                RecordStatus.DELETED -> Cell.Text(context.getString(R.string.export_status_removed))
                RecordStatus.ACTIVE ->
                    if (entry.isOpeningBalance()) {
                        Cell.Text(context.getString(R.string.entry_opening_label))
                    } else {
                        Cell.Blank
                    }
            }

        private companion object {
            const val EXPORTS_DIRECTORY = "exports"
            const val XLSX_EXTENSION = "xlsx"

            /** Characters, which is what OOXML's `width` counts. Note is the one that needs room. */
            val COLUMN_WIDTHS = listOf(22, 16, 12, 34, 12, 12, 12)
        }
    }
