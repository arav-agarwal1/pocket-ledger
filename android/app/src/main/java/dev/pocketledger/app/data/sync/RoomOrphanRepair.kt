package dev.pocketledger.app.data.sync

import android.util.Log
import androidx.room.withTransaction
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.outbox.DeleteCustomerPayload
import dev.pocketledger.app.data.local.outbox.DeleteEntryPayload
import dev.pocketledger.app.data.local.outbox.DeletePhotoPayload
import dev.pocketledger.app.data.local.outbox.OutboxPayload
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.local.outbox.SupersedeEntryPayload
import dev.pocketledger.app.data.local.outbox.UploadPhotoPayload
import dev.pocketledger.app.data.local.outbox.UpsertAccountProfilePayload
import dev.pocketledger.app.data.local.outbox.UpsertCustomerPayload
import dev.pocketledger.app.data.local.outbox.UpsertEntryPayload
import dev.pocketledger.app.data.local.outbox.UpsertShopPayload
import dev.pocketledger.app.data.repo.toUpsertPayload
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * §6's `missing_parent` remedy: **re-enqueue the parent ahead of the orphan** rather than retrying
 * the orphan on its own.
 *
 * The client is not guessing here. A `missing_parent` rejection means the server has no row for
 * something this op references — and this device still holds that row locally, because it wrote it.
 * So the fix is available on the phone: send the parent again, in front of the child, and the next
 * push resolves the cause instead of re-asking the same unanswerable question five times.
 *
 * This is what turns §6's drop into a last resort.
 *
 * ### What "the parent" is, per op
 *
 * | Op | What was missing | What is re-enqueued |
 * |---|---|---|
 * | `upsert_entry` | its customer | `upsert_customer` |
 * | `delete_entry`, `supersede_entry` | the entry itself | `upsert_entry` |
 * | `delete_customer` | the customer himself | `upsert_customer` |
 * | `upsert_customer` | its shop | `upsert_shop` |
 * | `upsert_shop` | nothing — the server creates a shop it has not seen | — |
 *
 * ### Why the orphan is deleted and re-inserted rather than left where it is
 *
 * `outbox.id` is an autoincrement, and it *is* the delivery order (D5). There is no id below an
 * existing row's, so "ahead of" can only be expressed by moving the orphan behind the parent —
 * which means both rows go to the tail, in order, inside one transaction. The orphan's attempt
 * count rides along, because that count is the five-strike counter and resetting it here would make
 * the drop unreachable.
 *
 * Moving the orphan behind ops that were queued after it is safe: the only ordering constraint the
 * protocol has is parent-before-child, and that is precisely what this restores.
 */
@Singleton
class RoomOrphanRepair
    @Inject
    constructor(
        private val database: LedgerDatabase,
        private val outboxDao: OutboxDao,
        private val outboxWriter: OutboxWriter,
        private val shopDao: ShopDao,
        private val customerDao: CustomerDao,
        private val entryDao: EntryDao,
    ) : OrphanRepair {
        override suspend fun enqueueParentAhead(
            row: OutboxEntity,
            payload: OutboxPayload,
            attempts: Int,
        ): Boolean {
            val parent = parentPayload(payload) ?: return false

            database.withTransaction {
                // Not through `LedgerWriter`, deliberately: that path exists so a ledger write and
                // its op commit together, and nothing here writes a ledger row. This moves ops that
                // already exist, and it needs to preserve an attempt count that `enqueue` cannot.
                outboxDao.deleteByIds(listOf(row.id))
                outboxDao.insert(outboxWriter.rowFor(parent))
                outboxDao.insert(outboxWriter.rowFor(payload, attempts = attempts))
            }
            Log.i(TAG, "re-queued the parent of ${row.op} ahead of it (attempt $attempts)")
            return true
        }

        private suspend fun parentPayload(payload: OutboxPayload): OutboxPayload? =
            when (payload) {
                is UpsertEntryPayload -> customerPayload(payload.customerId, payload.clientTs)
                is DeleteEntryPayload -> entryPayload(payload.id)
                is SupersedeEntryPayload -> entryPayload(payload.id)
                is DeleteCustomerPayload -> customerPayload(payload.id, payload.clientTs)
                is UpsertCustomerPayload -> shopPayload(payload.shopId, payload.clientTs)
                // The server creates a shop whose id it has not seen, so this op has no parent that
                // can be missing.
                is UpsertShopPayload -> null
                // The account is created by `bootstrap/create` before any op can be written, and
                // the server checks this op's id against the bearer rather than looking a row up.
                // `missing_parent` is therefore unreachable for it — a rejection here would be
                // `validation_failed`, which §6 does not retry.
                is UpsertAccountProfilePayload -> null
                // §9's ops never reach this path: they are not pushed in a batch, so they are never
                // answered with `missing_parent`. `PhotoOutboxOps` gates an upload on its shop
                // having synced instead — the same problem, solved before the request rather than
                // after the rejection.
                is UploadPhotoPayload, is DeletePhotoPayload -> null
            }

        private suspend fun customerPayload(
            customerId: String,
            clientTs: String,
        ): OutboxPayload? = customerDao.find(customerId)?.toUpsertPayload(clientTs.toInstant())

        /**
         * The entry as it stands locally, stamped with its own `client_created_at`.
         *
         * That is the timestamp the merchant's write actually carried (invariant 8, D7), so a
         * rebuilt op is the same op rather than a fresh one dated today — which matters because
         * §7.5's clock check reads exactly this field.
         */
        private suspend fun entryPayload(entryId: String): OutboxPayload? =
            entryDao.find(entryId)?.let { it.toUpsertPayload(it.clientCreatedAt) }

        private suspend fun shopPayload(
            shopId: String,
            clientTs: String,
        ): OutboxPayload? = shopDao.find(shopId)?.toUpsertPayload(clientTs.toInstant())

        /** The orphan's own `client_ts` stands in for a parent whose local row carries none —
         * `created_at` is null on anything written offline, and §14's format is what is on disk. */
        private fun String.toInstant(): Instant = runCatching { Instant.parse(this) }.getOrDefault(Instant.EPOCH)

        private companion object {
            const val TAG = "Sync"
        }
    }
