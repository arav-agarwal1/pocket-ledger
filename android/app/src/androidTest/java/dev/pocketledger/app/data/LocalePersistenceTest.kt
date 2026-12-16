package dev.pocketledger.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.data.repo.LedgerWriter
import dev.pocketledger.app.data.repo.ProfileRepository
import dev.pocketledger.app.domain.AppLocale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Invariant 9's durable locale choice across the same reads a cold start performs. */
@RunWith(AndroidJUnit4::class)
class LocalePersistenceTest : LedgerTestBase() {
    @Test
    fun hindiChoicePersistsToDeviceAccountAndOutboxAndSurvivesAFreshRepository() =
        runTest {
            database.accountDao().upsert(AccountEntity(id = ACCOUNT_ID, referralCode = "K7MPQ2", locale = "en"))
            val writer =
                LedgerWriter(
                    database,
                    OutboxWriter(database.outboxDao(), Json, clock),
                    NoOpSyncTrigger,
                )
            val profile =
                ProfileRepository(
                    database.accountDao(),
                    database.appStateDao(),
                    writer,
                    clock,
                )

            profile.setLocale(AppLocale.HINDI)

            assertEquals("hi", database.accountDao().find()?.locale)
            assertEquals("hi", database.appStateDao().find(AppState.LOCALE))
            assertEquals(1, database.outboxDao().countAll())

            val afterRestart =
                ProfileRepository(
                    database.accountDao(),
                    database.appStateDao(),
                    writer,
                    clock,
                )
            assertEquals(AppLocale.HINDI, afterRestart.currentLocale())
        }
}
