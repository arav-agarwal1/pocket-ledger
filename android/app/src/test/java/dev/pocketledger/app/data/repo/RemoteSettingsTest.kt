package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.identity.FakeLedgerApi
import dev.pocketledger.app.data.identity.envelope
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.ConfigDto
import dev.pocketledger.app.data.sync.FakeAppStateDao
import dev.pocketledger.app.domain.AppLocale
import dev.pocketledger.app.domain.CustomerSort
import dev.pocketledger.app.platform.update.VersionGate
import dev.pocketledger.app.platform.update.VersionGateResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException

/**
 * `docs/SPEC.md` §12a's settings contract.
 *
 * Two things are under test and the second is the one that matters. The first is that a value the
 * operator sets is honoured. The second is that **every** way of being wrong — a missing key, a
 * blank value, a value that will not parse, a value naming something this build cannot do — lands
 * on the same compile-time default, because that is what makes a typo in an operator console a
 * no-op rather than an outage. The server passes these through as opaque strings deliberately, so
 * there is no validation upstream of here to lean on.
 */
@DisplayName("§12a remote settings")
class RemoteSettingsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val appState = FakeAppStateDao()

    private fun repository() = RemoteSettingsRepository(appState, json)

    private fun gate(
        api: FakeLedgerApi,
        settings: RemoteSettingsRepository,
    ) = VersionGate(api, ApiCaller(json), FeatureFlagRepository(FakeAppStateDao(), json), settings)

    private fun configOf(settings: Map<String, String>) =
        Response.success(
            ConfigDto(
                minSupportedVersion = "0.1.0",
                latestVersion = "0.1.0",
                serverTime = "2026-08-04T12:00:00Z",
                settings = settings,
            ),
        )

    private fun settingsOf(vararg pairs: Pair<String, String>) = RemoteSettings(mapOf(*pairs))

    // --- enabled_locales ------------------------------------------------------------------------

    @Test
    @DisplayName("an operator can withdraw a language without a release")
    fun anOperatorCanWithdrawALanguage() {
        assertEquals(
            listOf(AppLocale.ENGLISH),
            settingsOf(RemoteSettingsKeys.ENABLED_LOCALES to "en").enabledLocales(),
        )
    }

    @Test
    @DisplayName("both languages are offered when the key is absent")
    fun absentKeyOffersEverythingTheBuildHas() {
        assertEquals(AppLocale.entries.toList(), RemoteSettings.EMPTY.enabledLocales())
    }

    /**
     * The rule that keeps `settings` honest: it tunes behaviour the binary already contains.
     *
     * Invariant 11 puts every user-visible string in the APK, so a tag naming a language this build
     * has no resources for is dropped. Otherwise the picker would offer a row that switches to a
     * locale it then renders entirely in English.
     */
    @Test
    @DisplayName("a language this build has no strings for is dropped")
    fun anUnknownLocaleIsDropped() {
        val offered = settingsOf(RemoteSettingsKeys.ENABLED_LOCALES to "en,mr,ta").enabledLocales()

        assertEquals(listOf(AppLocale.ENGLISH), offered)
    }

    /**
     * Invariant 9: English is the default and `values/` always has it. A picker with nothing in it
     * is not a state the app is allowed to reach, so a list that resolves to nothing falls back
     * rather than emptying.
     */
    @Test
    @DisplayName("a list naming only unknown languages falls back rather than emptying")
    fun anEntirelyUnknownListFallsBack() {
        listOf("mr,ta", "", "   ", ",,,").forEach { value ->
            val offered = settingsOf(RemoteSettingsKeys.ENABLED_LOCALES to value).enabledLocales()
            assertTrue(offered.isNotEmpty(), "'$value' emptied the picker")
            assertTrue(AppLocale.DEFAULT in offered, "'$value' dropped the default language")
        }
    }

    @Test
    @DisplayName("spacing and case in the operator's value do not matter")
    fun theValueIsForgivingAboutFormatting() {
        assertEquals(
            listOf(AppLocale.ENGLISH, AppLocale.HINDI),
            settingsOf(RemoteSettingsKeys.ENABLED_LOCALES to " EN , hi ").enabledLocales(),
        )
    }

    // --- customer_sort_options ------------------------------------------------------------------

    @Test
    @DisplayName("an operator can narrow the sort control")
    fun anOperatorCanNarrowTheSortOptions() {
        val offered =
            settingsOf(RemoteSettingsKeys.CUSTOMER_SORT_OPTIONS to "name,newest").customerSortOptions()

        assertEquals(listOf(CustomerSort.OUTSTANDING, CustomerSort.NAME, CustomerSort.NEWEST), offered)
    }

    /**
     * P7's default is always offered, whatever the server says.
     *
     * It is what the list does when nobody has chosen, so a `customer_sort_options` that omits it
     * would leave the control unable to describe the state the screen is actually in.
     */
    @Test
    @DisplayName("the default ordering is always offered and never duplicated")
    fun theDefaultOrderingSurvivesAnyValue() {
        assertEquals(
            listOf(CustomerSort.OUTSTANDING, CustomerSort.NAME),
            settingsOf(RemoteSettingsKeys.CUSTOMER_SORT_OPTIONS to "name").customerSortOptions(),
        )
        assertEquals(
            listOf(CustomerSort.OUTSTANDING, CustomerSort.NAME),
            settingsOf(RemoteSettingsKeys.CUSTOMER_SORT_OPTIONS to "outstanding,name,outstanding")
                .customerSortOptions(),
        )
    }

    /**
     * A value naming nothing this build knows is the same case as no value at all: the shipped set.
     *
     * §12a's rule for a value the build cannot honour is the compile-time default, and here the
     * default *is* all five. Narrowing the control to one option because an operator typed `nmae`
     * would take a feature away from every merchant over a typo — the opposite of what the
     * fall-back is for.
     */
    @Test
    @DisplayName("a value naming no known ordering falls back to the shipped set")
    fun anEntirelyUnknownSortListFallsBack() {
        listOf("not_a_sort", "", "  ", ",,").forEach { value ->
            assertEquals(
                CustomerSort.entries.toList(),
                settingsOf(RemoteSettingsKeys.CUSTOMER_SORT_OPTIONS to value).customerSortOptions(),
                "'$value' should have fallen back to every ordering",
            )
        }
    }

    @Test
    @DisplayName("all five are offered when the key is absent")
    fun absentKeyOffersEveryOrdering() {
        assertEquals(CustomerSort.entries.toList(), RemoteSettings.EMPTY.customerSortOptions())
    }

    // --- tips_max_steps -------------------------------------------------------------------------

    @Test
    @DisplayName("a valid cap is honoured")
    fun aValidCapIsHonoured() {
        assertEquals(3, settingsOf(RemoteSettingsKeys.TIPS_MAX_STEPS to "3").tipsMaxSteps())
    }

    /**
     * Out of range takes the default rather than clamping.
     *
     * `"0"` clamped would silently disable a feature that has a flag for exactly that, and
     * `"999"` clamped would be the app quietly deciding what an operator meant. Neither is a
     * better answer than the number that shipped.
     */
    @Test
    @DisplayName("a cap that is absent, unparseable or out of range takes the default")
    fun abadCapTakesTheDefault() {
        listOf("", "  ", "0", "-1", "7", "999", "five", "3.5", "3,4").forEach { value ->
            assertEquals(
                RemoteSettingsKeys.TIPS_MAX_STEPS_DEFAULT,
                settingsOf(RemoteSettingsKeys.TIPS_MAX_STEPS to value).tipsMaxSteps(),
                "'$value' should have fallen back to the default",
            )
        }
        assertEquals(RemoteSettingsKeys.TIPS_MAX_STEPS_DEFAULT, RemoteSettings.EMPTY.tipsMaxSteps())
    }

    // --- persistence, §12's last-known-good rule ------------------------------------------------

    @Test
    @DisplayName("a successful /config stores the settings and exposes them")
    fun successStoresTheMap() =
        runTest {
            val api = FakeLedgerApi()
            api.onConfig = { configOf(mapOf(RemoteSettingsKeys.ENABLED_LOCALES to "en")) }
            val repository = repository()

            gate(api, repository).check("0.1.0")

            assertEquals(listOf(AppLocale.ENGLISH), repository.current().enabledLocales())
            assertNotNull(appState.values[AppState.REMOTE_SETTINGS])
        }

    /**
     * Invariant 7, applied to the settings map. Yesterday's config is a far better answer than a
     * blank set on the one launch the network was down — and the launch proceeds either way.
     */
    @Test
    @DisplayName("a failed /config keeps the stored settings rather than clearing them")
    fun failureKeepsTheLastKnownGoodMap() =
        runTest {
            repository().store(mapOf(RemoteSettingsKeys.ENABLED_LOCALES to "en"))
            val storedBefore = appState.values[AppState.REMOTE_SETTINGS]

            val offline = FakeLedgerApi()
            offline.onConfig = { throw IOException("offline") }
            val afterRestart = repository()

            assertEquals(VersionGateResult.Proceed, gate(offline, afterRestart).check("0.1.0"))

            assertEquals(storedBefore, appState.values[AppState.REMOTE_SETTINGS])
            assertEquals(listOf(AppLocale.ENGLISH), afterRestart.current().enabledLocales())
        }

    @Test
    @DisplayName("a 5xx is the same case as no network")
    fun serverErrorKeepsTheLastKnownGoodMap() =
        runTest {
            repository().store(mapOf(RemoteSettingsKeys.ENABLED_LOCALES to "en"))

            val failing = FakeLedgerApi()
            failing.onConfig = { envelope(500, "server_error") }
            val afterRestart = repository()

            assertEquals(VersionGateResult.Proceed, gate(failing, afterRestart).check("0.1.0"))
            assertEquals(listOf(AppLocale.ENGLISH), afterRestart.current().enabledLocales())
        }

    @Test
    @DisplayName("a first launch with no signal runs entirely on compile-time defaults")
    fun firstLaunchOfflineUsesDefaults() =
        runTest {
            val offline = FakeLedgerApi()
            offline.onConfig = { throw IOException("offline") }
            val repository = repository()

            assertEquals(VersionGateResult.Proceed, gate(offline, repository).check("0.1.0"))

            assertEquals(AppLocale.entries.toList(), repository.current().enabledLocales())
            assertEquals(RemoteSettingsKeys.TIPS_MAX_STEPS_DEFAULT, repository.current().tipsMaxSteps())
        }

    @Test
    @DisplayName("malformed stored JSON degrades to empty rather than crashing")
    fun malformedJsonDegradesToEmpty() =
        runTest {
            appState.values[AppState.REMOTE_SETTINGS] = """{"enabled_locales": """

            assertEquals(RemoteSettings.EMPTY, repository().load())
        }

    /**
     * Well-formed JSON of the wrong shape. A server that starts sending numbers must not be able to
     * take the app's launch with it.
     */
    @Test
    @DisplayName("stored JSON of the wrong shape degrades to empty too")
    fun wrongShapeDegradesToEmpty() =
        runTest {
            appState.values[AppState.REMOTE_SETTINGS] = """{"tips_max_steps": 5}"""

            assertEquals(RemoteSettings.EMPTY, repository().load())
        }

    @Test
    @DisplayName("an empty map from the server replaces what was stored")
    fun anEmptyServerMapIsAnAnswer() =
        runTest {
            val repository = repository()
            repository.store(mapOf(RemoteSettingsKeys.ENABLED_LOCALES to "en"))

            repository.store(emptyMap())

            // The operator removed the key, so the app goes back to its shipped default rather
            // than staying on last week's answer.
            assertEquals(AppLocale.entries.toList(), repository.current().enabledLocales())
        }

    /**
     * §3.3 makes `settings` additive: an old install ignores keys it has never heard of. That is
     * what lets the map grow without touching §3's permanent long tail of old app versions.
     */
    @Test
    @DisplayName("a key this build has never heard of is inert")
    fun anUnknownKeyIsInert() {
        val settings = settingsOf("some_key_from_a_later_release" to "whatever")

        assertEquals(AppLocale.entries.toList(), settings.enabledLocales())
        assertEquals(RemoteSettingsKeys.TIPS_MAX_STEPS_DEFAULT, settings.tipsMaxSteps())
    }
}
