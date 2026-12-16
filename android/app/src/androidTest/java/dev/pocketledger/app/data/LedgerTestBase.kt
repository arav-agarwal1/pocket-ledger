package dev.pocketledger.app.data

import androidx.paging.testing.asSnapshot
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.repo.CustomerRepository
import dev.pocketledger.app.data.repo.EntryRepository
import dev.pocketledger.app.data.repo.LedgerWriter
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.repo.SummaryRepository
import dev.pocketledger.app.data.sync.SyncTrigger
import dev.pocketledger.app.domain.CustomerSort
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * An in-memory ledger, wired by hand.
 *
 * These run on a device rather than on the JVM because the things they check only exist on one:
 * `docs/SPEC.md` §7.2's balance is SQL, P7's ordering is an `ORDER BY`, §7.6's search is a `LIKE`
 * with an `ESCAPE`, and the outbox guarantee is a SQLite transaction. A fake DAO would let all four
 * pass while the real ones were wrong.
 *
 * Hilt is deliberately not involved. Every collaborator here is constructor-injected already, so
 * building the graph by hand is three lines and keeps the tests independent of the DI setup.
 *
 * The clock is fixed. Every `client_ts`, `client_created_at` and `entry_date` default in these tests
 * therefore has a known value, and §7.4's period boundaries do not move because a test ran at
 * midnight.
 */
abstract class LedgerTestBase {
    protected lateinit var database: LedgerDatabase
    protected lateinit var customers: CustomerRepository
    protected lateinit var entries: EntryRepository
    protected lateinit var shops: ShopRepository
    protected lateinit var summaries: SummaryRepository

    /** A Monday, so §7.4's week boundary is unambiguous in every test that touches it. */
    protected val today: LocalDate = LocalDate.of(2026, 7, 27)
    protected val clock: Clock = Clock.fixed(Instant.parse("2026-07-27T09:30:00Z"), ZoneId.of("Asia/Kolkata"))

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()

        // §6's "every local write" trigger is asserted in `SyncEngineTest`; here it would only pull
        // a network stack into a suite about SQLite.
        val ledgerWriter = LedgerWriter(database, OutboxWriter(database.outboxDao(), Json, clock), NoOpSyncTrigger)
        customers = CustomerRepository(database.customerDao(), database.entryDao(), ledgerWriter, clock)
        entries = EntryRepository(database.entryDao(), database.customerDao(), ledgerWriter, clock)
        shops =
            ShopRepository(
                database.shopDao(),
                // Phase 7 gave the repository an account dao, for `createShop`: a second shop needs
                // the account it belongs to, which a rename never did.
                database.accountDao(),
                database.appStateDao(),
                ledgerWriter,
                clock,
            )
        summaries = SummaryRepository(database.entryDao(), database.customerDao(), clock)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    /**
     * The shop every test hangs off. Written straight to the DAO rather than through a repository:
     * §4.2 creates it locally before onboarding, so its arrival is an identity transaction and
     * must not produce an outbox op — which also keeps the op assertions in `OutboxTest` free of a
     * row no merchant action created.
     */
    protected suspend fun seedShop(id: String = SHOP_ID): String {
        database.shopDao().upsert(
            ShopEntity(id = id, accountId = ACCOUNT_ID, name = "", createdAt = Instant.EPOCH),
        )
        return id
    }

    protected suspend fun customerRows(
        shopId: String,
        query: String = "",
        sort: CustomerSort = CustomerSort.DEFAULT,
    ): List<CustomerBalanceRow> = customers.pageCustomers(shopId, query, sort).asSnapshot()

    protected suspend fun entryRows(
        customerId: String,
        includeRemoved: Boolean = true,
    ): List<EntryEntity> = entries.pageEntries(customerId, includeRemoved).asSnapshot()

    /** Counts requests without making one. `LedgerWriter` asks for a sync after every commit. */
    internal object NoOpSyncTrigger : SyncTrigger {
        var requests = 0

        override fun requestSync(fullPull: Boolean) {
            requests++
        }
    }

    protected companion object {
        const val ACCOUNT_ID = "8f14e45f-ceea-467a-9c3a-0f1e2d3c4b5a"
        const val SHOP_ID = "1c4d2b3a-7e8f-4a5b-9c0d-1e2f3a4b5c6d"

        /** Rupees to paise, so test data reads in the units a merchant thinks in. */
        fun rupees(amount: Long): Long = amount * 100
    }
}
