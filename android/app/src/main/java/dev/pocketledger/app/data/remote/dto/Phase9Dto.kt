package dev.pocketledger.app.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ConfigDto(
    @SerialName("min_supported_version") val minSupportedVersion: String,
    @SerialName("latest_version") val latestVersion: String,
    @SerialName("server_time") val serverTime: String,
    @SerialName("feature_flags") val featureFlags: Map<String, Boolean> = emptyMap(),
    /**
     * §12a's non-boolean knobs. Defaulted, so a build that predates the field still parses a
     * response that carries it and a response from a server that predates it still parses here.
     */
    val settings: Map<String, String> = emptyMap(),
)

/**
 * `POST /v1/account/closure-request` — `docs/SPEC.md` §15.2.
 *
 * `reasonCode` carries the wire value of one of the five codes; the labels the merchant reads are
 * `strings.xml` and never travel. `reasonNote` is dropped from the body when null, which is what
 * `encodeDefaults = false` is for — the server's `extra="forbid"` accepts its absence, not a null.
 */
@Serializable
data class ClosureRequestDto(
    @SerialName("reason_code") val reasonCode: String,
    @SerialName("reason_note") val reasonNote: String? = null,
)

@Serializable
data class EventDto(
    val name: String,
    val props: JsonObject? = null,
    @SerialName("shop_id") val shopId: String? = null,
    @SerialName("app_version") val appVersion: String? = null,
    @SerialName("client_ts") val clientTs: String,
)

@Serializable
data class EventsRequestDto(
    val events: List<EventDto>,
)
