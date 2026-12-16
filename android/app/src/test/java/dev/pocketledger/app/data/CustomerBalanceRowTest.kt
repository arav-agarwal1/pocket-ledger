package dev.pocketledger.app.data

import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * P7's second column of information — *"how long has it been"* — for the customers who have no
 * entries to answer it with.
 */
@DisplayName("khata row last activity")
class CustomerBalanceRowTest {
    private fun row(
        lastEntryDate: LocalDate? = null,
        createdAt: Instant? = null,
    ) = CustomerBalanceRow(
        id = "c1",
        name = "Ramesh",
        phoneE164 = null,
        balancePaise = 0,
        lastEntryDate = lastEntryDate,
        createdAt = createdAt,
    )

    /** The entry date wins whenever there is one — D7's "when the money moved". */
    @Test
    fun `the last entry date is the activity date`() {
        val entryDate = LocalDate.of(2026, 7, 20)
        val row = row(lastEntryDate = entryDate, createdAt = Instant.parse("2026-07-01T10:00:00Z"))

        assertEquals(entryDate, row.lastActivityDate)
    }

    /** A customer with no entries is dated by the day he was added rather than left blank. */
    @Test
    fun `a customer with no entries falls back to the day he was added`() {
        val createdAt = Instant.parse("2026-07-01T10:00:00Z")
        val row = row(createdAt = createdAt)

        assertEquals(createdAt.atZone(ZoneId.systemDefault()).toLocalDate(), row.lastActivityDate)
    }

    /** Invariant 8: `created_at` is the server's, so a row that has never synced has no date at all. */
    @Test
    fun `an unsynced customer with no entries has no date`() {
        assertNull(row().lastActivityDate)
    }
}
