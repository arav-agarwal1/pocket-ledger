package dev.pocketledger.app.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `docs/SPEC.md` §3.3 — the two unauthenticated calls a cold start makes.
 *
 * The server declares `extra="forbid"` on the fingerprint, so **an unrecognised key is a 400, not
 * a warning**. It also declares the six fingerprint keys required-but-nullable, deliberately, so
 * that a client which has not wired a field up fails loudly rather than silently degrading every
 * restore. Both halves of that contract are encoded here: the six carry no Kotlin default and are
 * always written, and everything optional carries `= null` and is dropped by `encodeDefaults =
 * false`.
 */
@Serializable
data class ProbeRequestDto(
    val ssaid: String?,
    @SerialName("build_fp") val buildFp: String?,
    val model: String?,
    val manufacturer: String?,
    @SerialName("os_version") val osVersion: String?,
    @SerialName("app_version") val appVersion: String?,
    @SerialName("first_install_at") val firstInstallAt: String? = null,
    @SerialName("integrity_token") val integrityToken: String? = null,
    @SerialName("install_referrer") val installReferrer: String? = null,
)

@Serializable
data class ProbeResponseDto(
    @SerialName("match_found") val matchFound: Boolean,
    /** `strong` or `weak`. Absent when nothing matched. §4.3: it reorders two buttons, nothing more. */
    val confidence: String? = null,
    @SerialName("requires_otp") val requiresOtp: Boolean = false,
    /** The last four digits, never a composed mask. */
    @SerialName("phone_masked") val phoneMasked: String? = null,
    val masked: ProbeMaskedDto? = null,
)

/** §4.3's masking rules: never a customer name, never an amount, never a phone number in full. */
@Serializable
data class ProbeMaskedDto(
    @SerialName("customer_count") val customerCount: Int = 0,
    @SerialName("last_used_date") val lastUsedDate: String? = null,
    @SerialName("shop_name_masked") val shopNameMasked: String = "",
)

@Serializable
data class CreateRequestDto(
    val ssaid: String?,
    @SerialName("build_fp") val buildFp: String?,
    val model: String?,
    val manufacturer: String?,
    @SerialName("os_version") val osVersion: String?,
    @SerialName("app_version") val appVersion: String?,
    /** Invariant 9: English is the default and nothing auto-switches on the device locale. */
    val locale: String,
    @SerialName("first_install_at") val firstInstallAt: String? = null,
    @SerialName("integrity_token") val integrityToken: String? = null,
    @SerialName("referred_by") val referredBy: String? = null,
    val gaid: String? = null,
    @SerialName("install_referrer") val installReferrer: String? = null,
    /** §4.2's local-first identity. Present together; legacy clients omit all three. */
    @SerialName("account_id") val accountId: String? = null,
    @SerialName("shop_id") val shopId: String? = null,
    @SerialName("device_token") val deviceToken: String? = null,
)

@Serializable
data class CreateResponseDto(
    @SerialName("account_id") val accountId: String,
    /** The pending token supplied by current clients; the server stores only its sha256 (§3). */
    @SerialName("device_token") val deviceToken: String,
    @SerialName("referral_code") val referralCode: String,
    val shop: CreateShopDto,
)

/** `name` is empty at creation — the client renders its own label until onboarding writes one. */
@Serializable
data class CreateShopDto(
    val id: String,
    val name: String,
)
