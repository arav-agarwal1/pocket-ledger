package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.local.entity.OutboxEntity
import dev.pocketledger.app.data.local.outbox.OutboxPayload
import dev.pocketledger.app.data.remote.dto.PullResponseDto

/**
 * What a screen and a ledger write need from sync, without either of them depending on the engine.
 *
 * `LedgerWriter` is the app's only write path and §6's first trigger is *"every local write"*, so
 * it has to be able to ask for a sync — but it must not depend on the thing that pushes, or the
 * dependency runs backwards through the whole data layer. This interface is that seam, and it is
 * also what lets the ledger tests keep running without a network stack.
 */
interface SyncTrigger {
    /**
     * Ask for a cycle. Returns immediately; the cycle runs on its own scope.
     *
     * Requests coalesce — a merchant adding five entries in twenty seconds produces one cycle per
     * idle moment, not five queued ones. [fullPull] forces a pull of every shop even when nothing
     * was pushed, which is what a cold start needs to pick up anything the server has that this
     * device does not.
     */
    fun requestSync(fullPull: Boolean = false)
}

/**
 * A cycle the caller waits for. Implemented by `SyncEngine`, and used by exactly one caller.
 *
 * §4.4's identity change clears the local mirror, and the one class of row that clearing destroys
 * for good is an op that never reached the server. Where a token for the old account is still held,
 * those ops can still be sent — so they are, and the caller blocks until they have been. Every other
 * trigger in §6 is fire-and-forget for good reason; this one cannot be, because what happens next
 * deletes the evidence.
 */
interface OutboxDrain {
    /** True when the queue is empty afterwards — the only condition under which clearing is safe. */
    suspend fun drainNow(): Boolean
}

/**
 * §6: *"States shown: `backup_synced` / `backup_pending` / `backup_offline`."* Three, and no others.
 *
 * §6 also says the chip is the only indicator — *"never surface a sync failure as a blocking
 * dialog"* — so this is the whole vocabulary the merchant ever sees about sync.
 */
enum class SyncStatus {
    /** Nothing is waiting: the outbox is empty, dropped ops included. */
    SYNCED,

    /** Something is queued, or something was dropped and will never go. */
    PENDING,

    /** The last cycle could not reach the server at all. `backup_offline` is "waiting for internet". */
    OFFLINE,
}

/** How one cycle ended. Only [Failed] schedules a retry. */
sealed interface SyncResult {
    /** No device token yet — §4.4 has not finished. Nothing to sync against, and nothing to retry. */
    data object NotReady : SyncResult

    data object Synced : SyncResult

    data class Failed(
        val offline: Boolean,
    ) : SyncResult
}

/**
 * The §6 backoff ladder — *"2s, 8s, 30s, 2m, 10m, capped"* — for a retry scheduled after a failed
 * cycle. The tail of it is why sync retries are WorkManager's job: a ten-minute wait does not
 * survive a process that Android has already killed.
 */
val BACKOFF_MILLIS = longArrayOf(2_000, 8_000, 30_000, 120_000, 600_000)

fun backoffMillis(attempt: Int): Long = BACKOFF_MILLIS[attempt.coerceIn(0, BACKOFF_MILLIS.lastIndex)]

/**
 * Schedules the next attempt after a failed cycle.
 *
 * An interface so the engine can be tested on the JVM: WorkManager needs a real Android context and
 * an initialised runtime, and the thing worth testing is *when* a retry is asked for, not what
 * schedules it.
 */
interface SyncRetryScheduler {
    /**
     * From the app: replace whatever retry was outstanding, because this attempt supersedes it.
     */
    fun scheduleRetry(attempt: Int)

    /**
     * From inside the retry itself, which is a different thing and must not be written as the same
     * call.
     *
     * Scheduling the next rung with a replace-the-unique-name policy would cancel the run doing the
     * scheduling — WorkManager counts a running worker as uncompleted work under that name. The
     * cancellation lands mid-cycle, and a cycle that actually succeeded gets reported as a failure.
     * Seen for real on the emulator during phase 4's completion test.
     */
    fun scheduleRetryAfterThisRun(attempt: Int)

    fun cancelRetry()
}

/**
 * Writes one page of a pull onto the device. Implemented by [RoomPullApplier].
 *
 * An interface for the same reason `AccountMirror` is one: what is worth testing here is the
 * decision tree above it — which ops leave the outbox, which are repaired, which are dropped — and
 * that tree should not need a Room database and a device to run against. The Room implementation
 * has its own instrumented tests, where the transaction and the SQL are real.
 */
interface PullApplier {
    suspend fun apply(page: PullResponseDto)
}

/**
 * §9's two photo ops, which share the outbox and not the request. Implemented by [PhotoOutboxOps].
 *
 * They leave the `/sync/push` batch and therefore leave §6's
 * insertion-order guarantee with it, which is why [dispatch] can answer [PhotoDispatch.HELD]: an
 * upload whose shop has not reached the server has no `missing_parent` to be rejected with, so the
 * client refuses to send it rather than discovering the problem at the server.
 */
fun interface PhotoOps {
    suspend fun dispatch(row: OutboxEntity): PhotoDispatch
}

/** What one photo op did, in the vocabulary [SyncEngine]'s push loop needs. */
enum class PhotoDispatch {
    /** Sent, or dead-lettered. Either way the queue has changed and the cycle carries on. */
    MOVED,

    /** Its parent has not reached the server. Nothing behind it may overtake it. */
    HELD,

    /** No usable connection — the whole cycle is offline. */
    OFFLINE,

    /** The server refused it in a way a retry might fix. The cycle backs off. */
    FAILED,
}

/**
 * §9's restore manifest. An interface for the same reason [PullApplier] is one — the cycle's
 * decisions are worth testing on the JVM and a `PhotoRepository` needs Room, a filesystem and a
 * network stack to exist at all.
 */
fun interface PhotoManifestRefresh {
    suspend fun refresh()
}

/** §6's repair-before-drop. Implemented by [RoomOrphanRepair]. */
interface OrphanRepair {
    /**
     * Re-queues [row]'s parent in front of it, carrying [attempts] onto the moved orphan.
     *
     * Returns false when there is no parent to send — either the op has none, or the local row is
     * gone too. The caller then just counts the attempt, and the five-strike drop applies.
     */
    suspend fun enqueueParentAhead(
        row: OutboxEntity,
        payload: OutboxPayload,
        attempts: Int,
    ): Boolean
}
