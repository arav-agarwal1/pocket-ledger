package dev.pocketledger.app.platform.pdf

import android.content.Context
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.graphics.toArgb
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.ExportBundle
import dev.pocketledger.app.domain.ExportCustomer
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.exportFileStem
import dev.pocketledger.app.domain.isSettled
import dev.pocketledger.app.domain.ledger
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.ui.theme.ValueIncome
import java.io.File
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §8.3's bundle as a page a merchant can read.
 *
 * The JSON is the machine's copy of the khata and the accountant's; this is the merchant's own. It
 * is drawn from **the same [ExportBundle]** the JSON is serialised from, and that is the whole
 * design: §8.3 refused a second server-side producer because *"two producers of one format would
 * drift"*, and two producers built from two sets of queries would drift in exactly the same way.
 * One bundle, rendered three ways.
 *
 * **This carries the full record.** `superseded` and `deleted` rows are on the page, marked, because
 * §8.3 says the export *"is the merchant's full record, not a filtered view"*. That is the opposite
 * of §8.1's rule for the statement and deliberately so — a statement is handed to a customer to
 * settle an argument, and an export is the merchant's copy of everything that ever happened.
 *
 * **Every word comes from `strings.xml`** (invariant 11). Names, notes, dates and amounts are data.
 */
@Singleton
class ExportRenderer
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        fun render(
            bundle: ExportBundle,
            generatedOn: LocalDate,
        ): File {
            val document = PdfDocument()
            val page = Sheet(document, LedgerColumns.EXPORT)

            page.heading(context.getString(R.string.export_pdf_title))
            page.metaLine(bundle.account.ownerName, isoDate(generatedOn))
            bundle.account.phoneMasked?.takeIf { it.isNotBlank() }?.let {
                page.subtle(context.getString(R.string.export_phone_ending, it))
            }

            for (shop in bundle.shops) {
                page.gap()
                page.rule()
                page.subheading(shop.name)
                page.metaLine(shop.city)

                for (customer in shop.customers) {
                    page.gap()
                    drawCustomer(page, customer)
                }
            }

            page.finish()
            return writePdf(
                context = context,
                document = document,
                directory = EXPORTS_DIRECTORY,
                name = "${exportFileStem(generatedOn)}.$PDF_EXTENSION",
            )
        }

        private fun drawCustomer(
            page: Sheet,
            customer: ExportCustomer,
        ) {
            val ledger = customer.ledger()
            page.customerHeading(customer.name, customer.phone)

            ledger.openingBalancePaise?.let { opening ->
                page.row(
                    left = context.getString(R.string.entry_opening_label),
                    right = Money.format(opening),
                    rightColor = ValueIncome.toArgb(),
                    bold = true,
                )
            }

            // A bare header row over nothing would read as a table that failed to load. A customer
            // with no entries against him is an ordinary thing — he was added and not yet billed.
            if (ledger.rows.isEmpty()) {
                page.subtle(context.getString(R.string.export_no_entries))
            } else {
                page.columnHeaders(
                    date = context.getString(R.string.entry_date),
                    note = context.getString(R.string.statement_note),
                    gave = context.getString(R.string.entry_gave),
                    got = context.getString(R.string.entry_got),
                    status = context.getString(R.string.export_column_remarks),
                )
                for (entry in ledger.rows) {
                    page.entryRow(
                        date = dateText(LocalDate.parse(entry.entryDate)),
                        note = entry.note,
                        amount = Money.format(entry.amountPaise),
                        given = entry.direction == Direction.GIVEN.wire,
                        status = statusLabel(entry.status),
                    )
                }
            }

            page.row(
                left = context.getString(closingLabel(ledger.balancePaise)),
                right = if (isSettled(ledger.balancePaise)) "" else Money.format(ledger.balancePaise),
                rightColor = balanceArgb(ledger.balancePaise),
                bold = true,
            )
        }

        /**
         * What the status column says, and null where it says nothing.
         *
         * An `active` row is the unremarkable case and gets no marker — labelling every ordinary
         * line would bury the two that the merchant actually needs to spot.
         */
        private fun statusLabel(wire: String): String? =
            when (RecordStatus.fromWire(wire)) {
                RecordStatus.ACTIVE -> null
                RecordStatus.SUPERSEDED -> context.getString(R.string.export_status_corrected)
                RecordStatus.DELETED -> context.getString(R.string.export_status_removed)
            }

        private fun closingLabel(balancePaise: Long): Int =
            when {
                isSettled(balancePaise) -> R.string.customer_all_settled
                balancePaise > 0 -> R.string.customer_you_get
                else -> R.string.customer_you_give
            }

        private companion object {
            const val EXPORTS_DIRECTORY = "exports"
            const val PDF_EXTENSION = "pdf"
        }
    }
