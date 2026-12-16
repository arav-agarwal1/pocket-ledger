package dev.pocketledger.app.platform.share

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.StatementRepository
import dev.pocketledger.app.di.IoDispatcher
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.StatementMessage
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.statementMessageFor
import dev.pocketledger.app.platform.pdf.StatementRenderer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §8.1 and §8.2 joined up: build the statement, draw it, and set aside what it should
 * say when it goes out.
 *
 * One class rather than three calls at each button, because the three steps have to agree — the
 * message that rides along with the PDF is derived from the same balance the PDF closes with, and
 * two call sites computing it separately is how a merchant sends a page saying one thing under a
 * message saying another.
 *
 * **It no longer performs the share.** The merchant reviews the page first and shares from the
 * preview screen, so this leaves the mime type, §8.2's message
 * and §10's event in [PendingShares] and hands back the file. The pairing of balance to message is
 * still made in this one place, which is the property that mattered.
 */
@Singleton
class StatementSharer
    @Inject
    constructor(
        private val statements: StatementRepository,
        private val renderer: StatementRenderer,
        private val messages: StatementMessageComposer,
        private val pendingShares: PendingShares,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) {
        /** P8's `customer_send_statement`, as far as the page. Null where the customer is gone. */
        suspend fun prepareCustomerStatement(customerId: String): File? =
            withContext(io) {
                val statement = statements.customerStatement(customerId) ?: return@withContext null
                val file = renderer.render(statement)
                pendingShares.remember(
                    file,
                    ShareRequest(
                        mimeType = PDF,
                        message = messages.compose(statement.shopName, statement.closingBalancePaise),
                        preferWhatsApp = true,
                        event = ShareEvent("statement_shared", mapOf("scope" to "customer")),
                    ),
                )
                file
            }

        /** P10's `summary_send`. */
        suspend fun prepareShopStatement(period: SummaryPeriod): File? =
            withContext(io) {
                val statement = statements.shopStatement(period) ?: return@withContext null
                val file = renderer.render(statement)
                pendingShares.remember(
                    file,
                    ShareRequest(
                        mimeType = PDF,
                        // A shop summary is the merchant's own working document, not something
                        // addressed to a customer, so none of §8.2's three balance messages fits it
                        // — they are written in the second person to that customer.
                        message = null,
                        preferWhatsApp = true,
                        event = ShareEvent("statement_shared", mapOf("scope" to "shop")),
                    ),
                )
                file
            }

        private companion object {
            const val PDF = "application/pdf"
        }
    }

/**
 * Composes §8.2's three balance-specific bodies from resources.
 *
 * Kept separate from the share intent so tests can lock the exact words and placeholder placement
 * without opening Android's chooser. The signed balance is the same one the PDF closes with.
 */
@Singleton
class StatementMessageComposer
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        fun compose(
            shopName: String,
            balancePaise: Long,
        ): String =
            when (statementMessageFor(balancePaise)) {
                StatementMessage.RECEIVABLE ->
                    context.getString(
                        R.string.statement_whatsapp_message,
                        shopName,
                        Money.format(balancePaise),
                    )

                StatementMessage.PAYABLE ->
                    context.getString(
                        R.string.statement_whatsapp_message_payable,
                        shopName,
                        Money.format(balancePaise),
                    )

                StatementMessage.SETTLED ->
                    context.getString(R.string.statement_whatsapp_message_settled, shopName)
            }
    }
