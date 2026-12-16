package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.entity.AppStateEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether this device has been through P2, and when.
 *
 * **The gate is derived, the timestamp is stored, and they answer different questions.**
 *
 * Whether to show shop setup is read off the shop itself: §4.2 creates the local shop with `name = ''` and
 * the design makes that empty string mean *"not yet named"*, so a blank name
 * is the condition and there is nothing for a flag to disagree with. A restored khata arrives with a
 * named shop and correctly never sees the screen; a "start fresh" arrives with a blank one and
 * correctly does.
 *
 * `app_state.onboarding_complete` is stored anyway because §2 names the key and §13's `day_7` nudge
 * trigger is *"7 days since `onboarding_complete`"* — a date, not a boolean. The nudge engine is not
 * built yet; the anchor it will need is written now, because it cannot be recovered later.
 */
@Singleton
class OnboardingRepository
    @Inject
    constructor(
        private val shopRepository: ShopRepository,
        private val appStateDao: AppStateDao,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
    ) {
        /**
         * True while the active shop has no name — P2 is owed.
         *
         * Emits false when there is no shop at all, which is the brief moment before the local
         * identity transaction has landed. Showing shop setup there would offer a form with
         * nothing behind it to save into.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        fun observeNeedsShopSetup(): Flow<Boolean> =
            shopRepository.observeActiveShopId().flatMapLatest { shopId ->
                if (shopId == null) flowOf(false) else shopRepository.observeActiveShop().map { it?.name.isNullOrBlank() }
            }

        /**
         * Stamps §13's anchor, once.
         *
         * Epoch millis, and written only if absent: re-stamping on a later rename would move the
         * `day_7` trigger every time a merchant edited his shop name.
         */
        suspend fun markComplete() {
            if (appStateDao.find(AppState.ONBOARDING_COMPLETE) != null) return
            appStateDao.upsert(AppStateEntity(AppState.ONBOARDING_COMPLETE, clock.millis().toString()))
            events.emitBestEffort("onboarding_complete")
        }
    }
