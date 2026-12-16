package dev.pocketledger.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.entity.SyncStateEntity
import kotlinx.coroutines.flow.Flow

/**
 * `docs/SPEC.md` §2's `outbox`, and §6's delivery order.
 *
 * **`ORDER BY id` is the only correct read of this table.** D5 and §6 require ops to be sent in
 * outbox insertion order — a merchant offline creates a customer and then an entry against him, and
 * applying the entry first violates the foreign key. `id` is a monotonic local sequence assigned by
 * SQLite, so two ops written in the same millisecond still have an order, and `created_at` cannot
 * reconstruct it.
 *
 * ### Dead-lettering, and why a dropped op is not a deleted row
 *
 * §6 drops an orphan op after 5 consecutive `missing_parent` rejections. "Drop" means **stop
 * sending** — The row stays, with [OutboxEntity.attempts] at
 * or above [MAX_ATTEMPTS], which is exactly the predicate [take] filters on. Keeping it costs one
 * row and buys two things: the divergence is countable on the device, and [observeCount] keeps the
 * sync chip off `backup_synced` while an op exists that will never be sent. A deleted row would
 * leave the merchant's ledger quietly out of step with the server with nothing on screen saying so.
 */
@Dao
interface OutboxDao {
    @Insert
    suspend fun insert(op: OutboxEntity): Long

    /**
     * The next batch, in insertion order, skipping dead-lettered ops.
     *
     * §6 caps a batch at 100. The cap is passed in rather than baked in here, so the batch size and
     * the attempt ceiling stay separate numbers.
     */
    @Query(
        """
        SELECT * FROM outbox
        WHERE attempts < :maxAttempts
        ORDER BY id ASC
        LIMIT :limit
        """,
    )
    suspend fun take(
        limit: Int,
        maxAttempts: Int = MAX_ATTEMPTS,
    ): List<OutboxEntity>

    /** Everything still eligible to send. Decides whether a cycle has anything to push. */
    @Query("SELECT COUNT(*) FROM outbox WHERE attempts < :maxAttempts")
    suspend fun countSendable(maxAttempts: Int = MAX_ATTEMPTS): Int

    /**
     * Every row, dead-lettered ones included — which is what the sync chip reads.
     *
     * A dropped op is unfinished business even though nothing will retry it, so the chip must not
     * read `backup_synced` while one is still on disk.
     */
    @Query("SELECT COUNT(*) FROM outbox")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox")
    suspend fun countAll(): Int

    /** Dead-lettered ops only: countable, and the thing the chip is refusing to call synced. */
    @Query("SELECT COUNT(*) FROM outbox WHERE attempts >= :maxAttempts")
    suspend fun countDropped(maxAttempts: Int = MAX_ATTEMPTS): Int

    /**
     * Every queued row of one op name, dead-lettered ones included.
     *
     * Phase 8's photo gate reads this. §9's uploads leave the `/sync/push` batch and therefore leave
     * §6's insertion-order guarantee with it, so before a photo goes up the client asks whether its
     * shop's `upsert_shop` is still sitting in this queue — a photo naming a shop the server has
     * never seen would be `missing_parent` in a transport with no `missing_parent` to answer with.
     *
     */
    @Query("SELECT * FROM outbox WHERE op = :op ORDER BY id ASC")
    suspend fun rowsForOp(op: String): List<OutboxEntity>

    @Query("DELETE FROM outbox WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    /** One more `missing_parent` against this op. At [MAX_ATTEMPTS] it stops being sent. */
    @Query("UPDATE outbox SET attempts = :attempts, next_retry_at = :nextRetryAt WHERE id = :id")
    suspend fun setAttempts(
        id: Long,
        attempts: Int,
        nextRetryAt: Long,
    )

    companion object {
        /**
         * §6: *"After 5 consecutive `missing_parent` rejections the client re-pulls the shop in full
         * and drops the orphan."*
         *
         * Counted against `missing_parent`, and against a `validation_failed` that can never come
         * good — never against a network failure, because a batch that did not reach the server says
         * nothing about the ops inside it.
         */
        const val MAX_ATTEMPTS = 5
    }
}

/** §6's pull cursor: *"The client stores the highest version seen in `sync_state`."* */
@Dao
interface SyncStateDao {
    @Query("SELECT last_version FROM sync_state WHERE shop_id = :shopId")
    suspend fun lastVersion(shopId: String): Long?

    @Upsert
    suspend fun upsert(state: SyncStateEntity)

    /**
     * §6's re-pull remedy, and the only thing that resets a cursor.
     *
     * Setting it to zero makes the next pull a full one. It does **not** clear a single local row:
     * the re-pull merges, and the sync design is explicit that it may never delete
     * a local row the server does not have — that row is precisely the one the remedy exists to
     * protect.
     */
    @Query("UPDATE sync_state SET last_version = 0 WHERE shop_id = :shopId")
    suspend fun resetCursor(shopId: String)
}
