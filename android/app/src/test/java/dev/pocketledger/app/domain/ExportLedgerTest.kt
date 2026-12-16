package dev.pocketledger.app.domain

import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * How §8.3's rows are split for the two rendered formats.
 *
 * The PDF shows the opening balance apart from the table and the workbook lists everything flat, so
 * this is the one place the rule lives: §7.5 allows at most one *active* opening balance, and a
 * superseded one is an ordinary corrected row. Getting that wrong presents a figure the merchant
 * replaced as though it were still his starting position.
 */
@DisplayName("§8.3 export ledger")
class ExportLedgerTest {
    private fun entry(
        id: String,
        date: String = "2026-07-22",
        direction: Direction = Direction.GIVEN,
        amountPaise: Long = 25_000,
        kind: EntryKind = EntryKind.NORMAL,
        status: RecordStatus = RecordStatus.ACTIVE,
    ) = ExportEntry(
        id = id,
        direction = direction.wire,
        amountPaise = amountPaise,
        entryDate = date,
        note = null,
        kind = kind.wire,
        status = status.wire,
    )

    private fun customer(vararg entries: ExportEntry) = ExportCustomer(id = "c1", name = "Ramesh", phone = null, entries = entries.toList())

    @Test
    fun `lifts the active opening balance out of the table`() {
        val ledger =
            customer(
                entry("e1", kind = EntryKind.OPENING_BALANCE, amountPaise = 50_000),
                entry("e2"),
            ).ledger()

        assertEquals(50_000, ledger.openingBalancePaise)
        assertEquals(listOf("e2"), ledger.rows.map { it.id })
        // The flat format still has to carry it — dropping it would make the spreadsheet a smaller
        // record than the JSON beside it.
        assertEquals(listOf("e1", "e2"), ledger.allRows.map { it.id })
    }

    @Test
    fun `leaves a superseded opening balance in the table as an ordinary corrected row`() {
        val ledger =
            customer(
                entry("e1", kind = EntryKind.OPENING_BALANCE, status = RecordStatus.SUPERSEDED),
                entry("e2"),
            ).ledger()

        assertNull(ledger.openingBalancePaise, "a replaced figure was presented as the starting position")
        assertTrue(ledger.rows.any { it.id == "e1" })
    }

    @Test
    fun `orders by entry date, then by id so two exports of one khata match`() {
        val ledger =
            customer(
                entry("c", date = "2026-07-24"),
                entry("b", date = "2026-07-22"),
                entry("a", date = "2026-07-22"),
            ).ledger()

        assertEquals(listOf("a", "b", "c"), ledger.allRows.map { it.id })
    }

    @Test
    fun `balances over active rows only, opening balance included`() {
        val ledger =
            customer(
                entry("e1", kind = EntryKind.OPENING_BALANCE, amountPaise = 50_000),
                entry("e2", direction = Direction.GIVEN, amountPaise = 30_000),
                entry("e3", direction = Direction.RECEIVED, amountPaise = 20_000),
                // Neither of these counts: one was corrected, one was removed. Both still appear.
                entry("e4", direction = Direction.GIVEN, amountPaise = 90_000, status = RecordStatus.SUPERSEDED),
                entry("e5", direction = Direction.GIVEN, amountPaise = 70_000, status = RecordStatus.DELETED),
            ).ledger()

        assertEquals(60_000, ledger.balancePaise)
        assertEquals(5, ledger.allRows.size)
    }

    @Test
    fun `a customer with nothing against him is an empty ledger, not a failure`() {
        val ledger = customer().ledger()

        assertNull(ledger.openingBalancePaise)
        assertEquals(emptyList<ExportEntry>(), ledger.allRows)
        assertEquals(0, ledger.balancePaise)
    }

    @Test
    fun `every format of one export shares a file stem`() {
        assertEquals("ledger-2026-07-31", exportFileStem(LocalDate.of(2026, 7, 31)))
    }
}
