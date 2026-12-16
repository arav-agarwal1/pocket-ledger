package dev.pocketledger.app.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The `docs/SPEC.md` §3.1 error envelope.
 *
 * ```json
 * { "error": { "code": "token_rotated", "message": "device superseded", "retry_after": 600 } }
 * ```
 *
 * `message` is for logs. §3.1 is explicit that it is **never** shown to a merchant, and the app
 * has no path that could: every state maps a [ApiErrorCode] to a `strings.xml` key.
 */
@Serializable
data class ErrorEnvelopeDto(
    val error: ApiErrorDto,
)

@Serializable
data class ApiErrorDto(
    val code: String,
    val message: String? = null,
    @SerialName("retry_after") val retryAfter: Int? = null,
)

/**
 * §3.1's `code` column, complete for v1. The app branches on these and on nothing else — not on
 * the HTTP status, and never on `message`.
 *
 * The four 401s are not interchangeable. `token_rotated` sends the merchant to
 * `restore_active_elsewhere_*` with a way back; the other three clear both token stores. Treating
 * one as the other either strands a merchant or wipes a device that did not need wiping.
 */
enum class ApiErrorCode(
    val wire: String,
) {
    VALIDATION_FAILED("validation_failed"),
    TOKEN_INVALID("token_invalid"),
    TOKEN_ROTATED("token_rotated"),
    TOKEN_REVOKED("token_revoked"),
    ACCOUNT_DELETED("account_deleted"),
    NOT_FOUND("not_found"),

    /**
     * §3.1, added 2026-07-28. A verified number with no khata behind it.
     *
     * Narrower than [NOT_FOUND] and deliberately its own code: the app shows
     * `error_phone_not_found` rather than `error_generic`, on the one screen where what went wrong
     * is the whole of the useful information.
     */
    PHONE_NOT_FOUND("phone_not_found"),
    PHONE_IN_USE("phone_in_use"),
    SYNC_CONFLICT("sync_conflict"),
    PHOTO_TOO_LARGE("photo_too_large"),
    RATE_LIMITED("rate_limited"),
    ROTATION_FLAP("rotation_flap"),
    SERVER_ERROR("server_error"),
    ;

    companion object {
        fun fromWire(wire: String?): ApiErrorCode? = entries.firstOrNull { it.wire == wire }
    }
}
