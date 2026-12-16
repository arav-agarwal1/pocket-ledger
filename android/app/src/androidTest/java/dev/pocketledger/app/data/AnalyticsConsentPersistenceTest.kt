package dev.pocketledger.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.entity.AppEventEntity
import dev.pocketledger.app.data.repo.AnalyticsConsentRepository
import dev.pocketledger.app.data.repo.EventRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Real Room coverage for the consent state and queue transaction.
 *
 * A repository fake can prove callers ask to opt out, but only SQLite can prove the choice survives
 * closing and reopening the app database and that the persisted false value lands with an empty
 * event queue.
 */
@RunWith(AndroidJUnit4::class)
class AnalyticsConsentPersistenceTest {
    private lateinit var context: Context
    private lateinit var database: LedgerDatabase

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(DATABASE_NAME)
        database = openDatabase()
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun optOutClearsTheQueueAndSurvivesDatabaseRestart() =
        runBlocking {
            database.appEventDao().insert(
                AppEventEntity(
                    name = "app_open",
                    clientTs = Instant.parse("2026-07-29T12:00:00Z"),
                ),
            )
            AnalyticsConsentRepository(
                database = database,
                appState = database.appStateDao(),
                events = database.appEventDao(),
            ).setEnabled(false)

            assertEquals(0, database.appEventDao().count())
            database.close()
            database = openDatabase()

            val restarted =
                AnalyticsConsentRepository(
                    database = database,
                    appState = database.appStateDao(),
                    events = database.appEventDao(),
                )
            assertFalse(restarted.isEnabled())
            assertEquals(0, database.appEventDao().count())

            EventRepository(
                events = database.appEventDao(),
                consent = restarted,
                json = Json,
                clock = Clock.fixed(Instant.parse("2026-07-29T12:00:00Z"), ZoneOffset.UTC),
            ).emit("onboarding_complete")
            assertEquals(0, database.appEventDao().count())
        }

    private fun openDatabase(): LedgerDatabase =
        Room
            .databaseBuilder(
                context,
                LedgerDatabase::class.java,
                DATABASE_NAME,
            ).build()

    private companion object {
        const val DATABASE_NAME = "analytics-consent-test.db"
    }
}
