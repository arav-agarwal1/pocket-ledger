package dev.pocketledger.app.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * `docs/SPEC.md` §3.3, §3.4 and §5.
 *
 * `otp/verify` is the second call in the API whose bearer is optional, after `session/claim`, and
 * for a related reason: §5 branches on which khata is on this handset *now*, and only a token can
 * say. [AuthInterceptor] attaches one when the device holds a token and attaches nothing when it
 * does not, which is exactly the two-mode contract the server implements.
 */

@Serializable
data class OtpSendRequestDto(
    /** E.164. Built by `domain/Validation.toE164`, never by concatenating `add_phone_country_code`. */
    @SerialName("phone_e164") val phoneE164: String,
    /** §2's `otp_challenge.purpose`: `signin`, `change_number_old`, `change_number_new`. */
    val purpose: String,
)

@Serializable
data class OtpSendResponseDto(
    @SerialName("challenge_id") val challengeId: String,
    /** ISO-8601 `Z`. The client holds it so `otp_error_expired` is decidable without a round trip. */
    @SerialName("expires_at") val expiresAt: String,
    /** §5's 30-second cooldown, in seconds. `otp_resend_in` counts it down. */
    @SerialName("resend_after") val resendAfter: Int,
)

@Serializable
data class OtpVerifyRequestDto(
    @SerialName("challenge_id") val challengeId: String,
    val code: String,
    val device: DeviceFieldsDto,
    /**
     * The merchant's answer to §5's collision, carried on a **second** call against the same
     * challenge — the first one deliberately leaves it unconsumed. Absent on that first call.
     */
    val choice: String? = null,
)

@Serializable
data class OtpVerifyResponseDto(
    /** §5's `restored` / `attached` / `conflict`, plus `kept_local` and the two change-number modes. */
    val mode: String,
    /** Absent on `conflict`, on `kept_local` and on both change-number modes — nothing rotated. */
    @SerialName("device_token") val deviceToken: String? = null,
    @SerialName("account_id") val accountId: String? = null,
    val conflict: OtpConflictDto? = null,
)

@Serializable
data class OtpConflictDto(
    @SerialName("existing_summary") val existingSummary: OtpConflictSummaryDto,
    @SerialName("local_summary") val localSummary: OtpConflictSummaryDto,
)

/**
 * §5's `{ shop_name, customer_count, total_outstanding_paise, last_used_date }`.
 *
 * **Received and not yet rendered.** `restore_conflict_this_summary` is *"On this phone: %1$s"* —
 * one placeholder for four fields, and composing a sentence in Kotlin is forbidden. The gap is a
 * copy decision; parsing it here means the
 * screen is the only thing left to build when the copy exists.
 */
@Serializable
data class OtpConflictSummaryDto(
    @SerialName("shop_name") val shopName: String,
    @SerialName("customer_count") val customerCount: Int,
    /** §7.2's receivable — the sum of the positive balances, never netted against the payables. */
    @SerialName("total_outstanding_paise") val totalOutstandingPaise: Long,
    @SerialName("last_used_date") val lastUsedDate: String? = null,
)

/** §3.4. Proof that both numbers verified is two consumed challenges, not anything carried here. */
@Serializable
data class PhoneChangeRequestDto(
    @SerialName("new_phone") val newPhone: String,
)

@Serializable
data class PhoneChangeResponseDto(
    val account: AccountDto,
)
