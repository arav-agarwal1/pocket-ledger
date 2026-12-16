package dev.pocketledger.app.di

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.pocketledger.app.data.local.LedgerDatabase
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
import dev.pocketledger.app.data.repo.AccountMirror
import dev.pocketledger.app.data.repo.AccountRepository
import dev.pocketledger.app.data.repo.AnalyticsConsent
import dev.pocketledger.app.data.repo.AnalyticsConsentRepository
import dev.pocketledger.app.data.repo.EventRepository
import dev.pocketledger.app.data.repo.EventSink
import java.time.Clock
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DatabaseModule {
    /** `BootstrapCoordinator` depends on the seam, not on the repository. See [AccountMirror]. */
    @Binds
    @Singleton
    abstract fun accountMirror(impl: AccountRepository): AccountMirror

    @Binds
    @Singleton
    abstract fun eventSink(impl: EventRepository): EventSink

    @Binds
    @Singleton
    abstract fun analyticsConsent(impl: AnalyticsConsentRepository): AnalyticsConsent

    companion object {
        /**
         * **No `fallbackToDestructiveMigration`, at any point, ever.**
         *
         * The usual pre-launch argument for it — nothing has shipped, a wipe costs a developer five
         * minutes — stops being true the moment a real merchant has entries in this file, and the flag
         * would still be there. Invariant 12 says local SQLite is a mirror and never the only copy, but
         * that promise is only kept once phase 4 has actually pushed; between a write and its push the
         * device holds the sole copy, and §6 sizes that window in seconds precisely because it is the
         * window where data can be lost. A destructive fallback would empty it silently and the app
         * would look like it had worked.
         *
         * Version 1 carries the complete schema of `docs/SPEC.md` §2, so no phase in the plan needs a
         * migration. If one is ever needed it gets written, tested and reviewed.
         */
        @Provides
        @Singleton
        fun database(
            @ApplicationContext context: Context,
        ): LedgerDatabase =
            Room
                .databaseBuilder(context, LedgerDatabase::class.java, LedgerDatabase.NAME)
                .build()

        @Provides
        fun accountDao(database: LedgerDatabase): AccountDao = database.accountDao()

        @Provides
        fun shopDao(database: LedgerDatabase): ShopDao = database.shopDao()

        @Provides
        fun customerDao(database: LedgerDatabase): CustomerDao = database.customerDao()

        @Provides
        fun entryDao(database: LedgerDatabase): EntryDao = database.entryDao()

        @Provides
        fun outboxDao(database: LedgerDatabase): OutboxDao = database.outboxDao()

        @Provides
        fun photoDao(database: LedgerDatabase): PhotoDao = database.photoDao()

        @Provides
        fun syncStateDao(database: LedgerDatabase): SyncStateDao = database.syncStateDao()

        @Provides
        fun appStateDao(database: LedgerDatabase): AppStateDao = database.appStateDao()

        @Provides
        fun nudgeDao(database: LedgerDatabase): NudgeDao = database.nudgeDao()

        @Provides
        fun appEventDao(database: LedgerDatabase): AppEventDao = database.appEventDao()

        @Provides
        fun mirrorDao(database: LedgerDatabase): MirrorDao = database.mirrorDao()

        /**
         * One clock, injected everywhere, and never `Instant.now()` or `LocalDate.now()` at a call site.
         *
         * `systemDefaultZone` rather than `systemUTC` because both of `docs/SPEC.md` §14's time rules
         * have to come off it. `Instant.now(clock)` is a UTC instant regardless of the zone, which is
         * what `client_ts` needs; `LocalDate.now(clock)` is the date on the merchant's own calendar,
         * which is what `entry_date` needs. A UTC clock would give a shopkeeper in India the previous
         * day's date for every entry made before 05:30.
         *
         * Injecting it is also what makes §19's "entry_date across a midnight boundary and with a wrong
         * device clock" a test rather than a manual check.
         */
        @Provides
        @Singleton
        fun clock(): Clock = Clock.systemDefaultZone()
    }
}
