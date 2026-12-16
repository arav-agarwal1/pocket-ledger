package dev.pocketledger.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.repo.AppState
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NudgeRepository
import dev.pocketledger.app.domain.NudgePolicy
import dev.pocketledger.app.domain.NudgeTrigger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class NudgePersistenceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val onboarding = Instant.parse("2026-07-01T00:00:00Z")

    @Before
    fun clearFile() {
        context.deleteDatabase(DATABASE_NAME)
    }

    @After
    fun clearFileAfterTest() {
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun claimedTriggerSurvivesDatabaseAndRepositoryRestart() =
        runBlocking {
            withDatabase { first ->
                seed(first)
                assertEquals(
                    NudgeTrigger.DAY_2,
                    repository(first, onboarding.plus(Duration.ofDays(2))).claimNextEligible(),
                )
            }

            withDatabase { restarted ->
                assertNull(
                    "day 2 must not be re-shown after process restart",
                    repository(restarted, onboarding.plus(Duration.ofDays(2))).claimNextEligible(),
                )
                assertEquals(
                    NudgeTrigger.DAY_7,
                    repository(restarted, onboarding.plus(Duration.ofDays(7))).claimNextEligible(),
                )
            }
        }

    @Test
    fun concurrentCollectorsClaimOnePersistedDisplay() =
        runBlocking {
            withDatabase { database ->
                seed(database)
                val repository = repository(database, onboarding.plus(Duration.ofDays(2)))

                val claimed =
                    List(20) {
                        async(Dispatchers.IO) { repository.claimNextEligible() }
                    }.awaitAll()

                assertEquals(1, claimed.count { it == NudgeTrigger.DAY_2 })
                val state =
                    database
                        .nudgeDao()
                        .all()
                        .single { it.key == NudgeTrigger.DAY_2.wire }
                assertEquals(1, state.shownCount)
            }
        }

    @Test
    fun analyticsFailureCannotUndoAClaim() =
        runBlocking {
            withDatabase { database ->
                seed(database)

                assertEquals(
                    NudgeTrigger.DAY_2,
                    repository(
                        database,
                        onboarding.plus(Duration.ofDays(2)),
                        events = ThrowingEvents,
                    ).claimNextEligible(),
                )
                assertEquals(
                    1,
                    database
                        .nudgeDao()
                        .all()
                        .single()
                        .shownCount,
                )
            }
        }

    @Test
    fun verificationWritesAPermanentDisableMarker() =
        runBlocking {
            withDatabase { database ->
                seed(database, verified = true)
                assertNull(repository(database, onboarding.plus(Duration.ofDays(30))).claimNextEligible())
                assertEquals(
                    1,
                    database
                        .nudgeDao()
                        .all()
                        .single { it.key == NudgePolicy.DISABLED_KEY }
                        .shownCount,
                )

                database.accountDao().upsert(
                    database.accountDao().find()!!.copy(phoneVerifiedAt = null),
                )
                assertNull(repository(database, onboarding.plus(Duration.ofDays(60))).claimNextEligible())
            }
        }

    private fun openDatabase(): LedgerDatabase =
        Room
            .databaseBuilder(context, LedgerDatabase::class.java, DATABASE_NAME)
            .build()

    private suspend fun <T> withDatabase(block: suspend (LedgerDatabase) -> T): T {
        val database = openDatabase()
        return try {
            block(database)
        } finally {
            database.close()
        }
    }

    private suspend fun seed(
        database: LedgerDatabase,
        verified: Boolean = false,
    ) {
        database.accountDao().upsert(
            AccountEntity(
                id = "account",
                referralCode = "K7M2QP",
                phoneVerifiedAt = onboarding.takeIf { verified },
            ),
        )
        database.appStateDao().upsert(
            AppStateEntity(AppState.ONBOARDING_COMPLETE, onboarding.toEpochMilli().toString()),
        )
    }

    private fun repository(
        database: LedgerDatabase,
        now: Instant,
        events: EventSink = dev.pocketledger.app.data.repo.NoOpEventSink,
    ): NudgeRepository =
        NudgeRepository(
            accountDao = database.accountDao(),
            appStateDao = database.appStateDao(),
            entryDao = database.entryDao(),
            nudgeDao = database.nudgeDao(),
            clock = Clock.fixed(now, ZoneOffset.UTC),
            events = events,
        )

    private object ThrowingEvents : EventSink {
        override suspend fun emit(
            name: String,
            props: Map<String, Any?>,
            shopId: String?,
        ) {
            error("analytics unavailable")
        }
    }

    private companion object {
        const val DATABASE_NAME = "nudge-restart-test.db"
    }
}
