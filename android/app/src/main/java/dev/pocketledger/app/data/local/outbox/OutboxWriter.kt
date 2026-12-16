package dev.pocketledger.app.data.local.outbox

import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.entity.OutboxEntity
import kotlinx.serialization.json.Json
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns a typed payload into an `outbox` row.
 *
 * **Every caller must already be inside a `LedgerDatabase.withTransaction { }` that also contains
 * the ledger write the op describes.** That is not a convention, it is the reason the outbox is
 * built in phase 3 rather than phase 4:
 *
 * > A crash between the entity write and the outbox insert loses the op with no trace, and no later
 * > phase can repair it. The row is on disk and correct, the merchant sees it on his screen, and
 * > nothing will ever send it to the server. There is no reconciliation pass that can find it,
 * > because a synced row and an un-enqueued row are byte-for-byte identical.
 *
 * Enqueueing is therefore a property of the write, not a call added afterwards, and the only thing
 * that makes it one is a shared transaction. `LedgerWriter` is where that transaction is opened;
 * nothing else in the app should insert into `outbox`.
 *
 * The op name is derived from the payload's type rather than passed in, so the two cannot disagree
 * — an `upsert_entry` row can only ever carry an [UpsertEntryPayload].
 */
@Singleton
class OutboxWriter
    @Inject
    constructor(
        private val outboxDao: OutboxDao,
        private val json: Json,
        private val clock: Clock,
    ) {
        suspend fun enqueue(payload: OutboxPayload) {
            outboxDao.insert(rowFor(payload))
        }

        /**
         * The row an op would be, without inserting it.
         *
         * Phase 4's orphan repair re-enqueues an op that already exists — §6's *"re-enqueue the
         * parent ahead of the orphan"* — and it has to preserve that op's attempt count, which
         * [enqueue] cannot do because a freshly written op has made no attempts. Both paths build
         * the row here so the op name and the payload type are derived in exactly one place.
         */
        fun rowFor(
            payload: OutboxPayload,
            attempts: Int = 0,
        ): OutboxEntity {
            val op: SyncOp
            val encoded: String
            when (payload) {
                is UpsertShopPayload -> {
                    op = SyncOp.UPSERT_SHOP
                    encoded = json.encodeToString(payload)
                }

                is UpsertCustomerPayload -> {
                    op = SyncOp.UPSERT_CUSTOMER
                    encoded = json.encodeToString(payload)
                }

                is UpsertEntryPayload -> {
                    op = SyncOp.UPSERT_ENTRY
                    encoded = json.encodeToString(payload)
                }

                is DeleteCustomerPayload -> {
                    op = SyncOp.DELETE_CUSTOMER
                    encoded = json.encodeToString(payload)
                }

                is DeleteEntryPayload -> {
                    op = SyncOp.DELETE_ENTRY
                    encoded = json.encodeToString(payload)
                }

                is SupersedeEntryPayload -> {
                    op = SyncOp.SUPERSEDE_ENTRY
                    encoded = json.encodeToString(payload)
                }

                is UpsertAccountProfilePayload -> {
                    op = SyncOp.UPSERT_ACCOUNT_PROFILE
                    encoded = json.encodeToString(payload)
                }

                // §9's two. They share this queue and not the `/sync/push` request — the row is a
                // pointer to a staged file and `PhotoOutboxOps` dispatches it to the photo
                // endpoints.
                is UploadPhotoPayload -> {
                    op = SyncOp.UPLOAD_PHOTO
                    encoded = json.encodeToString(payload)
                }

                is DeletePhotoPayload -> {
                    op = SyncOp.DELETE_PHOTO
                    encoded = json.encodeToString(payload)
                }
            }

            return OutboxEntity(
                op = op.wire,
                payloadJson = encoded,
                attempts = attempts,
                // 0 means "eligible now", which is what a freshly written op is. §6's backoff is
                // scheduled for the cycle, not per op — a failed batch means the network failed,
                // not that these hundred ops each need their own timer.
                nextRetryAt = 0,
                createdAt = clock.millis(),
            )
        }
    }
