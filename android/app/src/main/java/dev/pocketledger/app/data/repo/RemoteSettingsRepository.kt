package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.domain.AppLocale
import dev.pocketledger.app.domain.CustomerSort
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §12a's setting keys, in one place — the same discipline [FeatureFlagKeys] applies
 * to flags, for the same reason: a typo in a key is indistinguishable from a key the operator has
 * not set, and both would silently take the default.
 */
object RemoteSettingsKeys {
    /** CSV of BCP-47 tags. Which languages the picker offers. */
    const val ENABLED_LOCALES = "enabled_locales"

    /** CSV of §7.7 sort keys. Which orderings the khata's sort control shows. */
    const val CUSTOMER_SORT_OPTIONS = "customer_sort_options"

    /** How many of §12b's coach marks run, 1–6. */
    const val TIPS_MAX_STEPS = "tips_max_steps"
    const val TIPS_MAX_STEPS_DEFAULT = 5
    const val TIPS_MAX_STEPS_CEILING = 6
}

/**
 * An immutable snapshot of §12a's `settings` map — the non-boolean half of what an operator can
 * change without a release.
 *
 * A value class over the map, and every read goes through a **typed accessor on this class** rather
 * than through a raw `values[...]` at the call site. That is the whole design:
 *
 * > A missing key, a blank value, a value that will not parse, and a value that parses to something
 * > this build cannot honour all resolve to the compile-time default.
 *
 * Four ways to be wrong and one behaviour for all of them, decided once, here. It is what makes a
 * bad value in the operator's console a no-op rather than an outage — and there is no console-side
 * validation to lean on, because the server deliberately passes these through as opaque strings so
 * that `/config`, the one endpoint invariant 7 says must never fail, has nothing in it to fail.
 *
 * Reads are instant and local: a map lookup and a parse over state already in memory. Nothing here
 * suspends, touches the network or can block a screen.
 */
@JvmInline
value class RemoteSettings(
    val values: Map<String, String> = emptyMap(),
) {
    /**
     * Invariant 9's languages, as the operator currently offers them.
     *
     * **This can withdraw or offer a language; it cannot ship one.** Invariant 11 puts every
     * user-visible string in a `res/values-xx` directory, so a tag naming a language this build has
     * no resources for is dropped here — the app would otherwise offer a picker row that switches to
     * a locale it renders in English. So an operator may pull Hindi back after a bad review, or
     * hold it to a cohort, without a release; adding Marathi still needs a build with Marathi in
     * it.
     *
     * A list that resolves to nothing at all falls back to English rather than to an empty picker:
     * invariant 9 makes English the default and `values/` always has it, and a language switcher
     * with no languages in it is not a state the app is allowed to reach.
     */
    fun enabledLocales(): List<AppLocale> {
        val configured =
            csv(RemoteSettingsKeys.ENABLED_LOCALES)
                .mapNotNull { tag -> AppLocale.entries.firstOrNull { it.tag.equals(tag, ignoreCase = true) } }
                .distinct()
        return configured.ifEmpty { AppLocale.entries.toList() }.ifEmpty { listOf(AppLocale.DEFAULT) }
    }

    /**
     * §7.7's orderings, as the operator currently offers them.
     *
     * The default ordering is always present whatever the server says. It is P7 — what the list
     * does when nobody has chosen — so a `customer_sort_options` that omits it would leave the
     * control unable to describe the state the screen is actually in.
     */
    fun customerSortOptions(): List<CustomerSort> {
        val configured =
            csv(RemoteSettingsKeys.CUSTOMER_SORT_OPTIONS)
                .mapNotNull(CustomerSort::fromKey)
                .distinct()
        val offered = configured.ifEmpty { CustomerSort.entries.toList() }
        return (listOf(CustomerSort.DEFAULT) + offered).distinct()
    }

    /** §12b's cap. Out-of-range values take the default rather than clamping to a silent 0 or 60. */
    fun tipsMaxSteps(): Int =
        values[RemoteSettingsKeys.TIPS_MAX_STEPS]
            ?.trim()
            ?.toIntOrNull()
            ?.takeIf { it in 1..RemoteSettingsKeys.TIPS_MAX_STEPS_CEILING }
            ?: RemoteSettingsKeys.TIPS_MAX_STEPS_DEFAULT

    /** Split, trimmed, blanks dropped. Absent and present-but-empty are the same answer. */
    private fun csv(key: String): List<String> =
        values[key]
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()

    companion object {
        val EMPTY = RemoteSettings()
    }
}

/**
 * Owns §12a's settings map and the copy of it that survives an offline launch.
 *
 * Deliberately a sibling of [FeatureFlagRepository] rather than a second method on it: the two maps
 * have different value types and different accessors, and the shared part — the last-known-good
 * rule that is the actual contract — is [RemoteConfigStore], which both delegate to.
 */
@Singleton
class RemoteSettingsRepository
    @Inject
    constructor(
        appState: AppStateDao,
        json: Json,
    ) {
        private val store =
            RemoteConfigStore(
                appState = appState,
                json = json,
                stateKey = AppState.REMOTE_SETTINGS,
                serializer = MapSerializer(String.serializer(), String.serializer()),
                empty = RemoteSettings.EMPTY,
                wrap = ::RemoteSettings,
            )

        val settings: StateFlow<RemoteSettings> get() = store.snapshot

        fun current(): RemoteSettings = store.snapshot.value

        /** Read the stored map into memory. Called once, before the first screen that reads a key. */
        suspend fun load(): RemoteSettings = store.load()

        /** A successful `/config`. Store the map and expose it. */
        suspend fun store(values: Map<String, String>) = store.store(values)
    }
