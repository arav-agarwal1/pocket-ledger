package dev.pocketledger.app.di

import android.content.Context
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.android.gms.auth.blockstore.BlockstoreClient
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.pocketledger.app.data.identity.AndroidDeviceInfo
import dev.pocketledger.app.data.identity.AndroidDeviceRefreshPolicy
import dev.pocketledger.app.data.identity.AndroidTokenStore
import dev.pocketledger.app.data.identity.DeviceInfo
import dev.pocketledger.app.data.identity.DeviceRefreshPolicy
import dev.pocketledger.app.data.identity.LocalIdentityLinker
import dev.pocketledger.app.data.identity.PendingIdentityLinker
import dev.pocketledger.app.data.identity.TokenStore
import dev.pocketledger.app.platform.attribution.AttributionGateway
import dev.pocketledger.app.platform.attribution.PlayAttributionGateway
import dev.pocketledger.app.platform.integrity.IntegrityGateway
import dev.pocketledger.app.platform.integrity.PlayIntegrityGateway
import dev.pocketledger.app.platform.photo.AndroidPhotoFiles
import dev.pocketledger.app.platform.photo.PhotoFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class IdentityModule {
    @Binds
    @Singleton
    abstract fun tokenStore(impl: AndroidTokenStore): TokenStore

    @Binds
    @Singleton
    abstract fun deviceInfo(impl: AndroidDeviceInfo): DeviceInfo

    @Binds
    @Singleton
    abstract fun deviceRefreshPolicy(impl: AndroidDeviceRefreshPolicy): DeviceRefreshPolicy

    @Binds
    @Singleton
    abstract fun pendingIdentityLinker(impl: LocalIdentityLinker): PendingIdentityLinker

    @Binds
    @Singleton
    abstract fun attributionGateway(impl: PlayAttributionGateway): AttributionGateway

    @Binds
    @Singleton
    abstract fun integrityGateway(impl: PlayIntegrityGateway): IntegrityGateway

    /**
     * §9's photo storage, bound like [TokenStore] and for the same reason: everything that reads or
     * writes a photo's bytes is otherwise untestable off a device, and none of what is worth testing
     * about it is Android.
     */
    @Binds
    @Singleton
    abstract fun photoFiles(impl: AndroidPhotoFiles): PhotoFiles

    companion object {
        @Provides
        @Singleton
        fun blockstoreClient(
            @ApplicationContext context: Context,
        ): BlockstoreClient = Blockstore.getClient(context)

        /**
         * Block Store and `EncryptedSharedPreferences` both touch disk or Play services. Injecting
         * the dispatcher rather than reaching for `Dispatchers.IO` inside the store is what lets a
         * test drive [AndroidTokenStore] deterministically.
         */
        @Provides
        @Singleton
        @IoDispatcher
        fun ioDispatcher(): CoroutineDispatcher = Dispatchers.IO
    }
}
