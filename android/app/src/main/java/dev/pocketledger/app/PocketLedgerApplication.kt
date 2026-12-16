package dev.pocketledger.app

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import dev.pocketledger.app.data.sync.NetworkMonitor
import dev.pocketledger.app.platform.share.FileProviderShare
import javax.inject.Inject

@HiltAndroidApp
class PocketLedgerApplication : Application() {
    /**
     * §6's *"connectivity regained"* trigger, for as long as this process lives.
     *
     * Registered from the application rather than the activity because the merchant does not have
     * to be looking at his khata for a queued op to be worth sending — §6 sizes that window in
     * seconds.
     */
    @Inject
    lateinit var networkMonitor: NetworkMonitor

    /** §8.1's *"cleared on app start"*. */
    @Inject
    lateinit var share: FileProviderShare

    override fun onCreate() {
        super.onCreate()
        networkMonitor.start()
        share.clearSharedCache()
    }
}
