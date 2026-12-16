package dev.pocketledger.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.entity.SyncStateEntity
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.local.outbox.UpsertEntryPayload
import dev.pocketledger.app.data.remote.dto.CustomerDto
import dev.pocketledger.app.data.remote.dto.EntryDto
import dev.pocketledger.app.data.remote.dto.PullResponseDto
import dev.pocketledger.app.data.remote.dto.ShopDto
import dev.pocketledger.app.data.sync.RoomOrphanRepair
import dev.pocketledger.app.data.sync.RoomPullApplier
import dev.pocketledger.app.domain.model.Direction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The parts of §6 that are only real against SQLite: the queue's order, the repair that reorders
 * it, and the pull that must merge rather than replace.
 *
 * `SyncEngineTest` covers the decision tree on the JVM with fakes. These cover what a fake would
 * happily get wrong — `ORDER BY id` after a delete-and-reinsert, an upsert that leaves unrelated
 * rows alone, and a page and its cursor committing together.
 */
@RunWith(AndroidJUnit4::class)
class SyncLocalTest : LedgerTestBase() {
    private val outboxWriter get() = OutboxWriter(database.outboxDao(), Json, clock)

    private fun repair() =
        RoomOrphanRepair(
            database = database,
            outboxDao = database.outboxDao(),
            outboxWriter = outboxWriter,
            shopDao = database.shopDao(),
            customerDao = database.customerDao(),
            entryDao = database.entryDao(),
        )

    private fun applier() =
        RoomPullApplier(
            database = database,
            shopDao = database.shopDao(),
            customerDao = database.customerDao(),
            entryDao = database.entryDao(),
            accountDao = database.accountDao(),
            syncStateDao = database.syncStateDao(),
        )

    private suspend fun queue(): List<OutboxEntity> = database.outboxDao().take(limit = 100, maxAttempts = Int.MAX_VALUE)

    // --- the queue (§6, D5) -----------------------------------------------------------------

    @Test
    fun takeReturnsOpsInInsertionOrder() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            repeat(3) { entries.create(customer, Direction.GIVEN, rupees(10), today, null, null) }

            val taken = database.outboxDao().take(limit = 100)

