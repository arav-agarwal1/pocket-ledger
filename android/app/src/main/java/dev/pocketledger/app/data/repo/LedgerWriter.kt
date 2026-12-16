package dev.pocketledger.app.data.repo

import androidx.room.withTransaction
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.outbox.OutboxPayload
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.sync.SyncTrigger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The only way a local ledger write happens, and the only way an op reaches the outbox.
 *
 * `docs/SPEC.md` §6 and D5 require `/sync/push` ops to arrive in outbox insertion order, which means
 * the enqueue has to happen where the write happens. Doing it afterwards — a second call, a later
 * sweep, a phase-4 addition — is not a weaker version of the same thing, it is a different thing:
 *
 * > A crash between the row write and the outbox insert loses the op with no trace. The row is on
 * > disk and correct, the merchant sees his entry on screen, and nothing will ever send it. No
 * > later phase can repair that, because a pushed row and a never-enqueued row are byte-for-byte
 * > identical — there is nothing to reconcile against.
 *
 * So the enqueue is a property of the write, and the property is atomicity. [transaction] is what
 * provides it: everything inside one call commits together or not at all.
 *
 * The shape is deliberate. [OutboxWriter.enqueue] is reachable only through [LedgerTransaction],
 * which can only be obtained inside [transaction], so there is no call site in the app that can
 * enqueue an op outside a transaction. That is a compile-time guarantee rather than a convention
 * for reviewers to remember.
 */
@Singleton
class LedgerWriter
    @Inject
    constructor(
        private val database: LedgerDatabase,
        private val outboxWriter: OutboxWriter,
        private val syncTrigger: SyncTrigger,
    ) {
        /**
         * Runs [block] as one transaction, then asks for a sync.
         *
         * §6's first trigger is *"every local write"*, and the request goes **after** the commit,
         * never inside it: a cycle started mid-transaction could read the outbox before the op it
         * is being started for is visible, and would then push an empty batch.
         *
         * [SyncTrigger.requestSync] returns immediately, so the merchant's save is never waiting on
         * a network call — invariant 1.
         */
        suspend fun <T> transaction(block: suspend LedgerTransaction.() -> T): T {
            val result =
                database.withTransaction {
                    LedgerTransaction(outboxWriter).block()
                }
            syncTrigger.requestSync()
            return result
        }
    }

/** A scope in which ledger rows and their sync ops commit together. Obtainable only from [LedgerWriter]. */
class LedgerTransaction internal constructor(
    private val outboxWriter: OutboxWriter,
) {
    /**
     * Queues one §3.4 op. Ordering within a transaction is insertion order, which is what D5 needs:
     * a customer written before an entry against it is enqueued before it too, so the server never
     * sees the child first.
     */
    suspend fun enqueue(payload: OutboxPayload) = outboxWriter.enqueue(payload)
}
