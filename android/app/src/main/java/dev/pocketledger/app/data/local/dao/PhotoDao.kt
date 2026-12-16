package dev.pocketledger.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.flow.Flow

/**
 * `docs/SPEC.md` §2's `photo`, and §9's slots.
 *
 * Like every other mirrored table, nothing here removes a row: a removal is a status change
 * (invariant 3), and §9's slot counting reads active rows only so that swapping one photo for
 * another works.
 *
 * `local_path` is this table's one departure from the server's shape. The server column is a
 * `MEDIUMBLOB`; here it is a path, because §9 stages pending bytes on the filesystem and caches
 * fetched ones there too. A null path means the row is known and the bytes are not on this device
 * yet — which is exactly the state a restored handset is in, and what makes §9's *"fetched lazily on
 * first display"* expressible.
 */
@Dao
interface PhotoDao {
    /** One slot's photos, for the screen that manages it. Active rows only. */
    @Query(
        """
        SELECT * FROM photo
        WHERE slot = :slot AND status = 'active'
          AND ((:shopId IS NULL AND shop_id IS NULL) OR shop_id = :shopId)
        ORDER BY created_at ASC, id ASC
        """,
    )
    fun observeSlot(
        slot: String,
        shopId: String?,
    ): Flow<List<PhotoEntity>>

    @Query("SELECT * FROM photo WHERE id = :photoId")
    suspend fun find(photoId: String): PhotoEntity?

    /** Everything active, for the manifest reconciliation after a restore. */
    @Query("SELECT * FROM photo WHERE status = 'active'")
    suspend fun allActive(): List<PhotoEntity>

    /** Every local file this device holds, so a mirror clear can delete the bytes too. */
    @Query("SELECT local_path FROM photo WHERE local_path IS NOT NULL")
    suspend fun allLocalPaths(): List<String>

    @Upsert
    suspend fun upsert(photo: PhotoEntity)

    @Upsert
    suspend fun upsertAll(photos: List<PhotoEntity>)

    /** Where the bytes are now, or null once they are gone from this device. */
    @Query("UPDATE photo SET local_path = :localPath WHERE id = :photoId")
    suspend fun setLocalPath(
        photoId: String,
        localPath: String?,
    )

    /** Invariant 3: a removal is a status change here too. */
    @Query("UPDATE photo SET status = :status WHERE id = :photoId")
    suspend fun setStatus(
        photoId: String,
        status: RecordStatus,
    )
}
