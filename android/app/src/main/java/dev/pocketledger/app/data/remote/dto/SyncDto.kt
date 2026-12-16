package dev.pocketledger.app.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * `docs/SPEC.md` §3.4 — `POST /v1/sync/push` and `GET /v1/sync/pull`.
 *
 * The request body's ops are [JsonObject]s rather than a typed union, and that is the point: the
 * bytes come straight out of `outbox.payload_json` with the op name spliced in, so what reaches the
 * server is what the merchant's write produced and not a re-encoding of it. `OutboxCodec` is where
 * that happens.
 */
@Serializable
data class PushRequestDto(
    /** §6 caps a batch at 100, and the server rejects a longer one outright. */
    val ops: List<JsonObject>,
)

@Serializable
data class PushResponseDto(
    /** Entity UUIDs the server applied, or had already applied. Their ops leave the outbox. */
    val accepted: List<String> = emptyList(),
    val rejected: List<RejectionDto> = emptyList(),
    /** Every shop the batch touched, at its version afterwards. Drives whether a pull is owed. */
    @SerialName("shop_versions") val shopVersions: Map<String, Long> = emptyMap(),
    /**
     * §7.5, added to §3.4's response shape. True when any op
     * in the batch carried a `client_ts` more than 24 hours from server time.
     */
    @SerialName("clock_skew") val clockSkew: Boolean = false,
)

@Serializable
data class RejectionDto(
    val uuid: String,
    val reason: String,
)

/**
 * §6's two rejection reasons, which mean opposite things to the client.
 *
 * [MISSING_PARENT] is a race the client can fix: the parent has usually landed by the next push,
 * and if it has not, the client re-enqueues it ahead of the orphan. [VALIDATION_FAILED] is a state
 * no retry improves — the same op will be refused the same way forever.
 */
enum class RejectReason(
    val wire: String,
) {
    MISSING_PARENT("missing_parent"),
    VALIDATION_FAILED("validation_failed"),
    ;

    companion object {
        fun fromWire(wire: String): RejectReason? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * §3.4's `{ shop, customers[], entries[], version, has_more }`.
 *
 * Carries `superseded` and `deleted` rows, per invariant 12 — this is the merchant's whole record
 * coming back, not the filtered view a screen would want.
 */
@Serializable
data class PullResponseDto(
    val shop: ShopDto,
    val customers: List<CustomerDto> = emptyList(),
    val entries: List<EntryDto> = emptyList(),
    /** The highest version in this page. Stored in `sync_state` and sent back as `since_version`. */
    val version: Long = 0,
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
data class CustomerDto(
    val id: String,
    @SerialName("shop_id") val shopId: String,
    val name: String,
    @SerialName("phone_e164") val phoneE164: String? = null,
    val status: String = "active",
    val version: Long = 0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class EntryDto(
    val id: String,
    @SerialName("customer_id") val customerId: String,
    @SerialName("shop_id") val shopId: String,
    val direction: String,
    @SerialName("amount_paise") val amountPaise: Long,
    /** `yyyy-MM-dd`, never an instant (§14). */
    @SerialName("entry_date") val entryDate: String,
    val note: String? = null,
    @SerialName("note_source") val noteSource: String? = null,
    val kind: String = "normal",
    val status: String = "active",
    @SerialName("supersedes_id") val supersedesId: String? = null,
    val version: Long = 0,
    /** Invariant 8: the client's own timestamp, coming back unchanged. */
    @SerialName("client_created_at") val clientCreatedAt: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)
