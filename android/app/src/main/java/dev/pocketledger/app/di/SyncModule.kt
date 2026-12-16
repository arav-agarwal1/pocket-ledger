package dev.pocketledger.app.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.pocketledger.app.data.sync.DailyDeviceRefresh
import dev.pocketledger.app.data.sync.DeviceRefresh
import dev.pocketledger.app.data.sync.EventDrain
import dev.pocketledger.app.data.sync.EventOutbox
import dev.pocketledger.app.data.sync.OrphanRepair
import dev.pocketledger.app.data.sync.OutboxDrain
import dev.pocketledger.app.data.sync.PhotoManifestRefresh
import dev.pocketledger.app.data.sync.PhotoOps
import dev.pocketledger.app.data.sync.PhotoOutboxOps
import dev.pocketledger.app.data.sync.PullApplier
import dev.pocketledger.app.data.sync.RoomOrphanRepair
import dev.pocketledger.app.data.sync.RoomPullApplier
import dev.pocketledger.app.data.sync.SyncEngine
import dev.pocketledger.app.data.sync.SyncRetryScheduler
import dev.pocketledger.app.data.sync.SyncTrigger
import dev.pocketledger.app.data.sync.WorkManagerSyncScheduler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * A scope that outlives every screen.
 *
 * Sync belongs to the app, not to whatever is on screen: a cycle started by saving an entry must
 * finish even though the merchant closed the form, and §6 sizes the window between a write and its
 * push in seconds. A `viewModelScope` would cancel it exactly when it matters most.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
    /**
     * `LedgerWriter` asks for a sync through this, never through the engine directly — §6's first
     * trigger is every local write, and the write path must not depend on the network stack.
     */
    @Binds
    @Singleton
    abstract fun syncTrigger(impl: SyncEngine): SyncTrigger

    @Binds
    @Singleton
    abstract fun syncRetryScheduler(impl: WorkManagerSyncScheduler): SyncRetryScheduler

    /**
     * The one caller that has to *wait* for a cycle — §4.4's identity change, which is about to
     * clear the rows the queue describes.
     */
    @Binds
    @Singleton
    abstract fun outboxDrain(impl: SyncEngine): OutboxDrain

    /** Both are seams for the same reason `AccountMirror` is — see `SyncContracts.kt`. */
    @Binds
    @Singleton
    abstract fun pullApplier(impl: RoomPullApplier): PullApplier

    @Binds
    @Singleton
    abstract fun orphanRepair(impl: RoomOrphanRepair): OrphanRepair

    /** §9's two ops, which share the outbox with the ledger and not the request. */
    @Binds
    @Singleton
    abstract fun photoOps(impl: PhotoOutboxOps): PhotoOps

    /**
     * §9's restore manifest, from the same class.
     *
     * It could not live on `PhotoRepository`: that class owns the *write* path and therefore
     * `LedgerWriter`, which asks for a sync — so binding it here would run
     * `SyncEngine → PhotoRepository → LedgerWriter → SyncTrigger → SyncEngine`, which Dagger
     * rejects as a dependency cycle and which is a real one rather than a technicality.
     */
    @Binds
    @Singleton
    abstract fun photoManifestRefresh(impl: PhotoOutboxOps): PhotoManifestRefresh

    @Binds
    @Singleton
    abstract fun eventDrain(impl: EventOutbox): EventDrain

    @Binds
    @Singleton
    abstract fun deviceRefresh(impl: DailyDeviceRefresh): DeviceRefresh

    companion object {
        /**
         * `SupervisorJob` so one failed cycle cannot take the scope down with it and leave the app
         * unable to sync until it is relaunched.
         */
        @Provides
        @Singleton
        @ApplicationScope
        fun applicationScope(
            @IoDispatcher dispatcher: CoroutineDispatcher,
        ): CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher)
    }
}
