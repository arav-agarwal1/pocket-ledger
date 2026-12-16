package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.identity.FakeLedgerApi
import dev.pocketledger.app.data.identity.envelope
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.ConfigDto
import dev.pocketledger.app.data.sync.FakeAppStateDao
import dev.pocketledger.app.platform.update.VersionGate
import dev.pocketledger.app.platform.update.VersionGateResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException

/**
 * `docs/SPEC.md` §12's flag contract.
 *
 * The whole value of a persisted flag is what it does on the launch that has no signal, so most of
 * this file is about the failure paths: the map stays where it was, and a key nobody has set falls
 * back to its compile-time default rather than to `false`.
 */
@DisplayName("§12 feature flags")
class FeatureFlagsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val appState = FakeAppStateDao()

    private fun repository() = FeatureFlagRepository(appState, json)

    private fun gate(
        api: FakeLedgerApi,
        repository: FeatureFlagRepository,
    ) = VersionGate(api, ApiCaller(json), repository, RemoteSettingsRepository(FakeAppStateDao(), json))

    private fun configOf(flags: Map<String, Boolean>) =
        Response.success(
            ConfigDto(
                minSupportedVersion = "0.1.0",
                latestVersion = "0.1.0",
                serverTime = "2026-07-30T12:00:00Z",
                featureFlags = flags,
            ),
        )

    // --- the lookup -------------------------------------------------------------------------

    @Test
    @DisplayName("an absent key returns the supplied default, in both directions")
    fun absentKeyFallsBackToItsDefault() {
        val flags = FeatureFlags(mapOf("something_else" to false))

        assertTrue(flags.isEnabled("never_set", default = true))
        assertFalse(flags.isEnabled("never_set", default = false))
    }

    @Test
    @DisplayName("a present key wins over the default")
    fun presentKeyWins() {
        val flags = FeatureFlags(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to false))

        assertFalse(
            flags.isEnabled(
                FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
            ),
        )
    }

    @Test
    @DisplayName("closure is on against a backend that has never set the flag")
    fun closureDefaultsOn() {
        assertTrue(
            FeatureFlags.EMPTY.isEnabled(
                FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
            ),
        )
    }

    // --- persistence ------------------------------------------------------------------------

    @Test
    @DisplayName("a genuine first launch offline exposes empty, so every key uses its default")
    fun neverFetchedIsEmpty() =
        runTest {
            assertEquals(FeatureFlags.EMPTY, repository().load())
        }

    @Test
    @DisplayName("flags survive a process restart")
    fun flagsSurviveAProcessRestart() =
        runTest {
            repository().store(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to false))

            // A new instance over the same storage is what a cold start is, minus Room.
            val afterRestart = repository()
            afterRestart.load()

            assertFalse(
                afterRestart.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }

    @Test
    @DisplayName("malformed stored JSON degrades to empty rather than crashing")
    fun malformedJsonDegradesToEmpty() =
        runTest {
            appState.values[AppState.FEATURE_FLAGS] = """{"account_closure_enabled": """

            assertEquals(FeatureFlags.EMPTY, repository().load())
        }

    @Test
    @DisplayName("stored JSON of the wrong shape degrades to empty too")
    fun wrongShapeDegradesToEmpty() =
        runTest {
            // Well-formed JSON, wrong type. A server that starts sending strings must not be able
            // to take the app's launch with it.
            appState.values[AppState.FEATURE_FLAGS] = """{"account_closure_enabled": "yes"}"""

            assertEquals(FeatureFlags.EMPTY, repository().load())
        }

    @Test
    @DisplayName("an empty map from the server replaces what was stored")
    fun anEmptyServerMapIsAnAnswer() =
        runTest {
            val repository = repository()
            repository.store(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to false))

            repository.store(emptyMap())

            // The operator removed the flag, so the app goes back to its shipped default rather
            // than staying on last week's answer.
            assertTrue(
                repository.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }

    // --- the cold-start call ------------------------------------------------------------------

    @Test
    @DisplayName("a successful /config stores the map and exposes it")
    fun successStoresTheMap() =
        runTest {
            val api = FakeLedgerApi()
            api.onConfig = { configOf(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to false)) }
            val repository = repository()

            gate(api, repository).check("0.1.0")

            assertFalse(
                repository.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
            assertNotNull(appState.values[AppState.FEATURE_FLAGS])
        }

    @Test
    @DisplayName("a failed /config leaves the stored flags intact rather than clearing them")
    fun failureKeepsTheLastKnownGoodMap() =
        runTest {
            val repository = repository()
            repository.store(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to false))
            val storedBefore = appState.values[AppState.FEATURE_FLAGS]

            val offline = FakeLedgerApi()
            offline.onConfig = { throw IOException("offline") }
            val afterRestart = repository()

            // Invariant 7: the launch proceeds either way.
            assertEquals(VersionGateResult.Proceed, gate(offline, afterRestart).check("0.1.0"))

            // Yesterday's flags, not a blank set.
            assertEquals(storedBefore, appState.values[AppState.FEATURE_FLAGS])
            assertFalse(
                afterRestart.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }

    @Test
    @DisplayName("a 5xx from /config is the same case as no network")
    fun serverErrorKeepsTheLastKnownGoodMap() =
        runTest {
            val repository = repository()
            repository.store(mapOf(FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED to false))

            val failing = FakeLedgerApi()
            failing.onConfig = { envelope(500, "server_error") }
            val afterRestart = repository()

            assertEquals(VersionGateResult.Proceed, gate(failing, afterRestart).check("0.1.0"))

            assertFalse(
                afterRestart.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }

    @Test
    @DisplayName("a first launch with no signal reads empty and every key takes its default")
    fun firstLaunchOfflineUsesDefaults() =
        runTest {
            val offline = FakeLedgerApi()
            offline.onConfig = { throw IOException("offline") }
            val repository = repository()

            assertEquals(VersionGateResult.Proceed, gate(offline, repository).check("0.1.0"))

            assertTrue(
                repository.isEnabled(
                    FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
                    default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
                ),
            )
        }
}
