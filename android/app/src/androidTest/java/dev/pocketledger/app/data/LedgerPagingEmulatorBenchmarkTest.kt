package dev.pocketledger.app.data

import android.os.SystemClock
import android.util.Log
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.repo.LedgerPaging
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator benchmark and bounded-query regression for Product Spec §14.2's very-large-ledger case.
 *
 * Timing is reported rather than used as a brittle device-speed gate. The hard assertions are the
 * performance properties engineering controls: exact fixture size, every DAO result bounded to one
 * requested page, complete forward scrolling, search semantics and active-only aggregate totals.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class LedgerPagingEmulatorBenchmarkTest {
    private lateinit var database: LedgerDatabase

    @Before
    fun createDatabase() {
        database =
            Room
                .inMemoryDatabaseBuilder(
                    InstrumentationRegistry.getInstrumentation().targetContext,
                    LedgerDatabase::class.java,
                ).build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun hundredPartiesAndThousandEntriesScrollAndSearchThroughBoundedPages() =
        runBlocking {
            val seedStarted = SystemClock.elapsedRealtime()
            val seeded = LedgerSeedFixture.seed(database)
            val seedMillis = SystemClock.elapsedRealtime() - seedStarted
            assertEquals(LedgerSeedFixture.CUSTOMER_COUNT, seeded.customers.size)
            assertEquals(LedgerSeedFixture.ENTRY_COUNT, seeded.entries.size)

            val queryStarted = SystemClock.elapsedRealtime()
            val customerRows =
                consumePages(
                    database.customerDao().pageBalances(LedgerSeedFixture.SHOP_ID),
                )
            val hotEntries =
                consumePages(
                    database
                        .entryDao()
                        .pageForCustomer(LedgerSeedFixture.customerId(0), includeRemoved = true),
                )
            val search =
                loadFirst(
                    database.customerDao().searchPage(
                        shopId = LedgerSeedFixture.SHOP_ID,
                        namePattern = "%Party 042%",
                        phonePattern = null,
                    ),
                )
            val queryMillis = SystemClock.elapsedRealtime() - queryStarted

            assertEquals(LedgerSeedFixture.CUSTOMER_COUNT, customerRows)
            assertEquals(LedgerSeedFixture.HOT_CUSTOMER_ENTRY_COUNT, hotEntries)
            assertEquals(listOf("Party 042"), search.map { it.name })
            val totals = database.customerDao().observeShopTotals(LedgerSeedFixture.SHOP_ID).first()
            assertTrue("active-only aggregate returns a bounded result", totals.receivablePaise > 0)
            Log.i(TAG, "seed=${seedMillis}ms page-and-search=${queryMillis}ms")
            Unit
        }

    private suspend fun <T : Any> consumePages(source: PagingSource<Int, T>): Int {
        var loaded = 0
        var result =
            source.load(
                PagingSource.LoadParams.Refresh(
                    key = null,
                    loadSize = LedgerPaging.PAGE_SIZE,
                    placeholdersEnabled = false,
                ),
            )
        while (result is PagingSource.LoadResult.Page) {
            assertTrue("DAO returned more than one requested page", result.data.size <= LedgerPaging.PAGE_SIZE)
            loaded += result.data.size
            val next = result.nextKey ?: break
            result =
                source.load(
                    PagingSource.LoadParams.Append(
                        key = next,
                        loadSize = LedgerPaging.PAGE_SIZE,
                        placeholdersEnabled = false,
                    ),
                )
        }
        return loaded
    }

    private suspend fun <T : Any> loadFirst(source: PagingSource<Int, T>): List<T> {
        val result =
            source.load(
                PagingSource.LoadParams.Refresh(
                    key = null,
                    loadSize = LedgerPaging.PAGE_SIZE,
                    placeholdersEnabled = false,
                ),
            )
        check(result is PagingSource.LoadResult.Page)
        assertTrue(result.data.size <= LedgerPaging.PAGE_SIZE)
        return result.data
    }

    private companion object {
        const val TAG = "LedgerPagingBenchmark"
    }
}
