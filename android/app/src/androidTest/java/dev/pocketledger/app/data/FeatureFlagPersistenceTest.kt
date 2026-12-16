package dev.pocketledger.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.data.repo.FeatureFlagKeys
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `docs/SPEC.md` §12, against real SQLite.
 *
 * A fake map can prove the lookup rule; only Room can prove the flag a merchant's phone read on
 * Tuesday is still the flag it reads on Wednesday morning with no signal — which is the entire
 * reason the map is persisted at all. `app_state` is key/value, so this needed no migration; the
 * test opens the shipped schema and writes the new key into it to show that.
 */
@RunWith(AndroidJUnit4::class)
class FeatureFlagPersistenceTest {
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
    fun flagsSurviveClosingAndReopeningTheDatabase() =
        runBlocking {
            repository().store(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to false))

            database.close()
            database = openDatabase()

            val afterRestart = repository()
            afterRestart.load()
            assertFalse(
                afterRestart.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }

    @Test
    fun aDeviceThatNeverFetchedReadsEmptyAndUsesCompileTimeDefaults() =
        runBlocking {
            val repository = repository()

            assertEquals(0, repository.load().values.size)
            assertTrue(
                repository.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }

    @Test
    fun malformedStoredJsonDegradesToEmptyRatherThanCrashing() =
        runBlocking {
            database.appStateDao().upsert(
                AppStateEntity(key = AppState.FEATURE_FLAGS, value = "not json at all"),
            )

            val repository = repository()

            assertEquals(0, repository.load().values.size)
            assertTrue(
                repository.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }

    @Test
    fun theFlagKeyLivesInAppStateAndNeedsNoMigration() =
        runBlocking {
            repository().store(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to true))

            // Read through the DAO rather than the repository: what is on disk is one `app_state`
            // row under one new key, which is why the shipped Room schema did not have to move.
            val stored = database.appStateDao().find(AppState.FEATURE_FLAGS)
            assertEquals("""{"account_closure_enabled":true}""", stored)
        }

    private fun repository() = FeatureFlagRepository(database.appStateDao(), Json)

    private fun openDatabase(): LedgerDatabase =
        Room
            .databaseBuilder(context, LedgerDatabase::class.java, DATABASE_NAME)
            .build()

    private companion object {
        const val DATABASE_NAME = "feature-flags-test.db"
    }
}
