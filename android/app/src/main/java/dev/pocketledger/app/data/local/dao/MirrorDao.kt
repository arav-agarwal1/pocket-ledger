package dev.pocketledger.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import dev.pocketledger.app.data.repo.AppState

/**
 * Empties the local mirror when this device's identity changes — `docs/SPEC.md` §2 and §4.4.
 *
 * **This is not a hard delete and invariant 3 is not engaged.** Invariant 12 is explicit that local
 * SQLite is *"a mirror for speed and offline use, never the only copy"*: every row cleared here
 * belongs to an account that still holds it on the server, and still holds it after this runs.
 * Keeping the rows is the actual violation — account A's customers, entries and balances would
 * render inside account B's khata, in front of a merchant with no relationship to that ledger at
 * all, which is precisely what I6 and I8 exist to prevent.
 *
 * The one class of row that is *not* recoverable is an outbox op that never reached the server.
 * That is why the caller drains the queue first where it can, and refuses to run this at all where
 * it cannot — see `BootstrapCoordinator`. By the time this executes, the decision has been made.
 *
 * `nudge_state`, `locale` and `clock_warning_shown_at` survive deliberately: invariant 12 calls
 * `app_state` and `nudge_state` device mechanics, and none of the three says anything about *whose*
 * khata this is. `active_shop_id` does, and it goes.
 */
@Dao
abstract class MirrorDao {
    @Transaction
    open suspend fun clearForNewIdentity() {
        // Children before parents. No foreign keys are declared locally (phase 3), so this is for
        // the reader rather than the engine — the order a person would expect is the order that
        // stays correct if constraints are ever added.
        deleteEntries()
        deleteCustomers()
        deletePhotos()
        deleteShops()
        deleteAccount()
        deleteOutbox()
        deleteSyncState()
        deleteActiveShopKey()
        deleteOnboardingKey()
    }

    @Query("DELETE FROM entry")
    protected abstract suspend fun deleteEntries()

    @Query("DELETE FROM customer")
    protected abstract suspend fun deleteCustomers()

    @Query("DELETE FROM photo")
    protected abstract suspend fun deletePhotos()

    @Query("DELETE FROM shop")
    protected abstract suspend fun deleteShops()

    @Query("DELETE FROM account")
    protected abstract suspend fun deleteAccount()

    @Query("DELETE FROM outbox")
    protected abstract suspend fun deleteOutbox()

    @Query("DELETE FROM sync_state")
    protected abstract suspend fun deleteSyncState()

    @Query("DELETE FROM app_state WHERE key = '${AppState.ACTIVE_SHOP_ID}'")
    protected abstract suspend fun deleteActiveShopKey()

    /**
     * §13's `day_7` anchor belonged to the khata that just left this device.
     *
     * It goes for the same reason `active_shop_id` does: it says something about *whose* khata this
     * is. Keeping it would date a new merchant's onboarding to the previous owner's, which for a
     * "start fresh" on a sold handset means his first nudge fires immediately or never.
     */
    @Query("DELETE FROM app_state WHERE key = '${AppState.ONBOARDING_COMPLETE}'")
    protected abstract suspend fun deleteOnboardingKey()

    /**
     * §15.2: *"the app clears local storage and Block Store, then returns to bootstrap."*
     *
     * The same clear plus the owning-account key, which [clearForNewIdentity] deliberately leaves
     * behind because its caller writes the new owner in the next breath. Deletion has no next
     * owner: the merchant ends up at `bootstrap/create` with a fresh account, and a key naming the
     * khata he just deleted would make that mint look like an identity *change* rather than a first
     * one.
     */
    @Transaction
    open suspend fun clearAfterAccountDeletion() {
        clearForNewIdentity()
        deleteOwningAccountKey()
    }

    @Query("DELETE FROM app_state WHERE key = '${AppState.OWNING_ACCOUNT_ID}'")
    protected abstract suspend fun deleteOwningAccountKey()

    /** Everything queued, dead-lettered ops included — the same count the sync chip reads. */
    @Query("SELECT COUNT(*) FROM outbox")
    abstract suspend fun queuedOpCount(): Int
}
