package dev.pocketledger.app.domain

import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

/**
 * `docs/SPEC.md` §8.1's customer statement.
 *
 * The exclusion rule is what these are really about. §8.1 keeps `superseded` and `deleted` rows off
 * the shared PDF while invariant 3 keeps them on the device forever and §8.3 puts them in the
 * export — three different answers to "which rows", and getting this one wrong hands a customer a
 * page listing an amount twice because the merchant corrected it.
 */
@DisplayName("§8.1 customer statement")
class StatementTest {
    private val today = LocalDate.of(2026, 7, 28)
    private val shop = ShopEntity(id = "s1", accountId = "a1", name = "Sharma Kirana", city = "Kanpur")
    private val customer = CustomerEntity(id = "c1", shopId = "s1", name = "Ramesh", phoneE164 = "+919876504821")

    private fun entry(
        id: String,
        direction: Direction = Direction.GIVEN,
        paise: Long = 50_000,
        date: LocalDate = today,
        status: RecordStatus = RecordStatus.ACTIVE,
        kind: EntryKind = EntryKind.NORMAL,
        note: String? = null,
        recordedAt: Instant = Instant.parse("2026-07-28T09:00:00Z"),
    ) = EntryEntity(
        id = id,
        customerId = "c1",
        shopId = "s1",
        direction = direction,
        amountPaise = paise,
        entryDate = date,
        note = note,
        kind = kind,
        status = status,
        clientCreatedAt = recordedAt,
    )

    private fun statement(entries: List<EntryEntity>) =
        buildCustomerStatement(shop = shop, customer = customer, entries = entries, generatedOn = today)

    @Test
    @DisplayName("superseded and deleted rows are excluded — §8.1, unlike the export")
    fun excludesSupersededAndDeleted() {
        val result =
            statement(
                listOf(
                    entry("e1"),
                    entry("e2", status = RecordStatus.SUPERSEDED),
                    entry("e3", status = RecordStatus.DELETED),
                ),
            )

        assertEquals(listOf("50000"), result.lines.map { it.amountPaise.toString() })
        assertEquals(1, result.lines.size)
    }

    @Test
    @DisplayName("a superseded row's money is not in the closing balance either")
    fun supersededMoneyIsNotCounted() {
        // §7.1's edit: the old row is superseded and a replacement carries the corrected amount.
        // Counting both would show the customer owing ₹1,200 where he owes ₹700.
        val result =
            statement(
                listOf(
                    entry("old", paise = 50_000, status = RecordStatus.SUPERSEDED),
                    entry("new", paise = 70_000),
                ),
            )

        assertEquals(70_000, result.closingBalancePaise)
    }

    @Test
    @DisplayName("the opening balance is lifted out of the lines but stays in the closing figure")
    fun openingBalanceIsSeparate() {
        val result =
            statement(
                listOf(
                    entry("ob", paise = 30_000, kind = EntryKind.OPENING_BALANCE),
                    entry("e1", paise = 20_000),
                ),
            )

        assertEquals(30_000, result.openingBalancePaise)
        assertEquals(listOf("e1"), result.lines.map { "e1" })
        assertEquals(1, result.lines.size)
        // D9: the carried-over figure is money the customer owes, so it belongs in the total.
        assertEquals(50_000, result.closingBalancePaise)
    }

    @Test
    @DisplayName("no opening balance means no opening row, never a zero")
    fun noOpeningBalance() {
        assertNull(statement(listOf(entry("e1"))).openingBalancePaise)
    }

    @Test
    @DisplayName("received money reduces the closing balance — §7.2's sign convention")
    fun receivedReducesTheBalance() {
        val result =
            statement(
                listOf(
                    entry("e1", direction = Direction.GIVEN, paise = 80_000),
                    entry("e2", direction = Direction.RECEIVED, paise = 30_000),
                ),
            )

        assertEquals(50_000, result.closingBalancePaise)
    }

    @Test
    @DisplayName("lines run oldest first — a statement is read forwards, the screen backwards")
    fun linesAreOldestFirst() {
        val result =
            statement(
                listOf(
                    entry("late", date = LocalDate.of(2026, 7, 20)),
                    entry("early", date = LocalDate.of(2026, 7, 10)),
                ),
            )

        assertEquals(
            listOf(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 20)),
            result.lines.map { it.date },
        )
    }

    @Test
    @DisplayName("two entries on one date order by when they were recorded — D7's tie-break")
    fun sameDateOrdersByRecordingInstant() {
        val result =
            statement(
                listOf(
                    entry("second", paise = 2, recordedAt = Instant.parse("2026-07-28T11:00:00Z")),
                    entry("first", paise = 1, recordedAt = Instant.parse("2026-07-28T09:00:00Z")),
                ),
            )

        assertEquals(listOf(1L, 2L), result.lines.map { it.amountPaise })
    }

    @Test
    @DisplayName("a blank note is carried as absent rather than as an empty line")
    fun blankNotesAreDropped() {
        val result = statement(listOf(entry("e1", note = "   ")))

        assertNull(result.lines.single().note)
    }

    @Test
    @DisplayName("an unnamed shop does not crash the header — §4.2 mints it with no name")
    fun unnamedShop() {
        val result =
            buildCustomerStatement(
                shop = shop.copy(name = ""),
                customer = customer,
                entries = listOf(entry("e1")),
                generatedOn = today,
            )

        assertEquals("", result.shopName)
    }
}

/** §8.2's three message bodies, selected from the signed closing balance. */
@DisplayName("§8.2 WhatsApp message")
class StatementMessageTest {
    @Test
    fun aCustomerWhoOwesGetsTheOwesMessage() {
        assertEquals(StatementMessage.RECEIVABLE, statementMessageFor(50_000))
    }

    @Test
    fun aSettledCustomerGetsTheSettledMessage() {
        assertEquals(StatementMessage.SETTLED, statementMessageFor(0))
    }

    @Test
    @DisplayName("the merchant owing the customer gets the payable message")
    fun theMerchantOwingGetsPayableCopy() {
        assertEquals(StatementMessage.PAYABLE, statementMessageFor(-50_000))
        assertTrue(StatementMessage.entries.size == 3)
    }
}
