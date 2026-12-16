package dev.pocketledger.app.domain

import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import java.time.LocalDate

/*
 * `docs/SPEC.md` §8.1's two statements, as data.
 *
 * Nothing here draws anything and nothing here holds a word of copy. The split is the same one
 * `ui/format/Formatting.kt` makes and for the same reason: *which* rows appear, in what order, with
 * what totals, is logic and belongs in a pure function that runs on the JVM; the words are
 * `strings.xml`'s and are resolved by the renderer (invariant 11). A `Direction` reaches the page as
 * `entry_gave` or `entry_got`, never as a string chosen here.
 *
 * §8.1's exclusion rule is the load-bearing line and it is the opposite of invariant 12's:
 *
 * > `superseded` and `deleted` rows are excluded from the shared PDF.
 *
 * The device and the server keep every one of those rows forever (invariant 3), and §8.3's export
 * carries them, because that is the merchant's own record. A statement is not his record — it is
 * something he hands to a customer to settle an argument, and an argument is not settled by a page
 * listing an amount twice because it was corrected, or listing one he removed.
 */

/** One line of a customer statement — §8.1's *"date, note, direction and amount"*. */
data class StatementLine(
    val date: LocalDate,
    val note: String?,
    val direction: Direction,
    val amountPaise: Long,
)

/**
 * §8.1's customer statement: *"shop name and city header, customer name, opening balance, all
 * `active` entries with date, note, direction and amount, then the closing balance."*
 *
 * The opening balance is lifted out of the lines rather than left among them because §8.1 names it
 * separately, and because it is the one figure on the page that did not happen here — D9 puts it
 * there so a merchant migrating from a paper book does not have to fake entries.
 */
data class CustomerStatement(
    val shopName: String,
    val shopCity: String?,
    val customerName: String,
    val customerPhoneE164: String?,
    /** The `opening_balance` entry's amount, or null where the merchant never set one. */
    val openingBalancePaise: Long?,
    /** Oldest first — a statement is read forwards, unlike the screen (P8 lists newest first). */
    val lines: List<StatementLine>,
    /** §7.2 over every active row, opening balance included. Positive is receivable. */
    val closingBalancePaise: Long,
    val generatedOn: LocalDate,
)

/** One row of §8.1's *"per-customer outstanding list"*. */
data class ShopStatementLine(
    val customerName: String,
    val balancePaise: Long,
)

/** §8.1's shop summary: *"period totals plus a per-customer outstanding list"*. */
data class ShopStatement(
    val shopName: String,
    val shopCity: String?,
    val period: SummaryPeriod,
    val summary: PeriodSummary,
    val totals: ShopTotals,
    val customers: List<ShopStatementLine>,
    val generatedOn: LocalDate,
)

/**
 * Builds §8.1's customer statement from the rows this device holds.
 *
 * [entries] may contain every status — the filter is here rather than in the query, so the one
 * place §8.1's exclusion rule is expressed is the one place it can be tested.
 */
fun buildCustomerStatement(
    shop: ShopEntity?,
    customer: CustomerEntity,
    entries: List<EntryEntity>,
    generatedOn: LocalDate,
): CustomerStatement {
    val active = entries.filter { it.status == RecordStatus.ACTIVE }
    val opening = active.firstOrNull { it.kind == EntryKind.OPENING_BALANCE }

    return CustomerStatement(
        shopName = shop?.name.orEmpty(),
        shopCity = shop?.city,
        customerName = customer.name,
        customerPhoneE164 = customer.phoneE164,
        // §7.5 makes it `given` and allows at most one, so the amount stands alone without a
        // direction beside it.
        openingBalancePaise = opening?.amountPaise,
        lines =
            active
                .filter { it.kind != EntryKind.OPENING_BALANCE }
                // D7's two questions, in the order a ledger is read: when the money moved, then
                // when it was written down. The screen sorts the same pair the other way up.
                .sortedWith(compareBy({ it.entryDate }, { it.clientCreatedAt }))
                .map {
                    StatementLine(
                        date = it.entryDate,
                        note = it.note?.takeIf { note -> note.isNotBlank() },
                        direction = it.direction,
                        amountPaise = it.amountPaise,
                    )
                },
        // §7.2, over the same rows the page lists — including the opening balance, which is why
        // this is computed here rather than taken from the caller's screen state.
        closingBalancePaise =
            active.sumOf { if (it.direction == Direction.GIVEN) it.amountPaise else -it.amountPaise },
        generatedOn = generatedOn,
    )
}

/** What §8.2 puts in the WhatsApp message, selected from the signed closing balance. */
enum class StatementMessage {
    /** The customer owes the merchant. `statement_whatsapp_message`. */
    RECEIVABLE,

    /** Settled. `statement_whatsapp_message_settled`. */
    SETTLED,

    /** The merchant owes the customer. `statement_whatsapp_message_payable`. */
    PAYABLE,
}

fun statementMessageFor(balancePaise: Long): StatementMessage =
    when {
        isSettled(balancePaise) -> StatementMessage.SETTLED
        balancePaise > 0 -> StatementMessage.RECEIVABLE
        else -> StatementMessage.PAYABLE
    }
