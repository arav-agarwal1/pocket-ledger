package dev.pocketledger.app.platform.update

import dev.pocketledger.app.data.identity.FakeLedgerApi
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.ConfigDto
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.RemoteSettingsRepository
import dev.pocketledger.app.data.sync.FakeAppStateDao
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException

class VersionGateTest {
    @Test
    fun `below minimum is blocked`() {
        assertEquals(
            VersionGateResult.Required,
            VersionGate.decide("1.2.3", "1.2.4", "1.3.0"),
        )
    }

    @Test
    fun `between minimum and latest gets a dismissible prompt`() {
        assertEquals(
            VersionGateResult.Available,
            VersionGate.decide("1.2.4-debug", "1.2.0", "1.3.0"),
        )
    }

    @Test
    fun `current version proceeds`() {
        assertEquals(
            VersionGateResult.Proceed,
            VersionGate.decide("1.3.0", "1.2.0", "1.3.0"),
        )
    }

    @Test
    fun `repository local defaults do not block the debug build`() {
        assertEquals(
            VersionGateResult.Proceed,
            VersionGate.decide("0.1.0-debug", "0.1.0", "0.1.0"),
        )
    }

    @Test
    fun `malformed server config fails open`() {
        assertEquals(
            VersionGateResult.Proceed,
            VersionGate.decide("1.2.0", "not-semver", "1.3.0"),
        )
    }

    @Test
    fun `non semver trailing text fails open`() {
        assertEquals(
            VersionGateResult.Proceed,
            VersionGate.decide("1.2.3oops", "1.2.0", "1.3.0"),
        )
    }

    @Test
    fun `remote config drives a required update`() =
        runTest {
            val api = FakeLedgerApi()
            var requestedVersion: String? = null
            api.onConfig = {
                requestedVersion = it
                Response.success(
                    ConfigDto(
                        minSupportedVersion = "0.2.0",
                        latestVersion = "0.3.0",
                        serverTime = "2026-07-28T12:00:00Z",
                    ),
                )
            }

            val result =
                VersionGate(
                    api,
                    ApiCaller(Json),
                    FeatureFlagRepository(FakeAppStateDao(), Json),
                    RemoteSettingsRepository(FakeAppStateDao(), Json),
                ).check("0.1.0")

            assertEquals(VersionGateResult.Required, result)
            assertEquals("0.1.0", requestedVersion)
        }

    @Test
    fun `config transport failure fails open`() =
        runTest {
            val api = FakeLedgerApi()
            api.onConfig = { throw IOException("offline") }

            assertEquals(
                VersionGateResult.Proceed,
                VersionGate(
                    api,
                    ApiCaller(Json),
                    FeatureFlagRepository(FakeAppStateDao(), Json),
                    RemoteSettingsRepository(FakeAppStateDao(), Json),
                ).check("0.1.0"),
            )
        }
}
