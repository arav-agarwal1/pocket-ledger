package dev.pocketledger.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import kotlinx.coroutines.flow.Flow

/** `docs/SPEC.md` §2's `shop`. Active shops only on screen; a removed one keeps its khata (§7.1, D3). */
@Dao
interface ShopDao {
    @Query("SELECT * FROM shop WHERE status = 'active' ORDER BY created_at ASC, name ASC")
    fun observeActive(): Flow<List<ShopEntity>>

    @Query("SELECT * FROM shop WHERE id = :shopId")
    fun observe(shopId: String): Flow<ShopEntity?>

    @Query("SELECT * FROM shop WHERE id = :shopId")
    suspend fun find(shopId: String): ShopEntity?

    /** The initial local shop — §4.2 inserts exactly one and it is the oldest. */
    @Query("SELECT id FROM shop WHERE status = 'active' ORDER BY created_at ASC, id ASC LIMIT 1")
    suspend fun firstActiveId(): String?

    /**
     * Every shop, deleted ones included — what `/sync/pull` walks.
     *
     * Not filtered to active: invariant 12 syncs deleted rows too, and a shop the merchant removed
     * still has to come back on a new phone with its khata intact.
     */
    @Query("SELECT id FROM shop ORDER BY created_at ASC, id ASC")
    suspend fun allIds(): List<String>

    @Upsert
    suspend fun upsert(shop: ShopEntity)

    @Upsert
    suspend fun upsertAll(shops: List<ShopEntity>)
}

/**
 * §2's `account`, mirrored locally so a cold start with no network still knows whose khata this is.
 *
 * Phase 2 deliberately persisted nothing but the device token and re-read identity from
 * `session/validate` on every launch. That was correct while there was no local database; it is not
 * enough for phase 3, whose gate is that the app works with no backend at all.
 */
@Dao
interface AccountDao {
    @Query("SELECT * FROM account LIMIT 1")
    fun observe(): Flow<AccountEntity?>

    @Query("SELECT * FROM account LIMIT 1")
    suspend fun find(): AccountEntity?

    @Upsert
    suspend fun upsert(account: AccountEntity)

    /** Server-owned field filled when a provisional local account links (§4.2). */
    @Query("UPDATE account SET referral_code = :referralCode WHERE id = :accountId")
    suspend fun setReferralCode(
        accountId: String,
        referralCode: String,
    )

    /**
     * The two columns `upsert_account_profile` writes, and only those two.
     *
     * Not an `@Upsert` of the whole row: every other column here is server-owned — `referral_code`,
     * `phone_verified_at`, `status` — and a full-row write from a screen would hand the settings
     * form the ability to overwrite identity state it never read. §3.4 gives the op two fields; so
     * does this.
     */
    @Query("UPDATE account SET owner_name = :ownerName, locale = :locale WHERE id = :accountId")
    suspend fun updateProfile(
        accountId: String,
        ownerName: String?,
        locale: String,
    )
}

/**
 * §2: *"`app_state` holds `locale`, `active_shop_id`, `onboarding_complete`,
 * `clock_warning_shown_at`."*
 *
 * A key-value table rather than four columns, because that is what §2 declares and because the four
 * keys have nothing in common but their lifetime — invariant 12 lists `app_state` as device
 * mechanics, correctly lost on a device change.
 */
@Dao
interface AppStateDao {
    @Query("SELECT value FROM app_state WHERE key = :key")
    fun observe(key: String): Flow<String?>

    @Query("SELECT value FROM app_state WHERE key = :key")
    suspend fun find(key: String): String?

    @Upsert
    suspend fun upsert(state: AppStateEntity)
}
