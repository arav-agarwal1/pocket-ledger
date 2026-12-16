package dev.pocketledger.app.data.repo

import androidx.room.withTransaction
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.dao.AppEventDao
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.entity.AppStateEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one device-local consent authority for §10 collection and upload.
 *
 * The mutex makes a preference change linearizable against both event insertion and a network
 * upload. If an upload has already started, opting out waits for that operation to finish and then
 * atomically clears what remains. If opting out wins first, neither insertion nor upload can pass
 * the false flag. Releasing the lock between batches gives a Settings change a boundary even while
 * a large queue is draining.
 */
interface AnalyticsConsent {
    fun observeEnabled(): Flow<Boolean>

    suspend fun isEnabled(): Boolean

    /**
     * Runs [block] only while collection is enabled, under the same lock used by [setEnabled].
     *
     * The return value says whether the block ran. Failures are deliberately not swallowed here:
     * event collection and upload retain their existing best-effort handling at their own seams.
     */
    suspend fun runIfEnabled(block: suspend () -> Unit): Boolean

    suspend fun setEnabled(enabled: Boolean)
}

@Singleton
class AnalyticsConsentRepository
    @Inject
    constructor(
        private val database: LedgerDatabase,
        private val appState: AppStateDao,
        private val events: AppEventDao,
    ) : AnalyticsConsent {
        private val lock = Mutex()

        override fun observeEnabled(): Flow<Boolean> =
            appState
                .observe(AppState.ANALYTICS_ENABLED)
                .map(::enabledValue)
                .distinctUntilChanged()

        override suspend fun isEnabled(): Boolean = enabledValue(appState.find(AppState.ANALYTICS_ENABLED))

        override suspend fun runIfEnabled(block: suspend () -> Unit): Boolean =
            lock.withLock {
                if (!isEnabled()) return@withLock false
                block()
                true
            }

        override suspend fun setEnabled(enabled: Boolean) {
            lock.withLock {
                database.withTransaction {
                    appState.upsert(
                        AppStateEntity(
                            key = AppState.ANALYTICS_ENABLED,
                            value = enabled.toString(),
                        ),
                    )
                    if (!enabled) events.deleteAll()
                }
            }
        }

        private fun enabledValue(value: String?): Boolean = value?.toBooleanStrictOrNull() ?: true
    }
