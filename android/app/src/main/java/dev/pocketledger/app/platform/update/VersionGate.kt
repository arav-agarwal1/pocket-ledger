package dev.pocketledger.app.platform.update

import android.util.Log
import dev.pocketledger.app.BuildConfig
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.RemoteSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<SemanticVersion> {
    override fun compareTo(other: SemanticVersion): Int =
        compareValuesBy(this, other, SemanticVersion::major, SemanticVersion::minor, SemanticVersion::patch)

    companion object {
        /** Build-type suffixes do not change the release version the server publishes. */
        fun parse(raw: String): SemanticVersion? {
            val match =
                Regex("""^(\d+)\.(\d+)\.(\d+)(?:[-+][0-9A-Za-z.-]+)?$""")
                    .matchEntire(raw) ?: return null
            return SemanticVersion(
                major = match.groupValues[1].toInt(),
                minor = match.groupValues[2].toInt(),
                patch = match.groupValues[3].toInt(),
            )
        }
    }
}

sealed interface VersionGateResult {
    data object Proceed : VersionGateResult

    data object Required : VersionGateResult

    data object Available : VersionGateResult
}

/**
 * §12's cold-start gate, and the **only** `/config` call in the app.
 *
 * It carries `feature_flags` (§12) and `settings` (§12a) as well as the two versions. That is
 * deliberately not a second call, a timer or a background worker: the response already contains
 * both maps, and one request on cold start is the whole budget §12 gets on a 2G connection.
 */
@Singleton
class VersionGate
    @Inject
    constructor(
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val featureFlags: FeatureFlagRepository,
        private val remoteSettings: RemoteSettingsRepository,
    ) {
        suspend fun check(currentRaw: String = BuildConfig.VERSION_NAME): VersionGateResult {
            // First, so a lookup has the last known good maps even if the call below never
            // answers. Invariant 7: /config fails open, and that has to include both maps.
            featureFlags.load()
            remoteSettings.load()

            // Only the network gets the deadline. The store below is a local write and sits
            // outside it — putting it inside would let a 2-second timeout cancel a database
            // write mid-flight, on the one path where the call actually succeeded.
            val outcome =
                withTimeoutOrNull(CONFIG_TIMEOUT_MILLIS) {
                    calls.call { api.config(currentRaw.take(16)) }
                }

            return when (outcome) {
                // §12: keep the previous maps rather than clearing them. Yesterday's config is a
                // far better answer than a blank set on the one launch the network was down.
                // `null` is the timeout, and it means the same thing.
                null, is ApiResult.Failure, is ApiResult.NoNetwork -> VersionGateResult.Proceed
                is ApiResult.Success -> {
                    persist("feature flags") { featureFlags.store(outcome.body.featureFlags) }
                    persist("remote settings") { remoteSettings.store(outcome.body.settings) }
                    decide(
                        currentRaw,
                        outcome.body.minSupportedVersion,
                        outcome.body.latestVersion,
                    )
                }
            }
        }

        /**
         * A write failure here must not take the launch with it.
         *
         * The map is already live in memory for this process either way; all that is lost is the
         * copy the *next* offline launch would have read, and losing a cold start over that would
         * be invariant 7 broken by the code meant to serve it.
         *
         * Each map is persisted separately so one failing store cannot cost the other: they are
         * independent keys in `app_state` and there is no state in which having only one of them
         * is worse than having neither.
         */
        private suspend fun persist(
            what: String,
            write: suspend () -> Unit,
        ) {
            try {
                write()
            } catch (cancellation: CancellationException) {
                // Never swallowed: this is the caller's scope being torn down, not a failed write.
                throw cancellation
            } catch (failure: Exception) {
                Log.w(TAG, "could not persist $what; it is live this run", failure)
            }
        }

        companion object {
            const val CONFIG_TIMEOUT_MILLIS = 2_000L
            private const val TAG = "FeatureFlags"

            fun decide(
                currentRaw: String,
                minimumRaw: String,
                latestRaw: String,
            ): VersionGateResult {
                val current = SemanticVersion.parse(currentRaw) ?: return VersionGateResult.Proceed
                val minimum = SemanticVersion.parse(minimumRaw) ?: return VersionGateResult.Proceed
                val latest = SemanticVersion.parse(latestRaw) ?: return VersionGateResult.Proceed
                return when {
                    current < minimum -> VersionGateResult.Required
                    current < latest -> VersionGateResult.Available
                    else -> VersionGateResult.Proceed
                }
            }
        }
    }
