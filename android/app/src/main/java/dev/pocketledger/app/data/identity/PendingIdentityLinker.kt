package dev.pocketledger.app.data.identity

import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiErrorCode
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.CreateRequestDto
import dev.pocketledger.app.data.remote.dto.DeviceFieldsDto
import dev.pocketledger.app.data.remote.dto.ProbeRequestDto
import dev.pocketledger.app.data.remote.dto.ProbeResponseDto
import dev.pocketledger.app.data.repo.AccountMirror
import dev.pocketledger.app.data.repo.LocalIdentity
import dev.pocketledger.app.platform.attribution.AttributionGateway
import dev.pocketledger.app.platform.attribution.InstallAttribution
import dev.pocketledger.app.platform.integrity.IntegrityGateway
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** The result shared by the cold-start UI and connectivity-regained sync. */
sealed interface PendingIdentityResult {
    data class Linked(
        val identity: LocalIdentity,
    ) : PendingIdentityResult

    data class LocalOnly(
        val identity: LocalIdentity,
        val reason: OfflineReason,
    ) : PendingIdentityResult

    data class MatchFound(
        val identity: LocalIdentity,
        val probe: ProbeResponseDto,
    ) : PendingIdentityResult

    data class Conflict(
        val identity: LocalIdentity,
    ) : PendingIdentityResult

    /** Test/default seam only. The production implementation never returns this. */
    data object Unavailable : PendingIdentityResult
}

interface PendingIdentityLinker {
    /** Probe first; a match waits for the merchant's restore/start-fresh choice. */
    suspend fun resolve(): PendingIdentityResult

    /** The explicit "Start a new khata" choice: link the local identity without probing again. */
    suspend fun linkFresh(): PendingIdentityResult
}

object NoPendingIdentityLinker : PendingIdentityLinker {
    override suspend fun resolve(): PendingIdentityResult = PendingIdentityResult.Unavailable

    override suspend fun linkFresh(): PendingIdentityResult = PendingIdentityResult.Unavailable
}

/**
 * Local-first §4.2 and §4.4.
 *
 * The local transaction always runs before network. The pending token is encrypted and durable
 * before create starts; the server receives the same account/shop/token triple on every retry.
 */
@Singleton
class LocalIdentityLinker
    @Inject
    constructor(
        private val tokenStore: TokenStore,
        private val deviceInfo: DeviceInfo,
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val accountMirror: AccountMirror,
        private val attribution: AttributionGateway,
        private val integrity: IntegrityGateway,
    ) : PendingIdentityLinker {
        private val linkMutex = Mutex()

        override suspend fun resolve(): PendingIdentityResult = linkMutex.withLock { resolveLocked() }

        override suspend fun linkFresh(): PendingIdentityResult = linkMutex.withLock { linkFreshLocked() }

        private suspend fun resolveLocked(): PendingIdentityResult {
            val identity = accountMirror.ensureLocalIdentity()
            if (tokenStore.local() != null) return PendingIdentityResult.Linked(identity)

            val fingerprint = deviceInfo.fingerprint()
            val installAttribution = attribution.firstLaunchAttribution()
            return when (
                val result =
                    calls.call {
                        api.probe(fingerprint.toProbeRequest(installAttribution))
                    }
            ) {
                is ApiResult.NoNetwork ->
                    PendingIdentityResult.LocalOnly(identity, OfflineReason.NO_NETWORK)

                is ApiResult.Failure ->
                    PendingIdentityResult.LocalOnly(identity, OfflineReason.SERVER)

                is ApiResult.Success ->
                    if (result.body.matchFound && result.body.masked != null) {
                        PendingIdentityResult.MatchFound(identity, result.body)
                    } else {
                        link(identity, fingerprint, installAttribution)
                    }
            }
        }

        private suspend fun linkFreshLocked(): PendingIdentityResult {
            // This method is called only after BootstrapCoordinator has drained the old
            // identity's outbox. A live token means "start fresh" is leaving a server-linked
            // khata, not confirming the provisional one created on this no-token launch.
            if (tokenStore.local() != null) {
                accountMirror.clearForNewIdentity()
                tokenStore.clear()
            }
            val identity = accountMirror.ensureLocalIdentity()
            return link(
                identity = identity,
                fingerprint = deviceInfo.fingerprint(),
                installAttribution = attribution.firstLaunchAttribution(),
            )
        }

        private suspend fun link(
            identity: LocalIdentity,
            fingerprint: DeviceFingerprint,
            installAttribution: InstallAttribution,
        ): PendingIdentityResult {
            val pendingToken = tokenStore.pendingOrCreate()
            val integrityToken = integrity.token("bootstrap_create", fingerprint)
            return when (
                val result =
                    calls.call {
                        api.create(
                            fingerprint.toCreateRequest(
                                identity = identity,
                                pendingToken = pendingToken,
                                installAttribution = installAttribution,
                                integrityToken = integrityToken,
                            ),
                        )
                    }
            ) {
                is ApiResult.NoNetwork ->
                    PendingIdentityResult.LocalOnly(identity, OfflineReason.NO_NETWORK)

                is ApiResult.Failure ->
                    if (result.code == ApiErrorCode.SYNC_CONFLICT) {
                        PendingIdentityResult.Conflict(identity)
                    } else {
                        PendingIdentityResult.LocalOnly(identity, OfflineReason.SERVER)
                    }

                is ApiResult.Success -> {
                    val response = result.body
                    if (
                        response.accountId != identity.accountId ||
                        response.shop.id != identity.shopId ||
                        response.deviceToken != pendingToken
                    ) {
                        return PendingIdentityResult.Conflict(identity)
                    }
                    accountMirror.linkCreated(response)
                    val promoted =
                        tokenStore.promotePending(response.deviceToken) ||
                            tokenStore.local() == response.deviceToken
                    if (promoted) {
                        PendingIdentityResult.Linked(identity)
                    } else {
                        PendingIdentityResult.Conflict(identity)
                    }
                }
            }
        }

        private fun DeviceFingerprint.toProbeRequest(installAttribution: InstallAttribution) =
            ProbeRequestDto(
                ssaid = ssaid,
                buildFp = buildFp,
                model = model,
                manufacturer = manufacturer,
                osVersion = osVersion,
                appVersion = appVersion,
                firstInstallAt = firstInstallAt,
                installReferrer = installAttribution.installReferrer,
            )

        private fun DeviceFingerprint.toCreateRequest(
            identity: LocalIdentity,
            pendingToken: String,
            installAttribution: InstallAttribution,
            integrityToken: String?,
        ) = CreateRequestDto(
            ssaid = ssaid,
            buildFp = buildFp,
            model = model,
            manufacturer = manufacturer,
            osVersion = osVersion,
            appVersion = appVersion,
            firstInstallAt = firstInstallAt,
            integrityToken = integrityToken,
            locale = DEFAULT_LOCALE,
            referredBy = null,
            gaid = installAttribution.gaid,
            installReferrer = installAttribution.installReferrer,
            accountId = identity.accountId,
            shopId = identity.shopId,
            deviceToken = pendingToken,
        )

        private companion object {
            const val DEFAULT_LOCALE = "en"
        }
    }

/** §3.4's nested device object, kept here for the create/probe fingerprint symmetry. */
internal fun DeviceFingerprint.toDeviceFields(integrityToken: String? = null) =
    DeviceFieldsDto(
        ssaid = ssaid,
        buildFp = buildFp,
        model = model,
        manufacturer = manufacturer,
        osVersion = osVersion,
        appVersion = appVersion,
        firstInstallAt = firstInstallAt,
        integrityToken = integrityToken,
    )
