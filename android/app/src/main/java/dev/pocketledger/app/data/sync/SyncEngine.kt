package dev.pocketledger.app.data.sync

import android.util.Log
import dev.pocketledger.app.data.identity.NoPendingIdentityLinker
import dev.pocketledger.app.data.identity.OfflineReason
import dev.pocketledger.app.data.identity.PendingIdentityLinker
import dev.pocketledger.app.data.identity.PendingIdentityResult
import dev.pocketledger.app.data.identity.TokenStore
import dev.pocketledger.app.data.local.dao.OutboxDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.data.local.dao.SyncStateDao
import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.outbox.OutboxCodec
import dev.pocketledger.app.data.local.outbox.isLedgerOp
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiErrorCode
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.PushRequestDto
import dev.pocketledger.app.data.remote.dto.PushResponseDto
import dev.pocketledger.app.data.remote.dto.RejectReason
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.di.ApplicationScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §6, on the device: drain the outbox, then pull what the server has that this phone
 * does not.
 *
 * ### One cycle is push-then-pull, and the order is not arbitrary
 *
 * A pull writes the server's rows over the local mirror. If it ran first, a row the merchant edited
 * thirty seconds ago and has not pushed yet would be overwritten by the server's older copy, the
 * pending op would then re-apply it, and he would watch his own correction disappear and come back.
 * Pushing first means the server already holds everything this device knows before anything is
 * written back over it.
 *
 * ### Triggers, and the one that needs WorkManager
 *
 * §6: *"Every local write, app foreground, connectivity regained. Not a timer."* The first two are
 * in-process ([requestSync] from `LedgerWriter` and from the activity's `onStart`). The third only
 * partly is: a merchant who writes an entry in a dead zone and swipes the app away is offline with a
 * queued op and no live process, and nothing in-process can wake for him. That is what
 * [SyncRetryScheduler] is for — a one-shot request with a connectivity constraint, never a periodic
 * one, which would be the timer §6 rules out.
 *
 * ### Failure is never in the merchant's way
 *
 * §6: *"Never surface a sync failure as a blocking dialog; the header chip is the only indicator."*
 * Nothing in here throws at a caller, and [status] is the entire surface.
 */
@Singleton
class SyncEngine
    @Inject
    constructor(
        private val outboxDao: OutboxDao,
        private val syncStateDao: SyncStateDao,
        private val shopDao: ShopDao,
        private val eventSink: EventSink = NoOpEventSink,
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val codec: OutboxCodec,
        private val applier: PullApplier,
        private val repair: OrphanRepair,
        private val photos: PhotoOps,
        private val photoManifest: PhotoManifestRefresh,
        private val clockWarning: ClockWarning,
        private val scheduler: SyncRetryScheduler,
        private val tokenStore: TokenStore,
        private val clock: Clock,
        @param:ApplicationScope private val scope: CoroutineScope,
        private val deviceRefresh: DeviceRefresh = NoOpDeviceRefresh,
        private val eventDrain: EventDrain = NoOpEventDrain,
        private val pendingIdentity: PendingIdentityLinker = NoPendingIdentityLinker,
    ) : SyncTrigger,
        OutboxDrain {
        private val requests = Channel<Unit>(Channel.CONFLATED)
        private val cycleLock = Mutex()
        private val offline = MutableStateFlow(false)

        @Volatile
        private var fullPullPending = false

        /**
         * §6's three chip states.
         *
         * The count includes dead-lettered ops, so a dropped op keeps the chip off `backup_synced`
         * requires that divergence to be visible rather than
         * silent, and "everything is saved" would be a lie while one is on disk.
         */
        val status: StateFlow<SyncStatus> =
            combine(outboxDao.observeCount(), offline) { queued, isOffline ->
                when {
                    isOffline -> SyncStatus.OFFLINE
                    queued > 0 -> SyncStatus.PENDING
                    else -> SyncStatus.SYNCED
                }
            }.stateIn(scope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), SyncStatus.SYNCED)

        init {
            // A conflated channel is the coalescing: a merchant adding five entries in a row queues
            // one more cycle, not five. Serialising them also means no two cycles can be pushing the
            // same outbox rows at once.
            scope.launch {
                for (unused in requests) {
                    syncNow()
                }
            }
        }

        override fun requestSync(fullPull: Boolean) {
            if (fullPull) fullPullPending = true
            requests.trySend(Unit)
        }

        /**
         * One cycle, awaited — §4.4's identity change, and nothing else.
         *
         * Reports on the *queue*, not on the cycle: a push that failed after emptying the outbox is
         * a safe state to clear from, and a cycle that "succeeded" while a dead-lettered op sits on
         * disk is not. The caller is about to delete these rows, so the only question worth
         * answering is whether any of them are still here.
         */
        override suspend fun drainNow(): Boolean {
            syncNow()
            return outboxDao.countAll() == 0
        }

        /**
         * Runs one cycle and schedules the next attempt if it failed.
         *
         * [attempt] is the position on §6's ladder, and it belongs to a *retry chain*: an in-process
         * trigger starts at zero because a new write or a foreground is a new reason to try, while a
         * retry that fails again moves one rung along.
         */
        suspend fun syncNow(
            attempt: Int = 0,
            fullPull: Boolean = false,
            fromWorker: Boolean = false,
        ): SyncResult =
            cycleLock.withLock {
                if (fullPull) fullPullPending = true
                val result =
                    try {
                        runCycle()
                    } catch (cancellation: CancellationException) {
                        // Never swallowed. Cancellation is the caller going away — the app closing
                        // the scope, or WorkManager stopping the worker — and turning it into a
                        // "failed cycle" would schedule a retry for something nobody asked for.
                        throw cancellation
                    } catch (failure: Exception) {
                        // Everything else stays here. §6 gives the chip and nothing else; no sync
                        // problem reaches a caller, and none blocks the merchant.
                        Log.w(TAG, "sync cycle failed unexpectedly", failure)
                        SyncResult.Failed(offline = false)
                    }

                when (result) {
                    is SyncResult.Failed -> {
                        offline.value = result.offline
                        if (fromWorker) {
                            scheduler.scheduleRetryAfterThisRun(attempt + 1)
                        } else {
                            scheduler.scheduleRetry(attempt + 1)
                        }
                    }

                    else -> {
                        offline.value = false
                        // Not from the worker: the only outstanding retry under that name is this
                        // run, and cancelling it would cancel the coroutine still returning from it.
                        if (!fromWorker) scheduler.cancelRetry()
                    }
                }
                result
            }

        private suspend fun runCycle(): SyncResult {
            if (tokenStore.local() == null) {
                // Local-first §4.2: connectivity regained may be the first time the server exists,
                // including from WorkManager after the UI process that created the rows died.
                // Link the same parent ids, then continue this cycle so the queued rename,
                // customers and entries land in insertion order.
                when (val link = pendingIdentity.resolve()) {
                    is PendingIdentityResult.Linked -> {
                        if (tokenStore.local() == null) return SyncResult.NotReady
                    }

                    is PendingIdentityResult.LocalOnly ->
                        return SyncResult.Failed(
                            offline = link.reason == OfflineReason.NO_NETWORK,
                        )

                    is PendingIdentityResult.Conflict ->
                        return SyncResult.Failed(offline = false)

                    is PendingIdentityResult.MatchFound,
                    PendingIdentityResult.Unavailable,
                    -> return SyncResult.NotReady
                }
            }

            when (deviceRefresh.refreshIfDue()) {
                DeviceRefreshResult.READY -> Unit
                DeviceRefreshResult.OFFLINE -> return SyncResult.Failed(offline = true)
                DeviceRefreshResult.REFUSED -> return SyncResult.Failed(offline = false)
            }

            val fullPull = fullPullPending
            fullPullPending = false

            val pushed = pushEverything()
            if (pushed is PushOutcome.Failed) {
                fullPullPending = fullPullPending || fullPull
                return SyncResult.Failed(offline = pushed.offline)
            }

            val versions = (pushed as PushOutcome.Done).shopVersions
            for (shopId in shopsToPull(versions, fullPull)) {
                val failure = pullShop(shopId)
                if (failure != null) {
                    fullPullPending = fullPullPending || fullPull
                    return failure
                }
            }

            // §9: *"Photos are not part of `/sync/pull`. After a restore the app calls
            // `GET /v1/photos` for the manifest."* A full pull is what a restore looks like from
            // here, and it is the only cycle that owes the manifest — asking on every ordinary write
            // would be a request per entry for a list that changes about twice a year.
            if (fullPull) photoManifest.refresh()

            // §10 is best-effort. Its own retry ceiling lives in EventOutbox and its failure never
            // changes the ledger cycle's result or reaches the merchant.
            eventDrain.drain()

            return SyncResult.Synced
        }

        // --- push ---------------------------------------------------------------------------

        private sealed interface PushOutcome {
            data class Done(
                val shopVersions: Map<String, Long>,
            ) : PushOutcome

            data class Failed(
                val offline: Boolean,
            ) : PushOutcome
        }

        private suspend fun pushEverything(): PushOutcome {
            val versions = mutableMapOf<String, Long>()
            var skewed = false

            var batches = 0
            while (batches++ < MAX_BATCHES_PER_CYCLE) {
                val queued = outboxDao.take(BATCH_SIZE)
                if (queued.isEmpty()) break

                // §9's two photo ops share this queue and not this request — the bytes go to
                // `POST /v1/photos`. The queue is still walked
                // strictly in order: a photo op interrupts the batch where it sits rather than being
                // lifted out of it, so a customer written before a photo still reaches the server
                // first.
                val batch = queued.takeWhile { it.isLedgerOp() }
                if (batch.isEmpty()) {
                    when (photos.dispatch(queued.first())) {
                        PhotoDispatch.MOVED -> continue
                        PhotoDispatch.OFFLINE -> return PushOutcome.Failed(offline = true)
                        PhotoDispatch.FAILED -> return PushOutcome.Failed(offline = false)
                        // Its parent has not landed. Everything behind it waits too — that is what
                        // ordering means — and the next cycle tries again once the parent is sent.
                        PhotoDispatch.HELD -> break
                    }
                }

                // Ops go in outbox order, exactly as taken. D5: never reorder, never parallelise.
                val ops = batch.mapNotNull(codec::toWireOp)
                if (ops.size != batch.size) {
                    // A payload this build cannot parse would otherwise sit at the head of the queue
                    // forever and block every op behind it. Dead-letter it and carry on.
                    dropUnsendable(batch)
                    continue
                }

                when (val result = calls.call { api.push(PushRequestDto(ops)) }) {
                    is ApiResult.NoNetwork -> return PushOutcome.Failed(offline = true)

                    is ApiResult.Failure -> return pushFailure(result.code)

                    is ApiResult.Success -> {
                        versions.putAll(result.body.shopVersions)
                        skewed = skewed || result.body.clockSkew
                        if (!applyPushResponse(batch, result.body)) break
                    }
                }
            }

            clockWarning.onPushResponse(skewed)
            return PushOutcome.Done(versions)
        }

        private suspend fun pushFailure(code: ApiErrorCode): PushOutcome {
            if (code == ApiErrorCode.SYNC_CONFLICT) {
                // §3.1's prescribed response, and the only one: full re-pull for that shop. It
                // merges, so nothing local is at risk from doing it more widely than needed.
                Log.w(TAG, "sync_conflict on push; scheduling a full re-pull")
                requestFullRePull()
            }
            return PushOutcome.Failed(offline = false)
        }

        /**
         * Matches a push response back onto the rows that produced it.
         *
         * Returns whether anything moved. A batch where nothing was accepted, repaired or dropped
         * has left the queue exactly as it was, and pushing it again inside the same cycle would ask
         * the same question and get the same answer.
         *
         * **A uuid appearing in both lists is treated as rejected.** Two ops can share an entity id
         * in one batch — an offline create followed by a delete — and §3.4 keys the response on the
         * id rather than on the op. Keeping the op is the recoverable reading: a retry of an applied
         * op is a no-op by design, while dropping an unapplied one loses a write.
         */
        private suspend fun applyPushResponse(
            batch: List<OutboxEntity>,
            response: PushResponseDto,
        ): Boolean {
            val accepted = response.accepted.toSet()
            val rejected = response.rejected.associateBy({ it.uuid }, { RejectReason.fromWire(it.reason) })
            val sent = mutableListOf<Long>()
            var moved = false

            for (row in batch) {
                val entityId = codec.entityId(row)
                when {
                    entityId == null -> {
                        sent += row.id
                    }

                    rejected.containsKey(entityId) -> {
                        moved = handleRejection(row, rejected[entityId]) || moved
                    }

                    entityId in accepted -> sent += row.id

                    else -> Log.w(TAG, "server acknowledged neither way: ${row.op} $entityId")
                }
            }

            if (sent.isNotEmpty()) {
                outboxDao.deleteByIds(sent)
                moved = true
            }
            return moved
        }

        /**
         * §6's `missing_parent` path: repair first, drop only as a last resort.
         *
         * `validation_failed` skips straight to the drop. It is not a race and no retry improves it
         * — the server has refused this op on its contents, and it will refuse it identically
         * forever.
         */
        private suspend fun handleRejection(
            row: OutboxEntity,
            reason: RejectReason?,
        ): Boolean {
            val attempts = row.attempts + 1
            val payload = codec.decode(row)

            if (reason != RejectReason.MISSING_PARENT || payload == null) {
                dropOp(row, attempts, reason?.wire ?: "unknown")
                return true
            }

            if (attempts >= OutboxDao.MAX_ATTEMPTS) {
                dropOp(row, attempts, RejectReason.MISSING_PARENT.wire)
                return true
            }

            if (repair.enqueueParentAhead(row, payload, attempts)) return true

            // No parent to re-send — the local row is gone too. Count the strike and let the drop
            // arrive on schedule.
            outboxDao.setAttempts(row.id, attempts, clock.millis())
            return false
        }

        /**
         * Stops sending an op, and **keeps everything it described**.
         *
         * By design: the drop is of the op, never of the row. Invariant 3
         * has no exception for this path, so the entry or customer stays in the merchant's khata,
         * on screen, exactly where he left it. The row here is dead-lettered rather than deleted so
         * the divergence stays countable and the chip keeps saying `backup_pending`.
         *
         * The full re-pull that §6 pairs with the drop merges — see [PullApplier].
         */
        private suspend fun dropOp(
            row: OutboxEntity,
            attempts: Int,
            reason: String,
        ) {
            Log.w(TAG, "dropping ${row.op} after $attempts attempts ($reason); its row stays")
            outboxDao.setAttempts(row.id, maxOf(attempts, OutboxDao.MAX_ATTEMPTS), clock.millis())
            recordSyncFailed(attempts, reason)
            requestFullRePull()
        }

        private suspend fun dropUnsendable(batch: List<OutboxEntity>) {
            for (row in batch) {
                if (codec.toWireOp(row) == null) {
                    dropOp(row, OutboxDao.MAX_ATTEMPTS, "unparseable_payload")
                }
            }
        }

        /**
         * §10's `sync_failed`, with the `reason` prop added.
         *
         * This is the measurable half of a drop. Without it the condition is invisible in
         * aggregate, and how often it fires is the only number that says whether the repair path is
         * working.
         */
        private suspend fun recordSyncFailed(
            attempts: Int,
            reason: String,
        ) {
            eventSink.emit(
                name = "sync_failed",
                props = mapOf("attempts" to attempts, "reason" to reason),
            )
        }

        // --- pull ---------------------------------------------------------------------------

        /** Reset every cursor, so the next cycle pulls each shop in full. Merging, never replacing. */
        private suspend fun requestFullRePull() {
            shopDao.allIds().forEach { syncStateDao.resetCursor(it) }
            fullPullPending = true
        }

        /**
         * Which shops this cycle owes a pull.
         *
         * Ordinarily only the ones the push just moved, and only when the server's version is ahead
         * of the local cursor — which it always is straight after a write, and that is the point:
         * the pull is how `created_at`, `updated_at` and `version` come back for the rows this
         * device wrote (invariant 8 makes those the server's to assign).
         */
        private suspend fun shopsToPull(
            shopVersions: Map<String, Long>,
            fullPull: Boolean,
        ): List<String> {
            if (fullPull) return shopDao.allIds()
            return shopVersions
                .filter { (shopId, version) -> version > (syncStateDao.lastVersion(shopId) ?: 0L) }
                .keys
                .toList()
        }

        /** Pages through one shop. Returns null on success, or the failure that stopped it. */
        private suspend fun pullShop(shopId: String): SyncResult.Failed? {
            var pages = 0
            while (pages++ < MAX_PAGES_PER_SHOP) {
                val since = syncStateDao.lastVersion(shopId) ?: 0L
                when (val result = calls.call { api.pull(shopId, since, PULL_PAGE_SIZE) }) {
                    is ApiResult.NoNetwork -> return SyncResult.Failed(offline = true)

                    is ApiResult.Failure -> {
                        // A shop this device has and the server does not is not a sync failure —
                        // it is a shop whose `upsert_shop` has not landed yet, and retrying the
                        // pull cannot fix that. The push will.
                        if (result.code == ApiErrorCode.NOT_FOUND) return null
                        return SyncResult.Failed(offline = false)
                    }

                    is ApiResult.Success -> {
                        applier.apply(result.body)
                        if (!result.body.hasMore) return null
                    }
                }
            }
            Log.w(TAG, "stopped paging $shopId at $MAX_PAGES_PER_SHOP pages")
            return null
        }

        private companion object {
            const val TAG = "Sync"

            /** §6: *"Outbox batches up to 100 ops."* */
            const val BATCH_SIZE = 100

            /** §6: *"paged at 500"*. */
            const val PULL_PAGE_SIZE = 500

            /**
             * Both loops are bounded so a server that never stops saying "there is more" cannot hold
             * a cycle open forever. Reaching either is a defect, and the log line says so.
             */
            const val MAX_BATCHES_PER_CYCLE = 50
            const val MAX_PAGES_PER_SHOP = 200

            const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L
        }
    }