            assertEquals(taken.map { it.id }.sorted(), taken.map { it.id })
        }

    @Test
    fun takeStopsAtTheBatchCap() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            repeat(5) { entries.create(customer, Direction.GIVEN, rupees(10), today, null, null) }

            assertEquals(2, database.outboxDao().take(limit = 2).size)
        }

    /**
     * §6's drop, as the spec defines it: the op stops being **sent**. The
     * row is still there — countable, and enough to keep the chip off `backup_synced`.
     */
    @Test
    fun aDeadLetteredOpIsSkippedButNotDeleted() =
        runBlocking {
            customers.create(seedShop(), "C", null)
            val op = queue().single()
            database.outboxDao().setAttempts(op.id, OutboxDao.MAX_ATTEMPTS, nextRetryAt = 0)

            assertTrue(database.outboxDao().take(limit = 100).isEmpty())
            assertEquals(0, database.outboxDao().countSendable())
            assertEquals(1, database.outboxDao().countAll())
            assertEquals(1, database.outboxDao().countDropped())
            assertEquals(1, database.outboxDao().observeCount().first())
        }

    // --- repair (§6) ------------------------------------------------------------------------------

    /**
     * The repair's whole point: after it, the parent is **in front of** the orphan in `ORDER BY id`,
     * which is the order §6 sends them in. An implementation that left the orphan where it was would
     * pass every JVM assertion about which rows exist and still fail here.
     */
    @Test
    fun repairPutsTheParentAheadOfTheOrphan() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "Ramesh", null)
            val entryId = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            // Drop the two ops the writes produced; what is left is the orphan alone, which is the
            // state the server's `missing_parent` describes.
            database.outboxDao().deleteByIds(queue().map { it.id })
            val orphanPayload =
                UpsertEntryPayload(
                    id = entryId,
                    clientTs = "2026-07-27T09:30:00Z",
                    customerId = customer,
                    shopId = shop,
                    direction = "given",
                    amountPaise = rupees(500),
                    entryDate = today.toString(),
                    note = null,
                    noteSource = null,
                    kind = "normal",
                    supersedesId = null,
                )
            database.outboxDao().insert(outboxWriter.rowFor(orphanPayload, attempts = 1))
            val orphan = queue().single()

            val repaired = repair().enqueueParentAhead(orphan, orphanPayload, attempts = 2)

            assertTrue(repaired)
            val after = queue()
            assertEquals(listOf("upsert_customer", "upsert_entry"), after.map { it.op })
            assertTrue("the parent must sort first", after[0].id < after[1].id)
            assertEquals("the strike count rides along", 2, after[1].attempts)
            assertEquals("the parent starts fresh", 0, after[0].attempts)
        }

    @Test
    fun repairDeclinesWhenTheParentIsNotOnThisDeviceEither() =
        runBlocking {
            val shop = seedShop()
            val payload =
                UpsertEntryPayload(
                    id = "missing-entry",
                    clientTs = "2026-07-27T09:30:00Z",
                    customerId = "customer-nobody-has",
                    shopId = shop,
                    direction = "given",
                    amountPaise = rupees(100),
                    entryDate = today.toString(),
                    note = null,
                    noteSource = null,
                    kind = "normal",
                    supersedesId = null,
                )
            database.outboxDao().insert(outboxWriter.rowFor(payload))
            val orphan = queue().single()

            assertEquals(false, repair().enqueueParentAhead(orphan, payload, attempts = 1))
            assertEquals(1, queue().size)
        }

    // --- the pull merges (§6) ---------------------------------------------------------------------

    /**
     * **The row this whole decision exists to protect.**
     *
     * A full re-pull is `since_version = 0`, and the server's answer cannot mention a row it has
     * never received. If applying that answer replaced the shop's local rows, the merchant's
     * un-pushed entry would disappear — which is a hard delete, and invariant 3 has no exception for
     * this path.
     */
    @Test
    fun aFullPullNeverRemovesALocalRowTheServerDoesNotHave() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "Ramesh", null)
            val unpushed = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!

            applier().apply(
                PullResponseDto(
                    shop = ShopDto(id = shop, name = "Kirana", version = 3),
                    customers = emptyList(),
                    entries = emptyList(),
                    version = 3,
                    hasMore = false,
                ),
            )

            assertNotNull("the un-pushed entry survives", database.entryDao().find(unpushed))
            assertNotNull("so does its customer", database.customerDao().find(customer))
            assertEquals("and the shop still updates", "Kirana", database.shopDao().find(shop)!!.name)
        }

    @Test
    fun aPulledPageIsUpsertedWithItsServerAssignedFields() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "Ramesh", null)
            val entryId = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!

            applier().apply(
                PullResponseDto(
                    shop = ShopDto(id = shop, name = "", version = 2),
                    customers =
                        listOf(
                            CustomerDto(
                                id = customer,
                                shopId = shop,
                                name = "Ramesh",
                                version = 1,
                                createdAt = "2026-07-27T09:31:00Z",
                                updatedAt = "2026-07-27T09:31:00Z",
                            ),
                        ),
                    entries =
                        listOf(
                            EntryDto(
                                id = entryId,
                                customerId = customer,
                                shopId = shop,
                                direction = "given",
                                amountPaise = rupees(500),
                                entryDate = today.toString(),
                                version = 2,
                                clientCreatedAt = "2026-07-27T09:30:00Z",
                                createdAt = "2026-07-27T09:31:00Z",
                                updatedAt = "2026-07-27T09:31:00Z",
                            ),
                        ),
                    version = 2,
                    hasMore = false,
                ),
            )

            // Invariant 8: `created_at` is the server's, and this is where the device learns it.
            val stored = database.entryDao().find(entryId)!!
            assertEquals(2L, stored.version)
            assertNotNull(stored.createdAt)
            assertEquals(1L, database.customerDao().find(customer)!!.version)
        }

    /** Invariant 12: the record comes back whole, deletions and edit chains included. */
    @Test
    fun deletedAndSupersededRowsArriveFromTheServer() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "Ramesh", null)
            val server = { id: String, status: String, supersedes: String? ->
                EntryDto(
                    id = id,
                    customerId = customer,
                    shopId = shop,
                    direction = "given",
                    amountPaise = rupees(100),
                    entryDate = today.toString(),
                    status = status,
                    supersedesId = supersedes,
                    version = 1,
                    clientCreatedAt = "2026-07-27T09:30:00Z",
                )
            }

            applier().apply(
                PullResponseDto(
                    shop = ShopDto(id = shop, name = ""),
                    entries =
                        listOf(
                            server("e-old", "superseded", null),
                            server("e-new", "active", "e-old"),
                            server("e-gone", "deleted", null),
                        ),
                    version = 4,
                ),
            )

            val dao = database.entryDao()
            assertEquals("superseded", dao.find("e-old")!!.status.wire)
            assertEquals("e-old", dao.find("e-new")!!.supersedesId)
            assertEquals("deleted", dao.find("e-gone")!!.status.wire)
        }

    @Test
    fun theCursorIsWrittenWithThePage() =
        runBlocking {
            val shop = seedShop()

            applier().apply(PullResponseDto(shop = ShopDto(id = shop, name = ""), version = 7))

            assertEquals(7L, database.syncStateDao().lastVersion(shop))
        }

    @Test
    fun resettingTheCursorMakesTheNextPullAFullOne() =
        runBlocking {
            val shop = seedShop()
            database.syncStateDao().upsert(SyncStateEntity(shop, 12))

            database.syncStateDao().resetCursor(shop)

            assertEquals(0L, database.syncStateDao().lastVersion(shop))
        }
}
