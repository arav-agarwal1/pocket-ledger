package dev.pocketledger.app.platform.integrity

import android.content.Context
import android.util.Log
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.StandardIntegrityManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pocketledger.app.BuildConfig
import dev.pocketledger.app.data.identity.DeviceFingerprint
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

interface IntegrityGateway {
    /** Nullable and fail-open by I13. No caller may branch merchant behaviour on the result. */
    suspend fun token(
        purpose: String,
        fingerprint: DeviceFingerprint,
    ): String?
}

object NoIntegrityGateway : IntegrityGateway {
    override suspend fun token(
        purpose: String,
        fingerprint: DeviceFingerprint,
    ): String? = null
}

@Singleton
class PlayIntegrityGateway
    @Inject
    constructor(
        @param:ApplicationContext context: Context,
    ) : IntegrityGateway {
        private val manager = IntegrityManagerFactory.createStandard(context)
        private val providerLock = Mutex()

        @Volatile
        private var provider: StandardIntegrityManager.StandardIntegrityTokenProvider? = null

        override suspend fun token(
            purpose: String,
            fingerprint: DeviceFingerprint,
        ): String? {
            if (!BuildConfig.PLAY_INTEGRITY_ENABLED || BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER == 0L) {
                Log.i(TAG, "Play Integrity skipped: this build has no configured project")
                return null
            }
            return runCatching {
                val ready = preparedProvider()
                ready
                    .request(
                        StandardIntegrityManager.StandardIntegrityTokenRequest
                            .builder()
                            .setRequestHash(requestHash(purpose, fingerprint))
                            .build(),
                    ).await()
                    .token()
            }.onFailure {
                // I13: signal lost, merchant unaffected.
                Log.w(TAG, "Play Integrity request failed; continuing without a token", it)
                provider = null
            }.getOrNull()
        }

        private suspend fun preparedProvider(): StandardIntegrityManager.StandardIntegrityTokenProvider =
            provider ?: providerLock.withLock {
                provider ?: manager
                    .prepareIntegrityToken(
                        StandardIntegrityManager.PrepareIntegrityTokenRequest
                            .builder()
                            .setCloudProjectNumber(BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER)
                            .build(),
                    ).await()
                    .also { provider = it }
            }

        private fun requestHash(
            purpose: String,
            fingerprint: DeviceFingerprint,
        ): String {
            val canonical =
                listOf(
                    purpose,
                    fingerprint.ssaid,
                    fingerprint.buildFp,
                    fingerprint.model,
                    fingerprint.manufacturer,
                    fingerprint.osVersion,
                    fingerprint.appVersion,
                    fingerprint.firstInstallAt,
                ).joinToString(separator = "\u001f") { it.orEmpty() }
            return MessageDigest
                .getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
                .joinToString(separator = "") { "%02x".format(it) }
        }

        private companion object {
            const val TAG = "Integrity"
        }
    }
