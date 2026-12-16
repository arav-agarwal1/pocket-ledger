package dev.pocketledger.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.repo.AccountRepository
import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.data.repo.CustomerRepository
import dev.pocketledger.app.data.repo.LedgerWriter
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.sync.SyncTrigger
import dev.pocketledger.app.platform.photo.PhotoFiles
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The on-device half of §19's clear-data airplane-mode gate.
 *
 * No API object exists in this test. A missing database is the state after `adb pm clear`; closing
 * and reopening the file is process death. The rows and outbox are real Room/SQLite state.
 */
@RunWith(AndroidJUnit4::class)
class OfflineFirstBootstrapTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val clock = Clock.fixed(Instant.parse("2026-07-28T09:30:00Z"), ZoneId.of("Asia/Kolkata"))
    private val databaseName = "offline-first-bootstrap-test.db"
    private lateinit var database: LedgerDatabase

    private object NoOpSync : SyncTrigger {
        override fun requestSync(fullPull: Boolean) = Unit
    }

    private val noPhotos =
        object : PhotoFiles {
            override fun pending(photoId: String): File = File(context.cacheDir, photoId)

            override fun cached(photoId: String): File = File(context.cacheDir, photoId)

            override fun deleteAll() = Unit
        }

    @Before
    fun clearDataAndOpen() {
        context.deleteDatabase(databaseName)
        database = openDatabase()
    }

    @After
    fun closeAndDelete() {
        database.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun clear_data_offline_identity_and_mutations_survive_process_restart() =
        runBlocking {
            val firstAccounts = accounts()
            val identity = firstAccounts.ensureLocalIdentity()

            assertEquals(identity.accountId, database.appStateDao().find(AppState.OWNING_ACCOUNT_ID))
            assertEquals(identity.shopId, database.appStateDao().find(AppState.ACTIVE_SHOP_ID))
            assertEquals("", database.shopDao().find(identity.shopId)?.name)
            assertEquals(0, database.outboxDao().countAll())

            val ledger = ledger()
            val shops =
                ShopRepository(
                    database.shopDao(),
                    database.accountDao(),
                    database.appStateDao(),
                    ledger,
                    clock,
                )
            val customers =
                CustomerRepository(
                    database.customerDao(),
                    database.entryDao(),
                    ledger,
                    clock,
                )
            shops.rename(identity.shopId, "Sharma Kirana", "Kanpur")
            val customerId =
                customers.create(
                    shopId = identity.shopId,
                    name = "Ramesh",
                    phoneE164 = null,
                    openingBalancePaise = 50_000,
                    openingBalanceDate = LocalDate.of(2026, 7, 28),
                )
            assertEquals(3, database.outboxDao().countAll())

            database.close()
            database = openDatabase()

            val restartedIdentity = accounts().ensureLocalIdentity()
            assertEquals(identity, restartedIdentity)
            assertEquals("Sharma Kirana", database.shopDao().find(identity.shopId)?.name)
            assertNotNull(database.customerDao().find(customerId))
            assertEquals(3, database.outboxDao().countAll())
            assertTrue(database.entryDao().countOpeningBalances(customerId) == 1)
        }

    private fun openDatabase(): LedgerDatabase = Room.databaseBuilder(context, LedgerDatabase::class.java, databaseName).build()

    private fun accounts() =
        AccountRepository(
            database.accountDao(),
            database.shopDao(),
            database.appStateDao(),
            database.mirrorDao(),
            noPhotos,
            database,
        )

    private fun ledger() =
        LedgerWriter(
            database,
            OutboxWriter(database.outboxDao(), Json, clock),
            NoOpSync,
        )
}
