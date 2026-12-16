package dev.pocketledger.app.data.repo

import androidx.room.withTransaction
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.dao.MirrorDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.remote.dto.AccountDto
import dev.pocketledger.app.data.remote.dto.CreateResponseDto
import dev.pocketledger.app.data.remote.dto.ShopDto
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.domain.newId
import dev.pocketledger.app.platform.photo.PhotoFiles
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mirrors the account and its shops onto the device.
 *
 * Phase 2 stored the device token and nothing else, and re-read identity from `session/validate` on
 * every cold start. That was the right call while there was no database — but phase 3's gate is
 * that the app is *fully usable offline with no backend*, and an app that has to ask the server
 * whose khata it is holding cannot open on a phone with no signal.
 *
 * **Nothing in this class enqueues an outbox op**, and that is the distinction that matters. These
 * writes carry the server's own state back onto the device; they are the tail of a `/sync/pull`,
 * not a local change. Enqueueing them would send the server its own rows back, bump `shop.version`
 * for no reason, and — once phase 4 exists — turn every cold start into a write. A merchant editing
 * a shop name goes through [ShopRepository], which does enqueue.
 */
@Singleton
class AccountRepository
    @Inject
    constructor(
        private val accountDao: AccountDao,
        private val shopDao: ShopDao,
        private val appStateDao: AppStateDao,
        private val mirrorDao: MirrorDao,
        private val photoFiles: PhotoFiles,
        private val database: LedgerDatabase,
    ) : AccountMirror {
        fun observeAccount(): Flow<AccountEntity?> = accountDao.observe()

        /** True once a cold start has succeeded at least once, which is what makes offline use possible. */
        suspend fun hasLocalAccount(): Boolean = accountDao.find() != null

        override suspend fun ensureLocalIdentity(): LocalIdentity =
            database.withTransaction {
                val existingAccount = accountDao.find()
                if (existingAccount != null) {
                    val existingShopId =
                        appStateDao.find(AppState.ACTIVE_SHOP_ID)
                            ?: shopDao.firstActiveId()
                            ?: newId().also { shopId ->
                                shopDao.upsert(
                                    ShopEntity(
                                        id = shopId,
                                        accountId = existingAccount.id,
                                        name = "",
                                        status = RecordStatus.ACTIVE,
                                    ),
                                )
                            }
                    appStateDao.upsert(AppStateEntity(AppState.OWNING_ACCOUNT_ID, existingAccount.id))
                    appStateDao.upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, existingShopId))
                    return@withTransaction LocalIdentity(existingAccount.id, existingShopId)
                }

                val identity = LocalIdentity(accountId = newId(), shopId = newId())
                accountDao.upsert(
                    AccountEntity(
                        id = identity.accountId,
                        // Filled from the idempotent create response. Empty is local state, not
                        // user-visible copy.
                        referralCode = "",
                        locale = DEFAULT_LOCALE,
                    ),
                )
                shopDao.upsert(
                    ShopEntity(
                        id = identity.shopId,
                        accountId = identity.accountId,
                        name = "",
                        status = RecordStatus.ACTIVE,
                    ),
                )
                appStateDao.upsert(AppStateEntity(AppState.OWNING_ACCOUNT_ID, identity.accountId))
                appStateDao.upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, identity.shopId))
                identity
            }

        /** After `POST /v1/session/validate` — `docs/SPEC.md` §3.4's `{ account, shops[] }`. */
        override suspend fun cacheSession(
            account: AccountDto,
            shops: List<ShopDto>,
        ) {
            val localAccount = accountDao.find()
            val remoteAccount = account.toEntity()
            accountDao.upsert(
                if (localAccount == null) {
                    remoteAccount
                } else {
                    // Validate runs before the outbox drain on reconnect. Preserve fields a
                    // merchant may have edited offline; the queued payload is the authoritative
                    // local mutation until push/pull completes.
                    remoteAccount.copy(
                        ownerName = localAccount.ownerName,
                        locale = localAccount.locale,
                    )
                },
            )
            shopDao.upsertAll(
                shops.map { remote ->
                    val local = shopDao.find(remote.id)
                    val remoteEntity = remote.toEntity(account.id)
                    if (local == null) {
                        remoteEntity
                    } else {
                        remoteEntity.copy(
                            name = local.name,
                            city = local.city,
                            status = local.status,
                        )
                    }
                },
            )
            // §11's count, kept in `app_state` rather than on the row: neither side of §2 has a
            // column for it, and a local one would be a Room migration for a figure that arrives
            // again on every cold start.
            appStateDao.upsert(AppStateEntity(AppState.REFERRED_COUNT, account.referredCount.toString()))
            ensureActiveShop()
        }

        /**
         * Completes §4.2's server link without replacing the locally created account or shop.
         *
         * The server adds only the generated referral code here. Merchant-editable fields stay
         * authoritative locally until their outbox operations are pushed.
         */
        override suspend fun linkCreated(response: CreateResponseDto) {
            accountDao.setReferralCode(response.accountId, response.referralCode)
        }

        override suspend fun owningAccountId(): String? = appStateDao.find(AppState.OWNING_ACCOUNT_ID)

        override suspend fun localAccountId(): String? = accountDao.find()?.id

        override suspend fun setOwningAccountId(accountId: String) {
            appStateDao.upsert(AppStateEntity(AppState.OWNING_ACCOUNT_ID, accountId))
        }

        override suspend fun queuedOpCount(): Int = mirrorDao.queuedOpCount()

        override suspend fun clearForNewIdentity() {
            mirrorDao.clearForNewIdentity()
            // The rows go inside a transaction; the bytes cannot. §9 keeps photographs on the
            // filesystem, so clearing the `photo` table alone would leave the previous merchant's
            // shop front sitting in `filesDir` — orphaned, unreachable, and still on the handset.
            photoFiles.deleteAll()
        }

        override suspend fun clearAfterAccountDeletion() {
            mirrorDao.clearAfterAccountDeletion()
            photoFiles.deleteAll()
        }

        /**
         * Picks an active shop if none is set.
         *
         * §2 puts `active_shop_id` in `app_state`, and P11's bottom nav has no shop picker in v1
         * beyond `shop_switch_title`, so on a single-shop account this is the only thing that ever
         * sets it. The oldest active shop is the one §4.2 created at bootstrap.
         */
        private suspend fun ensureActiveShop() {
            if (appStateDao.find(AppState.ACTIVE_SHOP_ID) != null) return
            val shopId = shopDao.firstActiveId() ?: return
            appStateDao.upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, shopId))
        }

        private fun AccountDto.toEntity() =
            AccountEntity(
                id = id,
                referralCode = referralCode,
                referredBy = referredBy,
                phoneE164 = phoneE164,
                phoneVerifiedAt = phoneVerifiedAt?.toInstantOrNull(),
                ownerName = ownerName,
                locale = locale,
                status = status,
                createdAt = createdAt?.toInstantOrNull(),
            )

        private fun ShopDto.toEntity(accountId: String) =
            ShopEntity(
                id = id,
                accountId = accountId,
                name = name,
                city = city,
                status = RecordStatus.fromWire(status),
                version = version,
                createdAt = createdAt?.toInstantOrNull(),
                updatedAt = updatedAt?.toInstantOrNull(),
            )

        /**
         * A timestamp the server sent that this client cannot parse is dropped, not fatal. Every
         * consumer of these columns already handles null — they are null for any row written offline
         * — so a format the app does not recognise degrades to the same state rather than failing a
         * cold start over a display field.
         */
        private fun String.toInstantOrNull(): Instant? = runCatching { Instant.parse(this) }.getOrNull()

        private companion object {
            const val DEFAULT_LOCALE = "en"
        }
    }

