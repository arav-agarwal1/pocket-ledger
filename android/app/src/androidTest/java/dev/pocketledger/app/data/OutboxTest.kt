package dev.pocketledger.app.data

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.outbox.SyncOp
import dev.pocketledger.app.domain.model.Direction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The outbox guarantee phase 4 inherits.
 *
 * Phase 3 writes this table and nothing drains it, so these tests are the only thing standing
 * between a correct queue and a phase-4 pusher that sends the wrong ops in the wrong order. Two
 * properties matter and neither is visible from the app:
 *
 * 1. **Every merchant action produces its ops, and nothing else does.** A mirror write from the
 *    server must not enqueue.
 * 2. **The ops commit with the rows.** `docs/SPEC.md` §6 and D5 need insertion order, and an op that
 *    was lost between the row write and the enqueue is unrecoverable — a pushed row and a
 *    never-enqueued row are byte-for-byte identical, so nothing can reconcile them later.
 */
@RunWith(AndroidJUnit4::class)
class OutboxTest : LedgerTestBase() {
    /**
     * Read with raw SQL rather than through `OutboxDao`.
     *
     * `OutboxDao` is insert-only on purpose — §18 gives the reader, the batching and the backoff to
     * phase 4 — and adding a `selectAll` here so a test could call it would put a production method
     * in the app whose only caller is this file.
     */
    private fun queue(): List<OutboxEntity> =
        database.openHelper.readableDatabase.query("SELECT * FROM outbox ORDER BY id ASC").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        OutboxEntity(
                            id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                            op = cursor.getString(cursor.getColumnIndexOrThrow("op")),
                            payloadJson = cursor.getString(cursor.getColumnIndexOrThrow("payload_json")),
                            attempts = cursor.getInt(cursor.getColumnIndexOrThrow("attempts")),
                            nextRetryAt = cursor.getLong(cursor.getColumnIndexOrThrow("next_retry_at")),
                            createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
                        ),
                    )
                }
            }
        }

    private fun ops(): List<String> = queue().map { it.op }

    private fun OutboxEntity.field(name: String): String? =
        Json
            .parseToJsonElement(payloadJson)
            .jsonObject[name]
            ?.jsonPrimitive
            ?.contentOrNull

    @Test
    fun creatingACustomerEnqueuesExactlyOneUpsert() =
        runBlocking {
            val shop = seedShop()
            val customerId = customers.create(shop, "C", phoneE164 = null)

            assertEquals(listOf(SyncOp.UPSERT_CUSTOMER.wire), ops())
            assertEquals(customerId, queue().single().field("id"))
        }

    /**
     * D5's own example: *"a merchant working offline creates a customer and then an entry against
     * it — applying the entry first violates the foreign key."* The opening balance makes that
     * happen inside a single tap, which is the tightest version of the case.
     */
    @Test
    fun anOpeningBalanceEnqueuesTheCustomerBeforeTheEntry() =
        runBlocking {
            val shop = seedShop()
            customers.create(shop, "C", null, openingBalancePaise = rupees(400), openingBalanceDate = today)

            assertEquals(listOf(SyncOp.UPSERT_CUSTOMER.wire, SyncOp.UPSERT_ENTRY.wire), ops())
        }

    /** §7.1's edit is two ops, and the order is supersede-then-upsert. See `EntryRepository.edit`. */
    @Test
    fun editingAnEntryEnqueuesSupersedeThenUpsert() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            val entry = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            val replacement = entries.edit(entry, Direction.GIVEN, rupees(700), today, null, null)!!

            assertEquals(
                listOf(
                    SyncOp.UPSERT_CUSTOMER.wire,
                    SyncOp.UPSERT_ENTRY.wire,
                    SyncOp.SUPERSEDE_ENTRY.wire,
                    SyncOp.UPSERT_ENTRY.wire,
                ),
                ops(),
            )
            val written = queue()
            assertEquals(entry, written[2].field("id"))
            assertEquals(replacement, written[3].field("id"))
            assertEquals("the replacement carries the chain", entry, written[3].field("supersedes_id"))
        }

    @Test
    fun deletingAnEntryEnqueuesDeleteEntry() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            val entry = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            entries.delete(entry)

            assertEquals(SyncOp.DELETE_ENTRY.wire, ops().last())
            assertEquals(entry, queue().last().field("id"))
        }

    @Test
    fun deletingACustomerEnqueuesDeleteCustomerAndNothingForHisEntries() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)
            entries.create(customer, Direction.GIVEN, rupees(200), today, null, null)

            customers.delete(customer)

            // §3.4's `delete_customer` carries an id and a `client_ts` and nothing else. Inventing a
            // cascade here would put the client and the server in different states.
            assertEquals(listOf(SyncOp.DELETE_CUSTOMER.wire), ops().drop(3))
        }

    /** §7.1's reverse needs no op of its own: the new row is an ordinary `upsert_entry`. */
    @Test
    fun reversingAnEntryEnqueuesAPlainUpsert() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            val entry = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            val reversal = entries.reverse(entry)!!

            assertEquals(SyncOp.UPSERT_ENTRY.wire, ops().last())
            assertEquals(reversal, queue().last().field("id"))
            assertEquals("received", queue().last().field("direction"))
        }

    @Test
    fun renamingTheShopEnqueuesUpsertShop() =
        runBlocking {
            val shop = seedShop()
            shops.rename(shop, "Kirana", city = null)

            assertEquals(listOf(SyncOp.UPSERT_SHOP.wire), ops())
            assertEquals(shop, queue().single().field("id"))
        }

    /**
     * A mirror write is the server's own state coming back — the tail of a `/sync/pull`, not a local
     * change. Enqueueing one would send the server its own rows, bump `shop.version` for nothing,
     * and turn every cold start into a write once phase 4 exists.
     */
    @Test
    fun mirroringTheShopFromBootstrapEnqueuesNothing() =
        runBlocking {
            seedShop()
            assertTrue(ops().isEmpty())
        }

    @Test
    fun everyPayloadCarriesItsIdAndAClientTimestamp() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            val entry = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            entries.edit(entry, Direction.GIVEN, rupees(700), today, null, null)
            entries.delete(entry)

            queue().forEach { op ->
                assertTrue("${op.op} has no id", !op.field("id").isNullOrBlank())
                // §14: a UTC instant, ISO-8601 with Z.
                assertTrue("${op.op} has a bad client_ts", op.field("client_ts")?.endsWith("Z") == true)
            }
        }

    /**
     * §3.4's optional fields arrive as an explicit `null` rather than going missing. Clearing a
     * field and never having set one are different intentions, and an absent key cannot express the
     * first — a merchant deleting a customer's phone number must not have that op read as "leave it
     * alone".
     */
    @Test
    fun optionalFieldsAreWrittenAsExplicitNulls() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", phoneE164 = null)
            val payload = Json.parseToJsonElement(queue().single().payloadJson).jsonObject

            assertTrue("phone_e164 must be present as null", payload.containsKey("phone_e164"))
            assertNull(payload["phone_e164"]?.jsonPrimitive?.contentOrNull)

            entries.create(customer, Direction.GIVEN, rupees(500), today, note = null, noteSource = null)
            val entryPayload = Json.parseToJsonElement(queue().last().payloadJson).jsonObject
            listOf("note", "note_source", "supersedes_id").forEach {
                assertTrue("$it must be present as null", entryPayload.containsKey(it))
            }
        }

    /**
     * **The property the whole design rests on.** If the transaction rolls back, the entry and its op
     * go together — there is no state where the merchant's khata holds a row that will never be
     * pushed.
     */
    @Test
    fun aFailureRollsBackTheRowAndItsOpTogether() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            val opsBefore = ops()
            val entriesBefore = entryRows(customer, includeRemoved = true).size

            val failed =
                runCatching {
                    database.withTransaction {
                        entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)
                        error("crash between the write and the commit")
                    }
                }

            assertTrue(failed.isFailure)
            assertEquals("the entry rolled back", entriesBefore, entryRows(customer, true).size)
            assertEquals("its op rolled back with it", opsBefore, ops())
        }

    @Test
    fun idsAreMonotonicSoInsertionOrderSurvivesEqualTimestamps() =
        runBlocking {
            val customer = customers.create(seedShop(), "C", null)
            repeat(5) { entries.create(customer, Direction.GIVEN, rupees(10), today, null, null) }

            val ids = queue().map { it.id }
            assertEquals(ids.sorted(), ids)
            assertEquals(ids.distinct().size, ids.size)
            // The clock is fixed, so `created_at` is identical on every row — which is exactly why
            // §6's "outbox insertion order" has to mean the autoincrement id and not a timestamp.
            assertEquals(1, queue().map { it.createdAt }.distinct().size)
        }

    @Test
    fun freshOpsAreEligibleImmediatelyAndUnattempted() =
        runBlocking {
            customers.create(seedShop(), "C", null)
            val op = queue().single()

            assertEquals(0, op.attempts)
            assertEquals(0L, op.nextRetryAt)
        }
}
