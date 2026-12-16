package dev.pocketledger.app.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `docs/SPEC.md` §3.4's photo endpoints — the transport behind §9's two outbox ops.
 *
 * `id` is client-generated, like every other primary key in the protocol (invariant 4). §3.3's
 * sketch of the upload body omits it; without it a retry after a dropped response would store the
 * same photograph twice, which is D4's defect with 200 KB attached to each copy.
 */
@Serializable
data class PhotoUploadRequestDto(
    val id: String,
    val slot: String,
    /** Null for the `owner` slot — §2 makes the column nullable for exactly that. */
    @SerialName("shop_id") val shopId: String?,
    /** Base64 at the API boundary, binary in the column (D13). */
    @SerialName("data_b64") val dataB64: String,
    @SerialName("content_type") val contentType: String,
)

/** §3.4's manifest entry: `{ id, slot, shop_id, byte_size, created_at }`, and no bytes. */
@Serializable
data class PhotoDto(
    val id: String,
    val slot: String,
    @SerialName("shop_id") val shopId: String?,
    @SerialName("byte_size") val byteSize: Int,
    @SerialName("created_at") val createdAt: String,
)

/** §9's restore manifest: what this account has, so a wiped handset knows what to fetch. */
@Serializable
data class PhotoManifestDto(
    val photos: List<PhotoDto>,
)
