package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.identity.FakeLedgerApi
import dev.pocketledger.app.data.local.dao.AppEventDao
import dev.pocketledger.app.data.local.entity.AppEventEntity
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.repo.AnalyticsConsent
import dev.pocketledger.app.data.repo.EventRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class EventPipelineTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `consent defaults enabled and opt out clears queued events and gates collection`() =
        runTest {
            val dao = MemoryEventDao()
            val consent = MemoryAnalyticsConsent(dao)
            val subject =
                EventRepository(
                    events = dao,
                    consent = consent,
                    json = json,
                    clock = Clock.fixed(Instant.parse("2026-07-28T12:00:00Z"), ZoneOffset.UTC),
                )

            subject.emit("app_open", mapOf("cold" to true, "locale" to "en"))
            consent.setEnabled(false)
            subject.emit("onboarding_complete")
            assertEquals(0, dao.count())

            consent.setEnabled(true)
            subject.emit("onboarding_complete")
            assertEquals(listOf("onboarding_complete"), dao.rows.map { it.name })
        }

    @Test
    fun `invalid client event is dropped without breaking the merchant action`() =
        runTest {
            val dao = MemoryEventDao()
            val consent = MemoryAnalyticsConsent(dao)
            val subject =
                EventRepository(
                    events = dao,
                    consent = consent,
                    json = json,
                    clock = Clock.systemUTC(),
                )

            subject.emit("anything_else")

            assertEquals(0, dao.rows.size)
        }

    @Test
    fun `drain batches at fifty and deletes only confirmed rows`() =
        runTest {
            val dao = MemoryEventDao()
            repeat(51) { dao.insert(event("app_open")) }
            val api = FakeLedgerApi()
            val consent = MemoryAnalyticsConsent(dao)
            val batchSizes = mutableListOf<Int>()
            api.onEvents = {
                batchSizes += it.events.size
                Response.success(Unit)
            }

            EventOutbox(dao, api, ApiCaller(json), json, consent).drain()

            assertEquals(listOf(50, 1), batchSizes)
            assertEquals(0, dao.count())
        }

    @Test
    fun `failed event is retained twice then dropped after third attempt`() =
        runTest {
            val dao = MemoryEventDao()
            dao.insert(event("onboarding_complete"))
            val api = FakeLedgerApi()
            val consent = MemoryAnalyticsConsent(dao)
            api.onEvents = { throw IOException("offline") }
            val subject = EventOutbox(dao, api, ApiCaller(json), json, consent)

            subject.drain()
            subject.drain()
            assertEquals(1, dao.count())

            subject.drain()
            assertEquals(0, dao.count())
        }

    @Test
    fun `opt out with a non-empty queue uploads nothing and leaves the queue empty`() =
        runTest {
            val dao = MemoryEventDao()
            dao.insert(event("app_open"))
            val consent = MemoryAnalyticsConsent(dao)
            val api = FakeLedgerApi()
            var uploads = 0
            api.onEvents = {
                uploads++
                Response.success(Unit)
            }

            consent.setEnabled(false)
            EventOutbox(dao, api, ApiCaller(json), json, consent).drain()

            assertEquals(0, uploads)
            assertEquals(0, dao.count())
        }

    @Test
    fun `uploader refuses a queued event whenever persisted consent is disabled`() =
        runTest {
            val dao = MemoryEventDao()
            dao.insert(event("app_open"))
            val consent = MemoryAnalyticsConsent(dao)
            consent.disableWithoutClearing()
            val api = FakeLedgerApi()
            var uploads = 0
            api.onEvents = {
                uploads++
                Response.success(Unit)
            }

            EventOutbox(dao, api, ApiCaller(json), json, consent).drain()

            assertEquals(0, uploads)
            assertEquals(1, dao.count())
        }

    @Test
    fun `opt out during an upload leaves nothing to resurrect on the next drain`() =
        runTest {
            val dao = MemoryEventDao()
            dao.insert(event("app_open"))
            val consent = MemoryAnalyticsConsent(dao)
            val api = FakeLedgerApi()
            val uploadStarted = CompletableDeferred<Unit>()
            val finishUpload = CompletableDeferred<Unit>()
            var uploads = 0
            api.onEvents = {
                uploads++
                uploadStarted.complete(Unit)
                finishUpload.await()
                Response.success(Unit)
            }
            val subject = EventOutbox(dao, api, ApiCaller(json), json, consent)

            val drain = backgroundScope.launch { subject.drain() }
            uploadStarted.await()
            val optOut = backgroundScope.launch { consent.setEnabled(false) }
            yield()
            finishUpload.complete(Unit)
            drain.join()
            optOut.join()

            assertEquals(0, dao.count())
            subject.drain()
            assertEquals(1, uploads)
            assertEquals(0, dao.count())
        }

    private fun event(name: String) =
        AppEventEntity(
            name = name,
            clientTs = Instant.parse("2026-07-28T12:00:00Z"),
        )
}

private class MemoryEventDao : AppEventDao {
    val rows = mutableListOf<AppEventEntity>()
    private var nextId = 1L

    override suspend fun insert(event: AppEventEntity): Long {
        val id = if (event.id == 0L) nextId++ else event.id
        rows += event.copy(id = id)
        return id
    }

    override suspend fun take(limit: Int): List<AppEventEntity> = rows.sortedBy { it.id }.take(limit)

    override suspend fun deleteByIds(ids: List<Long>) {
        rows.removeAll { it.id in ids }
    }

    override suspend fun deleteAll() {
        rows.clear()
    }

    override suspend fun incrementAttempts(ids: List<Long>) {
        for (index in rows.indices) {
            if (rows[index].id in ids) {
                rows[index] = rows[index].copy(attempts = rows[index].attempts + 1)
            }
        }
    }

    override suspend fun deleteExhausted(maxAttempts: Int) {
        rows.removeAll { it.attempts >= maxAttempts }
    }

    override suspend fun count(): Int = rows.size
}

private class MemoryAnalyticsConsent(
    private val events: MemoryEventDao,
) : AnalyticsConsent {
    private val enabled = MutableStateFlow(true)
    private val lock = Mutex()

    override fun observeEnabled(): Flow<Boolean> = enabled

    override suspend fun isEnabled(): Boolean = enabled.value

    override suspend fun runIfEnabled(block: suspend () -> Unit): Boolean =
        lock.withLock {
            if (!enabled.value) return@withLock false
            block()
            true
        }

    override suspend fun setEnabled(enabled: Boolean) {
        lock.withLock {
            this.enabled.value = enabled
            if (!enabled) events.deleteAll()
        }
    }

    fun disableWithoutClearing() {
        enabled.value = false
    }
}
