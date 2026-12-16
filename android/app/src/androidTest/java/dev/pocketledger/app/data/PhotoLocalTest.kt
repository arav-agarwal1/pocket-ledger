package dev.pocketledger.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.domain.PhotoSlot
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * `docs/SPEC.md` §9's `photo` table, against real SQLite.
 *
 * The scoping is the reason this is a device test rather than a JVM one. §9 counts `owner` per
 * account and the other three per shop, and the query expresses that as
 * `(:shopId IS NULL AND shop_id IS NULL) OR shop_id = :shopId` — a three-valued-logic condition that
 * a fake DAO would get right by accident and SQLite gets right by rule.
 */
@RunWith(AndroidJUnit4::class)
class PhotoLocalTest : LedgerTestBase() {
    private fun photo(
        id: String,
        slot: PhotoSlot,
        shopId: String? = SHOP_ID,
        status: RecordStatus = RecordStatus.ACTIVE,
        localPath: String? = null,
    ) = PhotoEntity(
        id = id,
        accountId = ACCOUNT_ID,
        shopId = shopId,
        slot = slot.wire,
        byteSize = 1_024,
        status = status,
        localPath = localPath,
        createdAt = Instant.parse("2026-07-27T09:00:00Z"),
    )

    @Test
    fun a_shop_slot_lists_only_that_shops_photos() =
        runTest {
            seedShop()
            val dao = database.photoDao()
            dao.upsertAll(
                listOf(
                    photo("p1", PhotoSlot.NAMEBOARD),
                    photo("p2", PhotoSlot.NAMEBOARD, shopId = "other-shop"),
                    photo("p3", PhotoSlot.INSIDE),
                ),
            )

            val nameboard = dao.observeSlot(PhotoSlot.NAMEBOARD.wire, SHOP_ID).first()

            assertEquals(listOf("p1"), nameboard.map { it.id })
        }

    @Test
    fun the_owner_slot_is_scoped_to_a_null_shop() =
        runTest {
            seedShop()
            val dao = database.photoDao()
            dao.upsertAll(
                listOf(
                    photo("owner", PhotoSlot.OWNER, shopId = null),
                    photo("board", PhotoSlot.NAMEBOARD),
                ),
            )

            // §2 makes `photo.shop_id` nullable for exactly this, and `= NULL` never matches in SQL
            // — the query has to say `IS NULL`, which is what this asserts.
            val owner = dao.observeSlot(PhotoSlot.OWNER.wire, null).first()

            assertEquals(listOf("owner"), owner.map { it.id })
        }

    @Test
    fun a_removed_photo_leaves_the_slot_and_keeps_its_row() =
        runTest {
            seedShop()
            val dao = database.photoDao()
            dao.upsert(photo("p1", PhotoSlot.INVENTORY))

            dao.setStatus("p1", RecordStatus.DELETED)

            assertTrue(dao.observeSlot(PhotoSlot.INVENTORY.wire, SHOP_ID).first().isEmpty())
            // Invariant 3: the row is retained. §15.4's purge is the only thing that removes it.
            assertNotNull(dao.find("p1"))
            assertEquals(RecordStatus.DELETED, dao.find("p1")?.status)
        }

    @Test
    fun a_photo_with_no_local_bytes_is_a_row_waiting_to_be_fetched() =
        runTest {
            seedShop()
            val dao = database.photoDao()
            // §9's restore: the manifest lands first and the bytes follow on first display.
            dao.upsert(photo("p1", PhotoSlot.NAMEBOARD, localPath = null))

            assertNull(dao.find("p1")?.localPath)

            dao.setLocalPath("p1", "/data/photos/p1")

            assertEquals("/data/photos/p1", dao.find("p1")?.localPath)
            assertEquals(listOf("/data/photos/p1"), dao.allLocalPaths())
        }

    @Test
    fun the_manifest_merge_upserts_without_disturbing_a_local_only_row() =
        runTest {
            seedShop()
            val dao = database.photoDao()
            dao.upsert(photo("queued", PhotoSlot.INSIDE, localPath = "/data/pending/queued"))

            // The server's list, applied as an upsert — the 2026-07-27 rule: a merge never removes a
            // row the server did not send, and `queued` is exactly such a row.
            dao.upsertAll(listOf(photo("from-server", PhotoSlot.INSIDE)))

            val inside = dao.observeSlot(PhotoSlot.INSIDE.wire, SHOP_ID).first()
            assertEquals(setOf("queued", "from-server"), inside.map { it.id }.toSet())
            assertEquals("/data/pending/queued", dao.find("queued")?.localPath)
        }

    @Test
    fun active_rows_are_what_the_slot_count_sees() =
        runTest {
            seedShop()
            val dao = database.photoDao()
            dao.upsertAll(
                listOf(
                    photo("p1", PhotoSlot.NAMEBOARD),
                    photo("p2", PhotoSlot.NAMEBOARD, status = RecordStatus.DELETED),
                ),
            )

            // §9 allows two per slot. Counting the removed one would make "remove one, add another"
            // impossible on a screen whose whole job is swapping a photo out.
            assertEquals(1, dao.allActive().size)
        }
}
