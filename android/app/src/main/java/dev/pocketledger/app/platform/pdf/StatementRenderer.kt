package dev.pocketledger.app.platform.pdf

import android.content.Context
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.graphics.toArgb
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.CustomerStatement
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.ShopStatement
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.isSettled
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §8.1 — the statement PDF, drawn on the device with `android.graphics.pdf`.
 *
 * P13: *"no server cost, works offline, and no ledger data leaves the phone to be formatted."* The
 * third clause is the one that matters most: a statement is a customer's name next to what he owes,
 * and rendering it server-side would mean sending that pair off the handset for no reason beyond
 * where the drawing happens.
 *
 * **Every word on the page comes from `strings.xml`** (invariant 11). What is *not* copy is drawn
 * as data: names, notes, amounts through [Money], and dates.
 *
 * Written to `cacheDir/statements/`, which `PocketLedgerApplication` empties on every start, per §8.1.
 */
@Singleton
class StatementRenderer
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        /**
         * §8.1's customer statement.
         *
         * **The shop leads the page**. §8.1 lists the *"shop
         * name and city header"* before the customer name and this renderer had them the other way
         * up, with the shop reduced to a muted line under the heading. A statement is a document
         * *from a shop*: the merchant's own name is what makes it read as one when it lands in a
         * customer's WhatsApp, and P12's shop-only language points the same way.
         */
        fun render(statement: CustomerStatement): File {
            val document = PdfDocument()
            val page = Sheet(document)

            page.heading(statement.shopName)
            page.metaLine(statement.shopCity, isoDate(statement.generatedOn))
            page.gap()

            page.subheading(context.getString(R.string.statement_customer_title, statement.customerName))
            statement.customerPhoneE164?.let { page.subtle(it) }
            page.gap()

            statement.openingBalancePaise?.let { opening ->
                page.row(
                    left = context.getString(R.string.entry_opening_label),
                    right = Money.format(opening),
                    rightColor = ValueIncome.toArgb(),
                    bold = true,
                )
            }

            page.columnHeaders(
                context.getString(R.string.entry_date),
                context.getString(R.string.statement_note),
                context.getString(R.string.entry_gave),
                context.getString(R.string.entry_got),
            )

            for (line in statement.lines) {
                page.entryRow(
                    date = dateText(line.date),
                    note = line.note,
                    amount = Money.format(line.amountPaise),
                    given = line.direction == Direction.GIVEN,
                )
            }

            page.rule()
            page.row(
                left = context.getString(closingLabel(statement.closingBalancePaise)),
                right =
                    if (isSettled(statement.closingBalancePaise)) {
                        ""
                    } else {
                        Money.format(statement.closingBalancePaise)
                    },
                rightColor = balanceArgb(statement.closingBalancePaise),
                bold = true,
                large = true,
            )

            page.finish()
            // Named for the customer even though the shop now leads the page: the name in the share
            // sheet is what tells two statements apart, and every one of them has the same shop on it.
            return writePdf(
                context = context,
                document = document,
                directory = STATEMENTS_DIRECTORY,
                name = exportFileName(context, statement.customerName, statement.generatedOn, PDF_EXTENSION),
            )
        }

        fun render(statement: ShopStatement): File {
            val document = PdfDocument()
            val page = Sheet(document)

            // The shop name is already the first placeholder in `statement_shop_title`, so the
            // heading leads with the shop here too and the city line carries no second copy of it.
            page.heading(
                context.getString(
                    R.string.statement_shop_title,
                    statement.shopName,
                    context.getString(periodLabel(statement.period)),
                ),
            )
            page.metaLine(statement.shopCity, isoDate(statement.generatedOn))
            page.gap()

            page.row(
                context.getString(R.string.summary_given),
                Money.format(statement.summary.givenPaise),
                ValueIncome.toArgb(),
            )
            page.row(
                context.getString(R.string.summary_received),
                Money.format(statement.summary.receivedPaise),
                ValueLoss.toArgb(),
            )
            page.row(
                context.getString(R.string.summary_outstanding),
                Money.format(statement.summary.outstandingChangePaise),
                balanceArgb(statement.summary.outstandingChangePaise),
            )
            // §7.3: below two settled cycles the row is absent, never zero.
            statement.summary.averageRepaymentDays?.let { days ->
                page.row(
                    context.getString(R.string.summary_avg_days),
                    context.resources.getQuantityString(R.plurals.plural_days, days, days),
                )
            }

            page.gap()
            page.rule()
            // §7.2's two shop totals, never netted into one.
            page.row(
                context.getString(R.string.home_receivable),
                Money.format(statement.totals.receivablePaise),
                ValueIncome.toArgb(),
                bold = true,
            )
            page.row(
                context.getString(R.string.home_payable),
                Money.format(statement.totals.payablePaise),
                ValueLoss.toArgb(),
                bold = true,
            )
            page.gap()

            for (line in statement.customers) {
                page.customerRow(
                    name = line.customerName,
                    label = context.getString(customerLabel(line.balancePaise)),
                    amount = if (isSettled(line.balancePaise)) "" else Money.format(line.balancePaise),
                    color = balanceArgb(line.balancePaise),
                )
            }

            page.finish()
            return writePdf(
                context = context,
                document = document,
                directory = STATEMENTS_DIRECTORY,
                name = exportFileName(context, statement.shopName, statement.generatedOn, PDF_EXTENSION),
            )
        }

        private fun closingLabel(balancePaise: Long): Int =
            when {
                isSettled(balancePaise) -> R.string.customer_all_settled
                balancePaise > 0 -> R.string.customer_you_get
                else -> R.string.customer_you_give
            }

        private fun customerLabel(balancePaise: Long): Int =
            when {
                isSettled(balancePaise) -> R.string.home_settled
                balancePaise > 0 -> R.string.home_receivable
                else -> R.string.home_payable
            }

        private fun periodLabel(period: SummaryPeriod): Int =
            when (period) {
                SummaryPeriod.TODAY -> R.string.summary_today
                SummaryPeriod.WEEK -> R.string.summary_week
                SummaryPeriod.MONTH -> R.string.summary_month
            }

        private companion object {
            const val STATEMENTS_DIRECTORY = "statements"
            const val PDF_EXTENSION = "pdf"
        }
    }