/** §2's `app_state` keys, plus phase 9's unresolved-consent seam. */
object AppState {
    const val ACTIVE_SHOP_ID = "active_shop_id"

    /** Invariant 9's *"persist the choice locally"*. The other half is `account.locale`. */
    const val LOCALE = "locale"

    /**
     * Epoch millis, stamped once when P2's shop name is saved.
     *
     * §13's `day_7` nudge trigger is *"7 days since `onboarding_complete`"*, which needs a date
     * rather than a flag. Whether to *show* onboarding is derived from the shop's name being blank
     * — see [OnboardingRepository] — so nothing branches on this key yet, and it is written now
     * because a date that was never recorded cannot be recovered afterwards.
     */
    const val ONBOARDING_COMPLETE = "onboarding_complete"

    /** Epoch millis. §7.5's once-per-24h gate on `entry_clock_warning` — see [ClockWarning]. */
    const val CLOCK_WARNING_SHOWN_AT = "clock_warning_shown_at"

    /**
     * Whose khata the rows on this device are — added to §2 on 2026-07-27.
     *
     * Without it the condition cannot be seen at all: a device that has just claimed a different
     * account looks exactly like one that has not, and the two ledgers silently merge on screen.
     */
    const val OWNING_ACCOUNT_ID = "owning_account_id"

    /**
     * §11's referral count, as `session/validate` last reported it — added to §2's key list on
     * 2026-07-28.
     *
     * Here rather than on the mirrored `account` row because §2 gives `account` no such column on
     * either side: the server derives it from `account.referred_by` per request. A local column
     * would be a Room migration across every merchant's khata for a number that is refetched on
     * every cold start, which is a poor trade in both directions.
     */
    const val REFERRED_COUNT = "referred_count"

    /** Default enabled, device-local consent for §10 collection and upload. */
    const val ANALYTICS_ENABLED = "analytics_enabled"

    /**
     * §12's `feature_flags`, as the last successful `/config` reported them — JSON, one object.
     *
     * `app_state` is key/value, so this needs no Room migration. It is device mechanics under
     * invariant 12 and is correctly lost on a device change: a new handset simply fetches the map
     * again on its first cold start, and falls through to compile-time defaults until it does.
     */
    const val FEATURE_FLAGS = "feature_flags"

    /**
     * §12a's `settings`, as the last successful `/config` reported them — JSON, one object.
     *
     * The non-boolean half of the same idea, stored the same way and for the same reasons. See
     * [RemoteConfigStore], which is the machinery both maps share.
     */
    const val REMOTE_SETTINGS = "remote_settings"

    /**
     * §7.7's chosen ordering, as a [dev.pocketledger.app.domain.CustomerSort] key.
     *
     * Device-local rather than synced, which is invariant 12 read plainly: how a merchant likes his
     * list arranged on the handset in his hand is not part of his khata, and a new phone starting
     * on P7's default is the right answer rather than a lost setting.
     */
    const val CUSTOMER_SORT = "customer_sort"

    /**
     * Whether §12b's coach marks have run on this device — written when they finish *or* are
     * skipped, and never cleared.
     *
     * One key for both outcomes on purpose. The question the overlay asks is "has this merchant
     * been shown the tips", and a merchant who tapped Skip has been; storing the two separately
     * would invite a later reading that shows them again to whoever declined them the first time.
     */
    const val TIPS_COMPLETED = "tips_completed"
}
