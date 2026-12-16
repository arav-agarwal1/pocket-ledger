package dev.pocketledger.app.data.repo

import android.util.Log
import dev.pocketledger.app.BuildConfig
import dev.pocketledger.app.data.local.dao.AppEventDao
import dev.pocketledger.app.data.local.entity.AppEventEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** The single consent seam every app-side §10 event passes through. */
interface EventSink {
    suspend fun emit(
        name: String,
        props: Map<String, Any?> = emptyMap(),
        shopId: String? = null,
    )
}

object NoOpEventSink : EventSink {
    override suspend fun emit(
        name: String,
        props: Map<String, Any?>,
        shopId: String?,
    ) = Unit
}

/**
 * Analytics is optional telemetry, never part of a merchant action's success path.
 *
 * [EventRepository] already contains its own failures, but repositories also use this boundary so
 * a faulty test double or future sink implementation cannot make a committed ledger write appear
 * to have failed. Coroutine cancellation is control flow and is therefore still propagated.
 */
suspend fun EventSink.emitBestEffort(
    name: String,
    props: Map<String, Any?> = emptyMap(),
    shopId: String? = null,
) {
    try {
        emit(name, props, shopId)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        // Best-effort by contract.
    }
}

@Singleton
class EventRepository
    @Inject
    constructor(
        private val events: AppEventDao,
        private val consent: AnalyticsConsent,
        private val json: Json,
        private val clock: Clock,
    ) : EventSink {
        override suspend fun emit(
            name: String,
            props: Map<String, Any?>,
            shopId: String?,
        ) {
            runCatching {
                consent.runIfEnabled {
                    check(CATALOGUE[name] == props.keys) {
                        "$name props must be exactly ${CATALOGUE[name]}, got ${props.keys}"
                    }
                    val wireProps =
                        props
                            .takeIf { it.isNotEmpty() }
                            ?.mapValues { (_, value) ->
                                when (value) {
                                    null -> JsonNull
                                    is Boolean -> JsonPrimitive(value)
                                    is Number -> JsonPrimitive(value)
                                    else -> JsonPrimitive(value.toString())
                                }
                            }?.let(::JsonObject)
                    events.insert(
                        AppEventEntity(
                            shopId = shopId,
                            name = name,
                            props = wireProps?.let { json.encodeToString(JsonObject.serializer(), it) },
                            appVersion = BuildConfig.VERSION_NAME.take(16),
                            clientTs = Instant.now(clock),
                        ),
                    )
                }
            }.onFailure {
                // §10 is best-effort. A broken event must never break the merchant's action.
                Log.w(TAG, "Dropping local event $name", it)
            }
        }

        companion object {
            private const val TAG = "Events"

            /** Exact §10 app-side vocabulary. `restore_prompt_shown` is server-emitted at probe. */
            val CATALOGUE: Map<String, Set<String>> =
                mapOf(
                    "app_open" to setOf("cold", "locale"),
                    "onboarding_screen_view" to setOf("index"),
                    "onboarding_complete" to emptySet(),
                    "language_changed" to setOf("from", "to"),
                    "shop_created" to setOf("has_city"),
                    "shop_renamed" to setOf("has_city"),
                    "shop_switched" to emptySet(),
                    "customer_created" to setOf("has_phone", "has_opening_balance"),
                    "customer_updated" to setOf("name_changed", "phone_changed"),
                    "customer_phone_added" to setOf("source"),
                    "customer_deleted" to setOf("had_balance"),
                    "customer_duplicate_warned" to setOf("field", "outcome"),
                    "customer_sort_changed" to setOf("sort"),
                    "entry_created" to setOf("direction", "has_note", "note_source", "backdated_days"),
                    "entry_edited" to emptySet(),
                    "entry_deleted" to emptySet(),
                    "entry_reversed" to emptySet(),
                    "search_used" to setOf("result_count"),
                    "summary_viewed" to setOf("period"),
                    "statement_shared" to setOf("scope", "channel"),
                    "nudge_shown" to setOf("trigger"),
                    "nudge_dismissed" to setOf("trigger"),
                    "nudge_accepted" to setOf("trigger"),
                    "otp_requested" to setOf("purpose"),
                    "otp_verified" to setOf("mode"),
                    "otp_failed" to setOf("reason"),
                    "restore_accepted" to emptySet(),
                    "restore_declined" to emptySet(),
                    "conflict_shown" to emptySet(),
                    "conflict_resolved" to setOf("choice"),
                    "photo_added" to setOf("slot"),
                    "photo_removed" to setOf("slot"),
                    "owner_name_changed" to setOf("had_previous"),
                    "owner_photo_changed" to setOf("action"),
                    "analytics_consent_changed" to setOf("enabled"),
                    "tips_shown" to emptySet(),
                    "tips_step_view" to setOf("index"),
                    "tips_completed" to emptySet(),
                    "tips_skipped" to setOf("index"),
                    "referral_shared" to emptySet(),
                    // Was `emptySet()`, which silently dropped every one of these: both call sites
                    // have always passed `format`, the assertion above rejected the mismatch, and
                    // §10 is best-effort so nothing surfaced. Corrected 2026-08-04 — the assertion
                    // was right and the catalogue was wrong.
                    "export_generated" to setOf("format"),
                    "update_blocked" to setOf("app_version"),
                    "sync_failed" to setOf("attempts", "reason"),
                    "account_delete_requested" to emptySet(),
                )
        }
    }
