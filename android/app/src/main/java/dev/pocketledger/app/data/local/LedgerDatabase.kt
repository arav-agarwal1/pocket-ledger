package dev.pocketledger.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.AppEventDao
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.dao.MirrorDao
import dev.pocketledger.app.data.local.dao.NudgeDao
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.dao.PhotoDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.data.local.dao.SyncStateDao
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.AppEventEntity
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.NudgeStateEntity
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.entity.PhotoEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.local.entity.SyncStateEntity

/**
 * The local ledger — D1's *"Local SQLite is the UI source of truth"* and invariant 1's *"the app
 * never blocks on network"*, both made concrete.
 *
 * **Version 1 declares the complete local schema of `docs/SPEC.md` §2, not only what phase 3
 * writes.** Ten tables ship here; phase 3 reads and writes six of them. `photo` belongs to phase 8,
 * `app_event` to phase 9, `sync_state` to phase 4 and `nudge_state` to phase 9, and every one of
 * them exists now so that those phases add a *reader* rather than a *migration*.
 *
 * That is worth being explicit about. Version 1 has not shipped, so defining it complete costs
 * nothing today and removes three migrations later — and a migration on this database is not an
 * ordinary one. It runs over the merchant's khata, on a phone, with no operator watching, and if it
 * fails the only copy on that device is the one it just broke. The cheapest migration is the one
 * that never has to be written.
 *
 * Three of §2's server tables are deliberately **absent**: `device`, `otp_challenge` and
 * `attribution`. Invariant 12 lists what a destroyed phone gets back — shops, customers, entries,
 * photos and the account profile — and none of those three is on it. `device` and `otp_challenge`
 * are server-side identity mechanics the client never queries, and D11 makes `attribution` an
 * isolated table that must never join to ledger data; mirroring it onto the device would put an
 * advertising identifier in the same file as the ledger, which is the one place D11 exists to keep
 * it out of.
 */
@Database(
    entities = [
        // Mirrored (invariant 12) — these come back when a merchant signs in on a new phone.
        AccountEntity::class,
        ShopEntity::class,
        CustomerEntity::class,
        EntryEntity::class,
        PhotoEntity::class,
        // Device mechanics (invariant 12) — correctly lost on a device change.
        OutboxEntity::class,
        SyncStateEntity::class,
        NudgeStateEntity::class,
        AppStateEntity::class,
        AppEventEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao

    abstract fun shopDao(): ShopDao

    abstract fun customerDao(): CustomerDao

    abstract fun entryDao(): EntryDao

    abstract fun outboxDao(): OutboxDao

    /**
     * Phase 8's photos — §9.
     *
     * The table shipped at version 1 for exactly this reason: adding the DAO is a compile-time
     * change and the merchant's database is untouched. Phase 3's note above turned out to be worth
     * the two lines it cost.
     */
    abstract fun photoDao(): PhotoDao

    /** Phase 4's pull cursor. The table shipped at version 1 so this is a reader, not a migration. */
    abstract fun syncStateDao(): SyncStateDao

    abstract fun appStateDao(): AppStateDao

    abstract fun nudgeDao(): NudgeDao

    /** Phase 5's identity change — §4.4. */
    abstract fun mirrorDao(): MirrorDao

    /** Phase 4 writes one event on it — `sync_failed`. The pipeline is phase 9's. */
    abstract fun appEventDao(): AppEventDao

    companion object {
        const val NAME = "ledger.db"
    }
}
