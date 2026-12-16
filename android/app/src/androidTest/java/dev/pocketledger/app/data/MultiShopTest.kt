package dev.pocketledger.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.data.repo.LedgerWriter
import dev.pocketledger.app.data.repo.ShopRepository
import dev.pocketledger.app.data.sync.SyncTrigger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Two local-first shops remain mutually reachable through a real Room close/reopen cycle. */
@RunWith(AndroidJUnit4::class)
class MultiShopTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val clock: Clock = Clock.fixed(Instant.parse("2026-07-29T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var database: LedgerDatabase

    @Before
    fun setUp() {
        context.deleteDatabase(DATABASE_NAME)
        database = openDatabase()
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun twoShopsCanBeSwitchedBothWaysAfterRestart() =
        runBlocking {
            seedIdentity()
            val repository = repository()
            val secondId = repository.createShop("Wholesale Counter", "Kanpur")!!
            repository.setActiveShop(secondId)
            assertEquals(secondId, repository.observeActiveShop().first()!!.id)

            database.close()
            database = openDatabase()
            val restarted = repository()

            assertEquals("the selected second shop survives restart", secondId, restarted.activeShopId())
            restarted.setActiveShop(FIRST_SHOP_ID)
            assertEquals(FIRST_SHOP_ID, restarted.observeActiveShop().first()!!.id)

            database.close()
            database = openDatabase()
            val restartedAgain = repository()

            assertEquals("switching back also survives restart", FIRST_SHOP_ID, restartedAgain.activeShopId())
            restartedAgain.setActiveShop(secondId)
            assertEquals(secondId, restartedAgain.observeActiveShop().first()!!.id)
            assertEquals(2, restartedAgain.observeShops().first().size)
        }

    @Test
    fun staleOrUnknownSelectionCannotStrandAnExistingShop() =
        runBlocking {
            seedIdentity()
            database.appStateDao().upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, "missing-shop"))
            val repository = repository()

            assertEquals(FIRST_SHOP_ID, repository.activeShopId())
            assertEquals(FIRST_SHOP_ID, database.appStateDao().find(AppState.ACTIVE_SHOP_ID))

            repository.setActiveShop("another-missing-shop")
            assertEquals(FIRST_SHOP_ID, repository.activeShopId())
            assertNull(database.shopDao().find("another-missing-shop"))
        }

    private suspend fun seedIdentity() {
        database.accountDao().upsert(
            AccountEntity(
                id = ACCOUNT_ID,
                referralCode = "ABC123",
                createdAt = Instant.EPOCH,
                updatedAt = Instant.EPOCH,
            ),
        )
        database.shopDao().upsert(
            ShopEntity(
                id = FIRST_SHOP_ID,
                accountId = ACCOUNT_ID,
                name = "Retail Counter",
                createdAt = Instant.EPOCH,
            ),
        )
        database.appStateDao().upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, FIRST_SHOP_ID))
    }

    private fun repository(): ShopRepository {
        val ledger =
            LedgerWriter(
                database,
                OutboxWriter(database.outboxDao(), Json, clock),
                NoOpSyncTrigger,
            )
        return ShopRepository(
            database.shopDao(),
            database.accountDao(),
            database.appStateDao(),
            ledger,
            clock,
        )
    }

    private fun openDatabase(): LedgerDatabase =
        Room
            .databaseBuilder(context, LedgerDatabase::class.java, DATABASE_NAME)
            .build()

    private object NoOpSyncTrigger : SyncTrigger {
        override fun requestSync(fullPull: Boolean) = Unit
    }

    private companion object {
        const val DATABASE_NAME = "multi-shop-test.db"
        const val ACCOUNT_ID = "8f14e45f-ceea-467a-9c3a-0f1e2d3c4b5a"
        const val FIRST_SHOP_ID = "1c4d2b3a-7e8f-4a5b-9c0d-1e2f3a4b5c6d"
    }
}
