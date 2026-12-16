package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.identity.DeviceInfo
import dev.pocketledger.app.data.identity.DeviceRefreshPolicy
import dev.pocketledger.app.data.identity.TokenStore
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.DeviceFieldsDto
import dev.pocketledger.app.data.remote.dto.ValidateRequestDto
import dev.pocketledger.app.platform.integrity.IntegrityGateway
import javax.inject.Inject
import javax.inject.Singleton

enum class DeviceRefreshResult {
    READY,
    OFFLINE,
    REFUSED,
}

fun interface DeviceRefresh {
    suspend fun refreshIfDue(): DeviceRefreshResult
}

object NoOpDeviceRefresh : DeviceRefresh {
    override suspend fun refreshIfDue() = DeviceRefreshResult.READY
}

/**
 * Keeps §4.1 true even when the process remains alive for more than a day.
 *
 * It reuses validate; `/sync/push` stays a ledger transport. The server independently evaluates
 * rotation before its 24-hour write gate and never overwrites an active row's SSAID.
 */
@Singleton
class DailyDeviceRefresh
    @Inject
    constructor(
        private val policy: DeviceRefreshPolicy,
        private val deviceInfo: DeviceInfo,
        private val integrity: IntegrityGateway,
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val tokens: TokenStore,
    ) : DeviceRefresh {
        override suspend fun refreshIfDue(): DeviceRefreshResult {
            if (!policy.due()) return DeviceRefreshResult.READY
            val fingerprint = deviceInfo.fingerprint()
            val integrityToken = integrity.token("session_validate", fingerprint)
            val body =
                ValidateRequestDto(
                    DeviceFieldsDto(
                        ssaid = fingerprint.ssaid,
                        buildFp = fingerprint.buildFp,
                        model = fingerprint.model,
                        manufacturer = fingerprint.manufacturer,
                        osVersion = fingerprint.osVersion,
                        appVersion = fingerprint.appVersion,
                        firstInstallAt = fingerprint.firstInstallAt,
                        integrityToken = integrityToken,
                    ),
                )
            return when (val result = calls.call { api.validate(body) }) {
                is ApiResult.NoNetwork -> DeviceRefreshResult.OFFLINE
                is ApiResult.Failure -> DeviceRefreshResult.REFUSED
                is ApiResult.Success -> {
                    result.body.deviceToken?.let { tokens.save(it) }
                    policy.markSucceeded()
                    DeviceRefreshResult.READY
                }
            }
        }
    }
