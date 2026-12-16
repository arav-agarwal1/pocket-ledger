package dev.pocketledger.app.data.repo

import android.util.Log
import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.entity.AppStateEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * One map from `/config`, kept across an offline launch — `docs/SPEC.md` §12 and §12a.
 *
 * Both of §12's maps behave identically and differ only in what their values are: `feature_flags`
 * is string→bool, `settings` is string→string. Three states, and the middle one is the whole point:
 *
 * - **A successful `/config`** stores the map and exposes it.
 * - **A failure, a timeout or no network** exposes the *last known good* map. Yesterday's values,
 *   not a blank set. Clearing on failure would mean a merchant in a basement gets a different app
 *   from the merchant next to a tower, and the first `/config` outage would silently reset every
 *   key to its compile-time default across the whole install base.
 * - **Never fetched** — a genuine first launch with no signal — exposes empty, so every lookup
 *   falls through to its compile-time default.
 *
 * Persisted as JSON in `app_state`, which is key/value and therefore needs no Room migration. It is
 * device-local under invariant 12 and does not sync.
 *
 * Shared rather than written twice because the failure handling *is* the contract here, and two
 * copies of it would be two chances to get the offline launch wrong.
 *
 * [S] is the caller's typed snapshot ([FeatureFlags], [RemoteSettings]) rather than the raw map:
 * holding it here means the exposed [snapshot] is always current, including its `.value`, without
 * a scope to collect in. These are process-lifetime singletons and have no scope to give.
 */
internal class RemoteConfigStore<V, S>(
    private val appState: AppStateDao,
    private val json: Json,
    private val stateKey: String,
    private val serializer: KSerializer<Map<String, V>>,
    private val empty: S,
    private val wrap: (Map<String, V>) -> S,
) {
    private val mutableSnapshot = MutableStateFlow(empty)

    /**
     * Read synchronously by the UI. Warm this with [load] before a screen branches on it; until
     * then it is empty, which is the honest answer and the safe one — every key falls back to its
     * shipped default.
     */
    val snapshot: StateFlow<S> = mutableSnapshot.asStateFlow()

    /** Read the stored map into memory. Called once, before the first screen that reads a key. */
    suspend fun load(): S {
        val stored = decode(appState.find(stateKey))
        mutableSnapshot.value = stored
        return stored
    }

    /**
     * A successful `/config`. Store the map and expose it.
     *
     * An empty map from the server is stored as an empty map, not ignored: the operator having
     * removed every key is a real answer and must not leave the device on last week's.
     */
    suspend fun store(values: Map<String, V>) {
        appState.upsert(AppStateEntity(key = stateKey, value = json.encodeToString(serializer, values)))
        mutableSnapshot.value = wrap(values)
    }

    /**
     * Malformed stored JSON degrades to empty rather than crashing.
     *
     * The bad value is left on disk deliberately. Nothing can write this key except [store], so a
     * value this cannot parse means something is wrong that deleting the evidence would not fix —
     * and the next successful `/config` overwrites it anyway. An empty map in the meantime is
     * exactly the first-launch state, which is a state the app already handles.
     */
    private fun decode(raw: String?): S {
        if (raw.isNullOrBlank()) return empty
        return runCatching { wrap(json.decodeFromString(serializer, raw)) }
            .getOrElse {
                Log.w(TAG, "stored $stateKey is unreadable; falling back to defaults")
                empty
            }
    }

    private companion object {
        const val TAG = "RemoteConfig"
    }
}
