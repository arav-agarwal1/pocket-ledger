package dev.pocketledger.app.platform.attribution

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.google.android.gms.ads.identifier.AdvertisingIdClient
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

data class InstallAttribution(
    val installReferrer: String? = null,
    val gaid: String? = null,
)

interface AttributionGateway {
    /** §4.1 and §11: read once on first launch, then replay the cached answer until create lands. */
    suspend fun firstLaunchAttribution(): InstallAttribution
}

object NoAttributionGateway : AttributionGateway {
    override suspend fun firstLaunchAttribution() = InstallAttribution()
}

/**
 * Play Install Referrer plus GAID, isolated from the ledger by construction.
 *
 * The snapshot lives in its own preferences file and only enters `bootstrap/create`, whose server
 * writes the separate `attribution` table. It is never mirrored into Room, queried by a ledger
 * repository or exposed to UI — invariant 5 made physical.
 */
@Singleton
class PlayAttributionGateway
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) : AttributionGateway {
        override suspend fun firstLaunchAttribution(): InstallAttribution =
            withContext(io) {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (prefs.getBoolean(KEY_CAPTURED, false)) {
                    return@withContext InstallAttribution(
                        installReferrer = prefs.getString(KEY_REFERRER, null),
                        gaid = prefs.getString(KEY_GAID, null),
                    )
                }

                val captured =
                    InstallAttribution(
                        installReferrer = readReferrer(),
                        gaid = readGaid(),
                    )
                prefs.edit {
                    putBoolean(KEY_CAPTURED, true)
                    apply {
                        captured.installReferrer?.let { putString(KEY_REFERRER, it) }
                        captured.gaid?.let { putString(KEY_GAID, it) }
                    }
                }
                captured
            }

        private suspend fun readReferrer(): String? =
            suspendCancellableCoroutine { continuation ->
                val client = InstallReferrerClient.newBuilder(context).build()
                continuation.invokeOnCancellation { client.endConnection() }
                client.startConnection(
                    object : InstallReferrerStateListener {
                        override fun onInstallReferrerSetupFinished(responseCode: Int) {
                            val value =
                                if (responseCode == InstallReferrerClient.InstallReferrerResponse.OK) {
                                    runCatching { client.installReferrer.installReferrer }.getOrNull()
                                } else {
                                    null
                                }
                            client.endConnection()
                            if (continuation.isActive) continuation.resume(value)
                        }

                        override fun onInstallReferrerServiceDisconnected() {
                            client.endConnection()
                            if (continuation.isActive) continuation.resume(null)
                        }
                    },
                )
            }

        private fun readGaid(): String? =
            runCatching {
                val info = AdvertisingIdClient.getAdvertisingIdInfo(context)
                if (info.isLimitAdTrackingEnabled) null else info.id?.takeUnless { it == ZERO_GAID }
            }.onFailure {
                Log.i(TAG, "advertising id unavailable; attribution continues without it")
            }.getOrNull()

        private companion object {
            const val TAG = "Attribution"
            const val PREFS = "install_attribution"
            const val KEY_CAPTURED = "captured"
            const val KEY_REFERRER = "install_referrer"
            const val KEY_GAID = "gaid"
            const val ZERO_GAID = "00000000-0000-0000-0000-000000000000"
        }
    }
