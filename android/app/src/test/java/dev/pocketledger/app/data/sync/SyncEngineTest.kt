package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.identity.FakeAccountMirror
import dev.pocketledger.app.data.identity.FakeDeviceInfo
import dev.pocketledger.app.data.identity.FakeLedgerApi
import dev.pocketledger.app.data.identity.FakeTokenStore
import dev.pocketledger.app.data.identity.LocalIdentityLinker
import dev.pocketledger.app.data.identity.NoPendingIdentityLinker
import dev.pocketledger.app.data.identity.PendingIdentityLinker
import dev.pocketledger.app.data.identity.createOk
import dev.pocketledger.app.data.identity.envelope
import dev.pocketledger.app.data.identity.networkFailure
import dev.pocketledger.app.data.identity.probeOk
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.outbox.OutboxCodec
import dev.pocketledger.app.data.local.outbox.OutboxWriter
import dev.pocketledger.app.data.local.outbox.UpsertCustomerPayload
import dev.pocketledger.app.data.local.outbox.UpsertEntryPayload
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.ProbeResponseDto
import dev.pocketledger.app.data.remote.dto.RejectionDto
import dev.pocketledger.app.platform.attribution.NoAttributionGateway
import dev.pocketledger.app.platform.integrity.NoIntegrityGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * `docs/SPEC.md` §6's client half, including its worst path.
 *
 * The tests that matter most here are the last group. §6's five-strike drop is the only place in
 * the app where a merchant's write can stop being sent, and the rules around it — repair first, and
 * never take the row with the op — are what those tests hold in place.
 */
class SyncEngineTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    private val clock = Clock.fixed(Instant.parse("2026-07-27T10:00:00Z"), ZoneOffset.UTC)

    private val outboxDao = FakeOutboxDao()
    private val syncStateDao = FakeSyncStateDao()
    private val shopDao = FakeShopDao()
    private val appEventDao = FakeAppEventDao()
    private val appStateDao = FakeAppStateDao()
    private val api = FakeLedgerApi()
    private val codec = OutboxCodec(json)
    private val outboxWriter = OutboxWriter(outboxDao, json, clock)
    private val applier = FakePullApplier()
    private val repair = FakeOrphanRepair(outboxDao, outboxWriter)
    private val scheduler = RecordingScheduler()
    private val tokenStore = FakeTokenStore(localToken = TOKEN)

    /**
     * §9's ops share the queue and not the request, so the
     * engine has to split the batch on them. These record what it routed here and let a test say
     * what came of it.
     */
    private val dispatchedPhotoRows = mutableListOf<Long>()
    private var photoAnswer = PhotoDispatch.MOVED
    private var manifestRefreshes = 0
    private val photoOps =
        PhotoOps { row ->
            dispatchedPhotoRows += row.id
            if (photoAnswer == PhotoDispatch.MOVED) outboxDao.deleteByIds(listOf(row.id))
            photoAnswer
        }

    private fun engine(
        scope: CoroutineScope,
        pendingIdentity: PendingIdentityLinker = NoPendingIdentityLinker,
    ) = SyncEngine(
        outboxDao = outboxDao,
        syncStateDao = syncStateDao,
        shopDao = shopDao,
        eventSink = appEventDao,
        api = api,
        calls = ApiCaller(json),
        codec = codec,
        applier = applier,
        repair = repair,
        photos = photoOps,
        photoManifest = { manifestRefreshes++ },
        clockWarning = ClockWarning(appStateDao, clock),
        scheduler = scheduler,
        tokenStore = tokenStore,
        clock = clock,
        scope = scope,
        pendingIdentity = pendingIdentity,
    )

    // --- §9's photo ops, which share the queue and not the request ------------------------

    private fun photoOp() =
        outboxDao.seed(
            "upload_photo",
            json.encodeToString(
                dev.pocketledger.app.data.local.outbox.UploadPhotoPayload(
                    id = "photo-1",
                    clientTs = "2026-07-27T10:00:00Z",
                    slot = "nameboard",
                    shopId = SHOP,
                    localPath = "/tmp/photo-1",
                    contentType = "image/jpeg",
                ),
            ),
        )

    @Test
    fun `a photo op is dispatched to the photo endpoints, never into a push batch`() =
        runTest {
            val row = photoOp()
            api.onPush = { pushOk() }

            engine(backgroundScope).syncNow()

            assertEquals(listOf(row.id), dispatchedPhotoRows)
            // The whole point of the split: no /sync/push request ever carries a photo op.
            assertTrue(api.pushedBatches.all { batch -> batch.ops.none { it["op"].toString().contains("photo") } })
        }

    @Test
    fun `a ledger op ahead of a photo op still goes in its own batch`() =
        runTest {
            customerOp()
            val photo = photoOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER)) }

            engine(backgroundScope).syncNow()

            // The customer went first — §6's ordering is preserved across the split — and the photo
            // was dispatched afterwards rather than being lifted out of the queue ahead of it.
            assertEquals(1, api.pushedBatches.size)
            assertEquals(listOf(photo.id), dispatchedPhotoRows)
        }

    @Test
    fun `a held photo stops the cycle rather than letting the op behind it overtake`() =
        runTest {
            photoOp()
            customerOp()
            photoAnswer = PhotoDispatch.HELD
            api.onPush = { pushOk(accepted = listOf(CUSTOMER)) }

            engine(backgroundScope).syncNow()

            // Nothing was pushed: the customer op sits behind a photo whose parent has not landed,
            // and ordering means it waits too.
            assertTrue(api.pushedBatches.isEmpty())
        }

    @Test
    fun `an offline photo op takes the whole cycle offline`() =
        runTest {
            photoOp()
            photoAnswer = PhotoDispatch.OFFLINE

            val result = engine(backgroundScope).syncNow()

            assertEquals(SyncResult.Failed(offline = true), result)
        }

    @Test
    fun `the photo manifest is fetched on a full pull and not on an ordinary write`() =
        runTest {
            api.onPush = { pushOk() }
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()
            // An ordinary cycle owes no manifest: the list changes about twice a year and asking
            // for it per write would be a request per entry.
            assertEquals(0, manifestRefreshes)

            engine(backgroundScope).syncNow(fullPull = true)
            // §9: the manifest is a restore concern, not a per-write one.
            assertEquals(1, manifestRefreshes)
        }

    private fun customerOp(id: String = CUSTOMER) =
        outboxDao.seed(
            "upsert_customer",
            json.encodeToString(
                UpsertCustomerPayload(
                    id = id,
                    clientTs = "2026-07-27T09:00:00Z",
                    shopId = SHOP,
                    name = "Ramesh",
                    phoneE164 = null,
                    status = "active",
                ),
            ),
        )

    private fun entryOp(
        id: String = ENTRY,
        customerId: String = CUSTOMER,
        attempts: Int = 0,
    ) = outboxDao.seed(
        "upsert_entry",
        json.encodeToString(
            UpsertEntryPayload(
                id = id,
                clientTs = "2026-07-27T09:05:00Z",
                customerId = customerId,
                shopId = SHOP,
                direction = "given",
                amountPaise = 50_000,
                entryDate = "2026-07-27",
                note = null,
                noteSource = null,
                kind = "normal",
                supersedesId = null,
            ),
        ),
        attempts = attempts,
    )

    // --- the batch, and its order (D5, §6) ------------------------------------------------

    @Test
    fun `ops are sent in outbox insertion order`() =
        runTest {
            customerOp()
            entryOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER, ENTRY)) }
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()

            val sent =
                api.pushedBatches
                    .single()
                    .ops
                    .map { it["id"]!!.toString().trim('"') }
            assertEquals(listOf(CUSTOMER, ENTRY), sent)
        }

    @Test
    fun `every op carries its section 3_4 op name`() =
        runTest {
            customerOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER)) }
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()

            val op =
                api.pushedBatches
                    .single()
                    .ops
                    .single()
            assertEquals("\"upsert_customer\"", op["op"].toString())
            // The payload is spliced, not rebuilt: what the merchant's write produced is still here.
            assertEquals("\"Ramesh\"", op["name"].toString())
        }

    @Test
    fun `an accepted op leaves the outbox`() =
        runTest {
            customerOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER)) }
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()

            assertTrue(outboxDao.rows.isEmpty())
        }

    /** D4, from the client side: a retried push must not lose an op the server never mentioned. */
    @Test
    fun `an op the server acknowledged neither way stays queued`() =
        runTest {
            customerOp()
            api.onPush = { pushOk(accepted = emptyList()) }

            engine(backgroundScope).syncNow()

            assertEquals(1, outboxDao.rows.size)
        }

    /**
     * Two ops can share an entity id in one batch — an offline create followed by a delete — and
     * §3.4 keys the response on the id, not on the op. Rejected has to win, because keeping an
     * applied op costs a no-op retry while dropping an unapplied one loses a write.
     */
    @Test
    fun `a uuid in both accepted and rejected is kept`() =
        runTest {
            customerOp()
            api.onPush = {
                pushOk(
                    accepted = listOf(CUSTOMER),
                    rejected = listOf(RejectionDto(CUSTOMER, "missing_parent")),
                )
            }

            engine(backgroundScope).syncNow()

            assertEquals(1, outboxDao.rows.size)
        }

    // --- offline (§6, invariant 1) ---------------------------------------------------------

    @Test
    fun `a network failure keeps every op and schedules a retry`() =
        runTest {
            customerOp()
            api.onPush = { networkFailure() }

            val result = engine(backgroundScope).syncNow()

            assertEquals(SyncResult.Failed(offline = true), result)
            assertEquals(1, outboxDao.rows.size)
            assertEquals(listOf(1), scheduler.scheduled)
        }

    @Test
    fun `a retry that fails again moves one rung along the ladder`() =
        runTest {
            customerOp()
            api.onPush = { networkFailure() }

            engine(backgroundScope).syncNow(attempt = 3)

            assertEquals(listOf(4), scheduler.scheduled)
        }

    /**
     * A retry must not cancel the run that is scheduling it.
     *
     * WorkManager counts a running worker as uncompleted work under its unique name, so a
     * replace-policy enqueue from inside the worker cancels its own coroutine mid-cycle. Found on
     * the emulator during phase 4's completion test, where a successful drain was logged as
     * `JobCancellationException` and reported as a failure.
     */
    @Test
    fun `a retry scheduled from inside the worker queues behind it`() =
        runTest {
            customerOp()
            api.onPush = { networkFailure() }

            engine(backgroundScope).syncNow(attempt = 1, fromWorker = true)

            assertEquals(listOf(2), scheduler.scheduledAfterRun)
            assertTrue(scheduler.scheduled.isEmpty())
        }

    @Test
    fun `a worker cycle that succeeds does not cancel itself`() =
        runTest {
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow(fromWorker = true)

            assertEquals(0, scheduler.cancels)
        }

    @Test
    fun `a successful cycle cancels any outstanding retry`() =
        runTest {
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()

            assertTrue(scheduler.scheduled.isEmpty())
            assertEquals(1, scheduler.cancels)
        }

    /** §4.4 has not finished. There is no identity to push under, and no retry can create one. */
    @Test
    fun `nothing is pushed before a device token exists`() =
        runTest {
            tokenStore.localToken = null
            customerOp()

            val result = engine(backgroundScope).syncNow()

            assertEquals(SyncResult.NotReady, result)
            assertTrue(api.pushedBatches.isEmpty())
            assertTrue(scheduler.scheduled.isEmpty())
        }

    @Test
    fun `connectivity regained links the local parents then drains offline rows exactly once`() =
        runTest {
            tokenStore.localToken = null
            val mirror = FakeAccountMirror()
            val linker =
                LocalIdentityLinker(
                    tokenStore = tokenStore,
                    deviceInfo = FakeDeviceInfo(),
                    api = api,
                    calls = ApiCaller(json),
                    accountMirror = mirror,
                    attribution = NoAttributionGateway,
                    integrity = NoIntegrityGateway,
                )
            customerOp()
            entryOp()
            api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
            api.onCreate = { createOk() }
            api.onPush = { pushOk(accepted = listOf(CUSTOMER, ENTRY)) }
            api.onPull = { _, _ -> pullOk() }
            val subject = engine(backgroundScope, linker)

            assertEquals(SyncResult.Synced, subject.syncNow())
            assertEquals(SyncResult.Synced, subject.syncNow())

            assertEquals(1, api.createCalls)
            assertEquals(1, api.probeCalls)
            assertEquals(1, api.pushedBatches.size)
            assertEquals(
                listOf(CUSTOMER, ENTRY),
                api.pushedBatches
                    .single()
                    .ops
                    .map { it["id"].toString().trim('"') },
            )
            assertTrue(outboxDao.rows.isEmpty())
            assertEquals(0, mirror.clearCount)
        }

    @Test
    fun `a server error is not reported as offline`() =
        runTest {
            customerOp()
            api.onPush = { envelope(500, "server_error") }

            val result = engine(backgroundScope).syncNow()

            assertEquals(SyncResult.Failed(offline = false), result)
        }

    // --- pull (§6) --------------------------------------------------------------------------

    @Test
    fun `a push is followed by a pull of the shop it touched`() =
        runTest {
            customerOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER), shopVersions = mapOf(SHOP to 1)) }
            api.onPull = { _, _ -> pullOk(version = 1) }

            engine(backgroundScope).syncNow()

            assertEquals(listOf(SHOP to 0L), api.pulled)
        }

    /** Push first, then pull: a pull that ran first would write the server's older copy over a
     * local edit that has not been sent yet, and the merchant would watch it flicker back. */
    @Test
    fun `the push happens before the pull`() =
        runTest {
            customerOp()
            var pushedFirst = false
            api.onPush = {
                pushedFirst = api.pulled.isEmpty()
                pushOk(accepted = listOf(CUSTOMER), shopVersions = mapOf(SHOP to 1))
            }
            api.onPull = { _, _ -> pullOk(version = 1) }

            engine(backgroundScope).syncNow()

            assertTrue(pushedFirst)
        }

    @Test
    fun `a shop already at the server version is not pulled again`() =
        runTest {
            syncStateDao.cursors[SHOP] = 4
            customerOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER), shopVersions = mapOf(SHOP to 4)) }

            engine(backgroundScope).syncNow()

            assertTrue(api.pulled.isEmpty())
        }

    @Test
    fun `has_more pages until the server says it is done`() =
        runTest {
            var page = 0
            api.onPull = { _, since ->
                page++
                syncStateDao.cursors[SHOP] = since + 1
                pullOk(version = since + 1, hasMore = page < 3)
            }

            engine(backgroundScope).syncNow(fullPull = true).also { assertEquals(SyncResult.Synced, it) }

            assertEquals(3, applier.pages.size)
        }

    /** A shop this device has and the server does not — its `upsert_shop` has not landed yet. The
     * push will fix that; retrying the pull cannot. */
    @Test
    fun `a 404 on one shop is not a failed cycle`() =
        runTest {
            api.onPull = { _, _ -> envelope(404, "not_found") }

            val result = engine(backgroundScope).syncNow()

            assertEquals(SyncResult.Synced, result)
            assertTrue(scheduler.scheduled.isEmpty())
        }

    // --- clock skew (§7.5) ------------------------------------------------------------------

    @Test
    fun `clock_skew on the push response raises the warning once`() =
        runTest {
            customerOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER), clockSkew = true) }
            api.onPull = { _, _ -> pullOk() }
            val engine = engine(backgroundScope)

            engine.syncNow()
            val warning = ClockWarning(appStateDao, clock)

            assertTrue(appStateDao.values.containsKey("clock_warning_shown_at"))
            // Inside the 24h window, a second skew shows nothing.
            warning.onPushResponse(clockSkew = true)
            assertFalse(warning.visible.value)
        }

    @Test
    fun `no skew leaves the warning alone`() =
        runTest {
            customerOp()
            api.onPush = { pushOk(accepted = listOf(CUSTOMER)) }
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()

            assertTrue(appStateDao.values.isEmpty())
        }

    // --- missing_parent: repair, then drop (§6) ------------------------------------------------

    /**
     * The whole repair, against a server that behaves like the real one: it refuses an entry whose
     * customer it has never seen, and accepts both once the customer arrives first.
     *
     * The assertion is on the *second* batch. The parent has to be in front of the orphan in it, or
     * the server would refuse the entry a second time for exactly the same reason.
     */
    @Test
    fun `missing_parent re-enqueues the parent ahead of the orphan`() =
        runTest {
            entryOp()
            repair.parentFor = { customerParent() }
            var customerKnown = false
            api.onPush = { request ->
                val ids = request.ops.map { it["id"].toString().trim('"') }
                if (CUSTOMER in ids) customerKnown = true
                pushOk(
                    accepted = ids.filter { it == CUSTOMER || customerKnown },
                    rejected = ids.filter { it == ENTRY && !customerKnown }.map { RejectionDto(it, "missing_parent") },
                )
            }
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()

            assertEquals(2, api.pushedBatches.size)
            val second = api.pushedBatches[1].ops.map { it["op"].toString().trim('"') }
            assertEquals(listOf("upsert_customer", "upsert_entry"), second)
            assertEquals(1, repair.repairs)
            // Both landed on the retry, so nothing is left waiting and nothing was dropped.
            assertTrue(outboxDao.rows.isEmpty())
        }

    @Test
    fun `the orphan keeps its attempt count when it is moved`() =
        runTest {
            entryOp(attempts = 2)
            repair.parentFor = { customerParent() }
            var pushes = 0
            api.onPush = {
                pushes++
                // The second push never reaches the server, so the cycle stops with the repaired
                // queue on disk and the moved op's counter visible.
                if (pushes > 1) networkFailure()
                pushOk(rejected = listOf(RejectionDto(ENTRY, "missing_parent")))
            }

            engine(backgroundScope).syncNow()

            val moved = outboxDao.rows.single { it.op == "upsert_entry" }
            assertEquals(3, moved.attempts)
        }

    /**
     * §6's five-strike drop, end to end in one test.
     *
     * The op stops being sent. It is **not deleted**, the cursor is reset so the next cycle re-pulls
     * the shop, and a `sync_failed` event carries the reason. What is deliberately absent is any
     * touch of the ledger row the op described — that stays, because dropping it would be a hard
     * delete and invariant 3 has no exception for this path.
     */
    @Test
    fun `an op that has failed five times stops being sent but is not deleted`() =
        runTest {
            entryOp(attempts = 4)
            repair.parentFor = { customerParent() }
            api.onPush = { pushOk(rejected = listOf(RejectionDto(ENTRY, "missing_parent"))) }
            syncStateDao.cursors[SHOP] = 9

            engine(backgroundScope).syncNow()

            val dropped = outboxDao.rows.single()
            assertEquals(OutboxDao.MAX_ATTEMPTS, dropped.attempts)
            assertEquals(0, repair.repairs)
            assertEquals(0L, syncStateDao.cursors[SHOP])
        }

    @Test
    fun `a dropped op is never sent again`() =
        runTest {
            entryOp(attempts = OutboxDao.MAX_ATTEMPTS)
            api.onPull = { _, _ -> pullOk() }

            engine(backgroundScope).syncNow()

            assertTrue(api.pushedBatches.isEmpty())
        }

    /** §10's `sync_failed`, with the `reason` prop the 2026-07-27 entry added. */
    @Test
    fun `a drop is recorded as a sync_failed event`() =
        runTest {
            entryOp(attempts = 4)
            repair.parentFor = { customerParent() }
            api.onPush = { pushOk(rejected = listOf(RejectionDto(ENTRY, "missing_parent"))) }

            engine(backgroundScope).syncNow()

            val event = appEventDao.events.single()
            assertEquals("sync_failed", event.name)
            val props = event.props.orEmpty()
            assertTrue(props.contains("\"reason\":\"missing_parent\""), props)
            assertTrue(props.contains("\"attempts\":5"), props)
        }

    /** No retry can make the server change its mind, so this one skips the ladder entirely. */
    @Test
    fun `validation_failed is dropped without five attempts`() =
        runTest {
            entryOp()
            api.onPush = { pushOk(rejected = listOf(RejectionDto(ENTRY, "validation_failed"))) }

            engine(backgroundScope).syncNow()

            assertEquals(OutboxDao.MAX_ATTEMPTS, outboxDao.rows.single().attempts)
            val props =
                appEventDao.events
                    .single()
                    .props
                    .orEmpty()
            assertTrue(props.contains("\"reason\":\"validation_failed\""), props)
        }

    @Test
    fun `an op with no parent to repair counts the strike instead`() =
        runTest {
            entryOp()
            repair.parentFor = { null }
            api.onPush = { pushOk(rejected = listOf(RejectionDto(ENTRY, "missing_parent"))) }

            engine(backgroundScope).syncNow()

            assertEquals(1, outboxDao.rows.single().attempts)
            assertTrue(appEventDao.events.isEmpty())
        }

    /** §3.1: *"sync_conflict — full re-pull for that shop."* */
    @Test
    fun `sync_conflict resets the cursor so the next cycle pulls in full`() =
        runTest {
            syncStateDao.cursors[SHOP] = 12
            customerOp()
            api.onPush = { envelope(409, "sync_conflict") }

            engine(backgroundScope).syncNow()

            assertEquals(0L, syncStateDao.cursors[SHOP])
        }

    private fun customerParent() =
        UpsertCustomerPayload(
            id = CUSTOMER,
            clientTs = "2026-07-27T09:00:00Z",
            shopId = SHOP,
            name = "Ramesh",
            phoneE164 = null,
            status = "active",
        )
}
