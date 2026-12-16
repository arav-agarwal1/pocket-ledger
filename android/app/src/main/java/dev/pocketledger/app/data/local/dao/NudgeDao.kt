package dev.pocketledger.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import dev.pocketledger.app.data.local.entity.NudgeStateEntity
import dev.pocketledger.app.domain.NudgePolicy
import dev.pocketledger.app.domain.NudgeRecord
import dev.pocketledger.app.domain.NudgeTrigger

/**
 * The local-only §13 state and its atomic claim.
 *
 * Eligibility is calculated outside Room from the injected clock and ledger anchors. The caps are
 * checked again inside this transaction so two resumed collectors cannot consume the same trigger
 * or put two nudges inside the three-day window.
 */
@Dao
abstract class NudgeDao {
    @Query("SELECT * FROM nudge_state ORDER BY key")
    abstract suspend fun all(): List<NudgeStateEntity>

    @Upsert
    protected abstract suspend fun upsert(state: NudgeStateEntity)

    @Transaction
    open suspend fun claim(
        trigger: NudgeTrigger,
        shownAt: Long,
    ): Boolean {
        val records = all().map(NudgeStateEntity::record)
        if (!NudgePolicy.canClaim(trigger, shownAt, records)) return false
        upsert(
            NudgeStateEntity(
                key = trigger.wire,
                lastShownAt = shownAt,
                shownCount = 1,
            ),
        )
        return true
    }

    @Transaction
    open suspend fun disablePermanently() {
        if (all().any { it.key == NudgePolicy.DISABLED_KEY && it.shownCount > 0 }) return
        upsert(NudgeStateEntity(key = NudgePolicy.DISABLED_KEY, shownCount = 1))
    }
}

internal fun NudgeStateEntity.record(): NudgeRecord =
    NudgeRecord(
        key = key,
        lastShownAt = lastShownAt,
        shownCount = shownCount,
    )
