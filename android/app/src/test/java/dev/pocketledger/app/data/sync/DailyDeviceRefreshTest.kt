package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.identity.ACCOUNT_ID
import dev.pocketledger.app.data.identity.DeviceFingerprint
import dev.pocketledger.app.data.identity.DeviceRefreshPolicy
import dev.pocketledger.app.data.identity.FakeDeviceInfo
import dev.pocketledger.app.data.identity.FakeLedgerApi
import dev.pocketledger.app.data.identity.FakeTokenStore
import dev.pocketledger.app.data.identity.testFingerprint
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.AccountDto
import dev.pocketledger.app.data.remote.dto.ValidateResponseDto
import dev.pocketledger.app.platform.integrity.IntegrityGateway
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import retrofit2.Response

class DailyDeviceRefreshTest {
    private val api = FakeLedgerApi()
    private val policy = FakeRefreshPolicy()
    private val tokens = FakeTokenStore()

    @Test
    fun `not due makes no network or integrity request`() =
        runTest {
            policy.isDue = false
            val integrity = RecordingIntegrity()

            val result = subject(integrity).refreshIfDue()

            assertEquals(DeviceRefreshResult.READY, result)
            assertEquals(0, api.validateCalls)
            assertEquals(0, integrity.calls)
            assertEquals(0, policy.marked)
        }

    @Test
    fun `due validate carries nullable integrity and marks only a successful refresh`() =
        runTest {
            val integrity = RecordingIntegrity(token = null)
            api.onValidate = {
                Response.success(
                    ValidateResponseDto(
                        account = AccountDto(id = ACCOUNT_ID, referralCode = "K7M2QP"),
                        deviceToken = "rotated-token",
                    ),
                )
            }

            val result = subject(integrity).refreshIfDue()

            assertEquals(DeviceRefreshResult.READY, result)
            assertNull(api.lastValidateBody?.device?.integrityToken)
            assertEquals(testFingerprint().ssaid, api.lastValidateBody?.device?.ssaid)
            assertEquals("rotated-token", tokens.localToken)
            assertEquals(1, policy.marked)
        }

    private fun subject(integrity: IntegrityGateway) =
        DailyDeviceRefresh(
            policy = policy,
            deviceInfo = FakeDeviceInfo(),
            integrity = integrity,
            api = api,
            calls = ApiCaller(Json { ignoreUnknownKeys = true }),
            tokens = tokens,
        )
}

private class FakeRefreshPolicy(
    var isDue: Boolean = true,
) : DeviceRefreshPolicy {
    var marked = 0

    override fun due(nowMillis: Long): Boolean = isDue

    override fun markSucceeded(nowMillis: Long) {
        marked++
    }
}

private class RecordingIntegrity(
    private val token: String? = "token",
) : IntegrityGateway {
    var calls = 0

    override suspend fun token(
        purpose: String,
        fingerprint: DeviceFingerprint,
    ): String? {
        calls++
        return token
    }
}
