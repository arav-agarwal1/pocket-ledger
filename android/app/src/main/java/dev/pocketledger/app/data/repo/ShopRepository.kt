package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.AccountDao
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.domain.newId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §2's `shop`, and `app_state.active_shop_id`.
 *
 * Every customer and every entry hangs off a shop, so the active shop is what the khata screen is a
 * view of. P12 keeps the label shop-only in the UI while the schema stays generic.
 */
@Singleton
class ShopRepository
    @Inject
    constructor(
        private val shopDao: ShopDao,
        private val accountDao: AccountDao,
        private val appStateDao: AppStateDao,
        private val ledger: LedgerWriter,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
    ) {
        fun observeShops(): Flow<List<ShopEntity>> = shopDao.observeActive()

        fun observeActiveShopId(): Flow<String?> = appStateDao.observe(AppState.ACTIVE_SHOP_ID)

        /**
         * Returns a reachable active shop and repairs a stale device-local selection.
         *
         * A restored mirror may contain shops before `app_state` has a selection, and an older build
         * may have persisted an id that is no longer active. Falling back to the oldest active shop
         * means a valid khata can never be stranded behind stale device state.
         */
        suspend fun activeShopId(): String? {
            val stored = appStateDao.find(AppState.ACTIVE_SHOP_ID)
            val reachable =
                stored
                    ?.let { shopDao.find(it) }
                    ?.takeIf { it.status == RecordStatus.ACTIVE }
                    ?.id
                    ?: shopDao.firstActiveId()
            if (reachable != null && reachable != stored) {
                appStateDao.upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, reachable))
            }
            return reachable
        }

        suspend fun find(shopId: String): ShopEntity? = shopDao.find(shopId)

        /**
         * P11's `settings_add_shop`. §3.4 makes `upsert_shop` the sole v1 transport: the shop is a
         * client-generated UUID like every other row (invariant 4), so a second shop travels
         * through the outbox exactly as a rename does.
         */
        suspend fun createShop(
            name: String,
            city: String?,
        ): String? {
            val accountId = accountDao.find()?.id ?: return null
            val shop =
                ShopEntity(
                    id = newId(),
                    accountId = accountId,
                    name = name.trim(),
                    city = city?.trim()?.takeIf { it.isNotEmpty() },
                    status = RecordStatus.ACTIVE,
                    createdAt = Instant.now(clock),
                )
            ledger.transaction {
                shopDao.upsert(shop)
                enqueue(shop.toUpsertPayload(Instant.now(clock)))
            }
            events.emitBestEffort(
                "shop_created",
                mapOf("has_city" to (shop.city != null)),
                shopId = shop.id,
            )
            return shop.id
        }

        fun observeActiveShop(): Flow<ShopEntity?> =
            combine(observeActiveShopId(), observeShops()) { selectedId, shops ->
                shops.firstOrNull { it.id == selectedId } ?: shops.firstOrNull()
            }

        suspend fun setActiveShop(shopId: String) {
            val shop = shopDao.find(shopId)
            if (shop == null || shop.status != RecordStatus.ACTIVE) return
            if (appStateDao.find(AppState.ACTIVE_SHOP_ID) == shopId) return
            appStateDao.upsert(AppStateEntity(AppState.ACTIVE_SHOP_ID, shopId))
            events.emitBestEffort("shop_switched", shopId = shopId)
        }

        /**
         * Renames the shop, or sets its city.
         *
         * This is the one shop mutation phase 3 has, and it exists because §4.2 creates the shop with
         * an empty name — the merchant has to be able to give it one before a statement carries it.
         * Creating a *second* shop is `settings_add_shop` and belongs to phase 7.
         */
        suspend fun rename(
            shopId: String,
            name: String,
            city: String?,
        ) {
            val existing = shopDao.find(shopId) ?: return
            val updated = existing.copy(name = name.trim(), city = city?.trim()?.takeIf { it.isNotEmpty() })
            ledger.transaction {
                shopDao.upsert(updated)
                enqueue(updated.toUpsertPayload(Instant.now(clock)))
            }
            // §4.2 creates the shop with an empty name, so the rename that first gives it one *is*
            // the creation from the merchant's side and is logged as such.
            if (existing.name.isBlank() && updated.name.isNotBlank()) {
                events.emitBestEffort(
                    "shop_created",
                    mapOf("has_city" to (updated.city != null)),
                    shopId = shopId,
                )
                return
            }
            // Every later rename. Added 2026-08-04: a merchant renaming his shop after setup used
            // to emit nothing at all, so the one edit that changes what every statement PDF says
            // was the one edit the catalogue could not see.
            if (existing.name != updated.name || existing.city != updated.city) {
                events.emitBestEffort(
                    "shop_renamed",
                    mapOf("has_city" to (updated.city != null)),
                    shopId = shopId,
                )
            }
        }
    }
