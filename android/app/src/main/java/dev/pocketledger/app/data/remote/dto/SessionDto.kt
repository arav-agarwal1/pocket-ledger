package dev.pocketledger.app.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * §4.1's fingerprint, as `session/claim` and `session/validate` take it — nested under `device`,
 * where §3.4 puts it, rather than flat like probe and create.
 *
 * The server declares `extra="forbid"`, so an unrecognised key is a 400 rather than a warning, and
 * declares the six core keys required-but-nullable so a client that has not wired one up fails
 * loudly instead of silently degrading every restore. Both halves are encoded here.
 */
@Serializable
data class DeviceFieldsDto(
    val ssaid: String?,
    @SerialName("build_fp") val buildFp: String?,
    val model: String?,
    val manufacturer: String?,
    @SerialName("os_version") val osVersion: String?,
    @SerialName("app_version") val appVersion: String?,
    @SerialName("first_install_at") val firstInstallAt: String? = null,
    @SerialName("integrity_token") val integrityToken: String? = null,
)

/**
 * `docs/SPEC.md` §3.4 — the body validate gained on 2026-07-27.
 *
 * Sending it is what lets the server see that a *different handset* is presenting this token, which
 * is what a Block Store cloud restore produces. Omitting it is still valid and still never rotates.
 */
@Serializable
data class ValidateRequestDto(
    val device: DeviceFieldsDto,
)

/** `docs/SPEC.md` §3.4 — `POST /v1/session/validate`, the first authenticated call of every cold start. */
@Serializable
data class ValidateResponseDto(
    val account: AccountDto,
    /** Active shops only. The full record, deletions included, arrives through `/sync/pull` at phase 4. */
    val shops: List<ShopDto> = emptyList(),
    /**
     * Present **only** when presenting the fingerprint caused a §4.5 rotation — this handset is not
     * the one the token was issued to. Absent on every other 200, and the token in hand still stands.
     */
    @SerialName("device_token") val deviceToken: String? = null,
)

/** §3.4's `{ device{} }`. The bearer is optional on this call and on no other — §4.4, §4.5. */
@Serializable
data class ClaimRequestDto(
    val device: DeviceFieldsDto,
)

@Serializable
data class ClaimResponseDto(
    /** Returned exactly once. The previous device is deactivated as `rotated` by the same call. */
    @SerialName("device_token") val deviceToken: String,
    @SerialName("account_id") val accountId: String,
)

@Serializable
data class AccountDto(
    val id: String,
    @SerialName("referral_code") val referralCode: String,
    @SerialName("referred_by") val referredBy: String? = null,
    /**
     * §11's count of accounts carrying this merchant's code — added to §3.4 on 2026-07-28.
     *
     * Defaulted so an older server that does not send it reads as zero rather than failing the
     * whole cold start. §3's permanent long tail runs in both directions during a rollout.
     */
    @SerialName("referred_count") val referredCount: Int = 0,
    /** Unmasked: this is the merchant's own number arriving at the device that holds his token. */
    @SerialName("phone_e164") val phoneE164: String? = null,
    @SerialName("phone_verified_at") val phoneVerifiedAt: String? = null,
    @SerialName("owner_name") val ownerName: String? = null,
    val locale: String = "en",
    val status: String = "active",
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class ShopDto(
    val id: String,
    val name: String,
    val city: String? = null,
    val status: String = "active",
    val version: Long = 0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)
