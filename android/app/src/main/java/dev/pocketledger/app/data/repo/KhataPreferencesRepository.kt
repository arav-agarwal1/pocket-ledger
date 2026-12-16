package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.domain.CustomerSort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The two device-local preferences the khata screen owns — `docs/SPEC.md` §7.7 and §12b.
 *
 * Both are `app_state`, which is invariant 12's "device mechanics" and correctly lost on a device
 * change. That is the right answer for each of them and for different reasons: how a merchant likes
 * his list arranged is about the handset in his hand rather than about his khata, and a merchant
 * restoring onto a new phone has used the app before and does not need the tips again.
 *
 * Neither is enqueued. Nothing here reaches the server, and nothing here can fail because the
 * network is down.
 */
@Singleton
class KhataPreferencesRepository
    @Inject
    constructor(
        private val appState: AppStateDao,
    ) {
        /**
         * §7.7's ordering. A stored key this build no longer knows falls back to P7's default
         * rather than to nothing — a merchant who used a newer build and came back must get a
         * list, not an empty screen.
         */
        fun observeCustomerSort(): Flow<CustomerSort> =
            appState.observe(AppState.CUSTOMER_SORT).map { CustomerSort.fromKey(it) ?: CustomerSort.DEFAULT }

        suspend fun setCustomerSort(sort: CustomerSort) {
            appState.upsert(AppStateEntity(AppState.CUSTOMER_SORT, sort.key))
        }

        /**
         * §12b: have the coach marks already run on this device?
         *
         * True after they finish **or** after Skip. One flag for both outcomes, because the
         * question the overlay asks is "has this merchant been shown the tips" and a merchant who
         * tapped Skip has been.
         */
        suspend fun tipsCompleted(): Boolean = appState.find(AppState.TIPS_COMPLETED).toBoolean()

        /** Written once and never cleared, so the sequence cannot show a second time. */
        suspend fun markTipsCompleted() {
            appState.upsert(AppStateEntity(AppState.TIPS_COMPLETED, true.toString()))
        }
    }
