package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.AppStateDao
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §12's flag keys, in one place.
 *
 * Constants rather than string literals at the call site, because the failure mode of a typo is
 * silent: [FeatureFlags.isEnabled] cannot tell `acount_closure_enabled` from a key the server has
 * genuinely not set, and both would quietly return the default. A constant makes it a compile error.
 *
 * Each key carries its own **compile-time default**, and the default is the shipped behaviour of a
 * build talking to a backend that has never heard of the flag. That direction is deliberate: the
 * operator's action is to switch a feature *off*, never to remember to switch it on.
 */
object FeatureFlagKeys {
    /** §15's "Close this khata" row. False hides the row and makes its route unreachable. */
    const val ACCOUNT_CLOSURE_ENABLED = "account_closure_enabled"
    const val ACCOUNT_CLOSURE_ENABLED_DEFAULT = true

    /** §7.7's sort control. False leaves every list in P7's outstanding-first ordering. */
    const val CUSTOMER_SORT_ENABLED = "customer_sort_enabled"
    const val CUSTOMER_SORT_ENABLED_DEFAULT = true

    /** §12b's five first-open coach marks. False means they never appear. */
    const val TIPS_ENABLED = "tips_enabled"
    const val TIPS_ENABLED_DEFAULT = true

    /**
     * §7.8's same-name warning and same-phone refusal.
     *
     * The escape hatch, and the reason it exists: this check stands between a merchant and saving
     * a customer. If the matching turns out to be wrong for some name shape nobody anticipated,
     * an operator can take it out of the path the same day rather than waiting on a release.
     */
    const val DUPLICATE_CUSTOMER_CHECK_ENABLED = "duplicate_customer_check_enabled"
    const val DUPLICATE_CUSTOMER_CHECK_ENABLED_DEFAULT = true
}

/**
 * An immutable snapshot of the flags this device last heard about.
 *
 * A value class over the map so a lookup cannot be written as `map["..."] == true`, which reads a
 * missing key as `false` — the opposite of what §12 requires.
 */
@JvmInline
value class FeatureFlags(
    val values: Map<String, Boolean> = emptyMap(),
) {
    /**
     * The one way to read a flag. An absent key returns [default], never `false`.
     *
     * Instant and local by construction: this is a map lookup against state already in memory. It
     * is not `suspend`, cannot touch the network and has nothing to block on — which is invariant 7
     * held at the type level rather than by discipline. A `/config` failure can leave this map stale
     * or empty; it can never leave a merchant outside his own ledger.
     */
    fun isEnabled(
        key: String,
        default: Boolean,
    ): Boolean = values[key] ?: default

    companion object {
        val EMPTY = FeatureFlags()
    }
}

/**
 * Owns the flag state and the copy of it that survives an offline launch — §12.
 *
 * The persistence, the last-known-good rule and the degrade-to-empty behaviour all live in
 * [RemoteConfigStore], which §12a's `settings` map shares. What stays here is the flag-shaped part:
 * a [FeatureFlags] snapshot, and a lookup that takes a compile-time default.
 */
@Singleton
class FeatureFlagRepository
    @Inject
    constructor(
        appState: AppStateDao,
        json: Json,
    ) {
        private val store =
            RemoteConfigStore(
                appState = appState,
                json = json,
                stateKey = AppState.FEATURE_FLAGS,
                serializer = MapSerializer(String.serializer(), Boolean.serializer()),
                empty = FeatureFlags.EMPTY,
                wrap = ::FeatureFlags,
            )

        /**
         * Read synchronously by the UI. Warm this with [load] before a screen branches on it;
         * until then it is empty, which is the honest answer and the safe one — every key falls
         * back to its shipped default.
         */
        val flags: StateFlow<FeatureFlags> get() = store.snapshot

        fun isEnabled(
            key: String,
            default: Boolean,
        ): Boolean = store.snapshot.value.isEnabled(key, default)

        /** Read the stored map into memory. Called once, before the first screen that reads a flag. */
        suspend fun load(): FeatureFlags = store.load()

        /** A successful `/config`. Store the map and expose it. */
        suspend fun store(values: Map<String, Boolean>) = store.store(values)
    }
