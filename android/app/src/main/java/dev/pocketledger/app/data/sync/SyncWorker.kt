package dev.pocketledger.app.data.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The half of §6's triggers that an in-process engine cannot serve.
 *
 * *"Every local write, app foreground, connectivity regained."* The third one has a case the app
 * cannot cover from memory: a merchant writes an entry with no signal and swipes the app away. His
 * op is on disk, there is no process, and connectivity returning is an event nothing is listening
 * for. §6 also sizes the write-to-push window in seconds *because* that window is where the device
 * holds the only copy — so leaving it until he next opens the app is exactly the wrong answer.
 *
 * **`OneTimeWorkRequest`, never `PeriodicWorkRequest`.** §6 is explicit that sync is not a timer:
 * this is enqueued only when a cycle has actually failed, it carries a `CONNECTED` constraint so it
 * cannot wake into the same failure, and once a cycle succeeds nothing is scheduled at all.
 *
 * Dependencies come through a Hilt entry point rather than `@HiltWorker`. That needs no
 * `hilt-work` artifact, no `Configuration.Provider`, and no removal of the default WorkManager
 * initializer from the manifest — three moving parts avoided for one line of lookup.
 */
class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SyncWorkerEntryPoint {
        fun syncEngine(): SyncEngine
    }

    /**
     * Always [Result.success], including when the cycle failed.
     *
     * WorkManager's own retry would be a second backoff ladder next to §6's, and the two would
     * interleave. The engine schedules the next rung itself before this returns, so there is one
     * ladder and one place that owns it.
     *
     * `fromWorker = true` is what keeps that scheduling from cancelling this run — see
     * [SyncRetryScheduler.scheduleRetryAfterThisRun].
     */
    override suspend fun doWork(): Result {
        val engine =
            EntryPointAccessors
                .fromApplication(applicationContext, SyncWorkerEntryPoint::class.java)
                .syncEngine()

        val attempt = inputData.getInt(KEY_ATTEMPT, 0)
        val result = engine.syncNow(attempt = attempt, fromWorker = true)
        Log.i(TAG, "scheduled sync attempt $attempt -> $result")
        return Result.success()
    }

    companion object {
        const val KEY_ATTEMPT = "attempt"
        const val UNIQUE_WORK = "ledger-sync-retry"

        private const val TAG = "Sync"
    }
}

/**
 * §6's backoff ladder, expressed as a delayed one-shot with a connectivity constraint.
 *
 * One unique work name, and therefore at most one retry outstanding — but **the policy differs by
 * who is asking**, and that difference is not cosmetic:
 *
 * - From the app, `REPLACE`: a newer attempt supersedes whatever was pending.
 * - From inside the worker, `APPEND_OR_REPLACE`: the next rung queues *behind* this run. `REPLACE`
 *   here would cancel the running worker, because WorkManager counts it as uncompleted work under
 *   that name — which cancels the coroutine mid-cycle and turns a successful sync into a reported
 *   failure. That is not theoretical; it happened on the emulator during phase 4's completion test,
 *   and the queue drained anyway only because the ops were already on the server.
 */
@Singleton
class WorkManagerSyncScheduler
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : SyncRetryScheduler {
        override fun scheduleRetry(attempt: Int) = enqueue(attempt, ExistingWorkPolicy.REPLACE)

        override fun scheduleRetryAfterThisRun(attempt: Int) = enqueue(attempt, ExistingWorkPolicy.APPEND_OR_REPLACE)

        private fun enqueue(
            attempt: Int,
            policy: ExistingWorkPolicy,
        ) {
            val request =
                OneTimeWorkRequestBuilder<SyncWorker>()
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    ).setInitialDelay(backoffMillis(attempt), TimeUnit.MILLISECONDS)
                    .setInputData(workDataOf(SyncWorker.KEY_ATTEMPT to attempt))
                    .build()

            WorkManager.getInstance(context).enqueueUniqueWork(SyncWorker.UNIQUE_WORK, policy, request)
        }

        override fun cancelRetry() {
            WorkManager.getInstance(context).cancelUniqueWork(SyncWorker.UNIQUE_WORK)
        }
    }
