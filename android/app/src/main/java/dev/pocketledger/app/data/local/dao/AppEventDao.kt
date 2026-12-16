package dev.pocketledger.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import dev.pocketledger.app.data.local.entity.AppEventEntity

/**
 * §10's local event queue.
 *
 * **Phase 9 owns this pipeline** — batching, `POST /v1/events`, the three-attempt drop. Phase 4
 * writes exactly one event and reads none: `sync_failed`, on the path where an op is dropped after
 * five `missing_parent` rejections.
 *
 * That one exception is deliberate. A dropped op
 * leaves a row on the phone that the server will never hold, and the requirement is that the state
 * be *measurable* rather than silent. The chip makes it visible on the device; this makes it
 * countable once phase 9 drains the queue. Writing the event later would mean not knowing how often
 * the condition fires in the field, which is the only number that says whether it matters.
 */
@Dao
interface AppEventDao {
    @Insert
    suspend fun insert(event: AppEventEntity): Long

    @Query("SELECT * FROM app_event ORDER BY id ASC LIMIT :limit")
    suspend fun take(limit: Int): List<AppEventEntity>

    @Query("DELETE FROM app_event WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM app_event")
    suspend fun deleteAll()

    @Query("UPDATE app_event SET attempts = attempts + 1 WHERE id IN (:ids)")
    suspend fun incrementAttempts(ids: List<Long>)

    @Query("DELETE FROM app_event WHERE attempts >= :maxAttempts")
    suspend fun deleteExhausted(maxAttempts: Int = MAX_ATTEMPTS)

    @Query("SELECT COUNT(*) FROM app_event")
    suspend fun count(): Int

    companion object {
        const val MAX_ATTEMPTS = 3
    }
}
