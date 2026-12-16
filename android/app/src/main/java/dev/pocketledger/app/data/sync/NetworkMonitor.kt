package dev.pocketledger.app.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * §6's third trigger — *"connectivity regained"* — for the time the app is alive.
 *
 * `registerDefaultNetworkCallback` needs `ACCESS_NETWORK_STATE`, which the manifest already
 * declares, and no runtime permission at all (P1). It is API 24, which is `minSdk`.
 *
 * This covers the merchant who is looking at his khata when the signal comes back. The one who is
 * not — app killed, op still queued — is [SyncWorker]'s, because no callback survives the process.
 *
 * The callback is registered for the life of the process and never unregistered: it is one
 * listener, its cost is nothing, and the alternative is a lifecycle to get wrong.
 */
@Singleton
class NetworkMonitor
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val trigger: SyncTrigger,
    ) {
        fun start() {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            if (manager == null) {
                Log.w(TAG, "no ConnectivityManager; sync will run on writes and foreground only")
                return
            }

            runCatching {
                manager.registerDefaultNetworkCallback(
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            Log.i(TAG, "network available; requesting a sync")
                            trigger.requestSync()
                        }
                    },
                )
                // A device that refuses the callback still syncs on every write and every
                // foreground. Losing a trigger is not worth a crash on launch.
            }.onFailure { Log.w(TAG, "could not watch connectivity", it) }
        }

        private companion object {
            const val TAG = "Sync"
        }
    }
