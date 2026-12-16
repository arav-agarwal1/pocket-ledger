package dev.pocketledger.app.data.identity

import android.util.Log
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiErrorCode
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.DeviceFieldsDto
import dev.pocketledger.app.data.remote.dto.OtpConflictDto
import dev.pocketledger.app.data.remote.dto.OtpSendRequestDto
import dev.pocketledger.app.data.remote.dto.OtpVerifyRequestDto
import dev.pocketledger.app.data.remote.dto.PhoneChangeRequestDto
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §5 — the protocol half of OTP. The screens hold no knowledge of it.
 *
 * Everything here returns a sealed outcome rather than throwing or handing back a DTO, for the
 * reason phase 2 gave for [BootstrapCoordinator]: the decisions worth testing are the branches, and
 * they should be testable without a device, a server or a screen.
 *
 * **This class never writes a token and never touches the mirror.** A successful verify hands its
 * token to [BootstrapCoordinator.adoptOtpSession], which owns the identity change and the guard in
 * front of it. Two places that could clear a merchant's ledger would be one too many.
 */
@Singleton
class OtpCoordinator
    @Inject
    constructor(
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val deviceInfo: DeviceInfo,
        private val clock: Clock,
    ) {
        /** §5's `otp/send`. [purpose] is one of §2's three. */
        suspend fun send(
            phoneE164: String,
            purpose: OtpPurpose,
        ): SendOutcome {
            val body = OtpSendRequestDto(phoneE164 = phoneE164, purpose = purpose.wire)
            return when (val result = calls.call { api.otpSend(body) }) {
                is ApiResult.NoNetwork -> SendOutcome.Offline
                is ApiResult.Success ->
                    SendOutcome.Sent(
                        OtpChallenge(
                            id = result.body.challengeId,
                            phoneE164 = phoneE164,
                            purpose = purpose,
                            expiresAt = parseInstant(result.body.expiresAt),
                            resendAfterSeconds = result.body.resendAfter,
                        ),
                    )

                is ApiResult.Failure ->
                    when (result.code) {
                        // §3.2's send limits, both of them, and §5's 30-second cooldown. All three
                        // are "wait", and `retry_after` says how long.
                        ApiErrorCode.RATE_LIMITED -> SendOutcome.TooSoon(result.retryAfterSeconds)
                        ApiErrorCode.VALIDATION_FAILED -> SendOutcome.InvalidNumber
                        else -> SendOutcome.Failed
                    }
            }
        }

        /**
         * §5's `otp/verify`.
         *
         * [choice] is absent on the first call and carries the merchant's answer on the second —
         * the conflict branch leaves the challenge unconsumed precisely so there can be a second.
         */
        suspend fun verify(
            challenge: OtpChallenge,
            code: String,
            choice: ConflictChoice? = null,
        ): VerifyOutcome {
            val body =
                OtpVerifyRequestDto(
                    challengeId = challenge.id,
                    code = code,
                    device = deviceInfo.fingerprint().toDeviceFields(),
                    choice = choice?.wire,
                )

            return when (val result = calls.call { api.otpVerify(body) }) {
                is ApiResult.NoNetwork -> VerifyOutcome.Offline
                is ApiResult.Success -> {
                    val session = result.body
                    when (session.mode) {
                        MODE_RESTORED, MODE_ATTACHED ->
                            if (session.deviceToken == null || session.accountId == null) {
                                // The server contradicting §3.3. Nothing to adopt, so nothing is
                                // done — the alternative is a half-applied identity change.
                                Log.w(TAG, "verify returned ${session.mode} with no session")
                                VerifyOutcome.Failed
                            } else {
                                VerifyOutcome.Session(
                                    accountId = session.accountId,
                                    deviceToken = session.deviceToken,
                                    restored = session.mode == MODE_RESTORED,
                                )
                            }

                        MODE_CONFLICT ->
                            session.conflict?.let { VerifyOutcome.Conflict(it.toSummaries()) }
                                ?: VerifyOutcome.Failed

                        // "Keep this phone's khata": nothing rotated, nothing attached, and this
                        // device carries on with the token it already had.
                        MODE_KEPT_LOCAL -> VerifyOutcome.KeptLocal

                        MODE_CHANGE_NUMBER_OLD -> VerifyOutcome.NumberProved(OtpPurpose.CHANGE_NUMBER_OLD)
                        MODE_CHANGE_NUMBER_NEW -> VerifyOutcome.NumberProved(OtpPurpose.CHANGE_NUMBER_NEW)

                        else -> {
                            Log.w(TAG, "verify returned an unknown mode ${session.mode}")
                            VerifyOutcome.Failed
                        }
                    }
                }

                is ApiResult.Failure ->
                    when (result.code) {
                        // §3.2's five attempts, spent. The challenge is dead and only a new one
                        // helps — `otp_error_too_many`.
                        ApiErrorCode.RATE_LIMITED -> VerifyOutcome.Refused(CodeProblem.TOO_MANY_TRIES)

                        ApiErrorCode.VALIDATION_FAILED -> VerifyOutcome.Refused(challenge.problemNow())

                        // By design: with no bearer, verify is restore-only,
                        // so a number with no khata behind it is a 404. Nothing was minted.
                        // `phone_not_found` since 2026-07-28: narrower than `not_found`, and it is
                        // what lets the screen say which thing went wrong.
                        ApiErrorCode.PHONE_NOT_FOUND -> VerifyOutcome.NoKhataOnThisNumber

                        else -> VerifyOutcome.Failed
                    }
            }
        }

        /** §5's change of number, once both halves have verified. */
        suspend fun changePhone(newPhoneE164: String): ChangeOutcome =
            when (val result = calls.call { api.changePhone(PhoneChangeRequestDto(newPhoneE164)) }) {
                is ApiResult.NoNetwork -> ChangeOutcome.Offline
                is ApiResult.Success -> ChangeOutcome.Changed(newPhoneE164)
                is ApiResult.Failure ->
                    when (result.code) {
                        ApiErrorCode.PHONE_IN_USE -> ChangeOutcome.NumberInUse
                        // Either half missing or stale. The flow restarts rather than guessing
                        // which, because both answers are "verify both numbers again".
                        ApiErrorCode.VALIDATION_FAILED -> ChangeOutcome.NotProved
                        else -> ChangeOutcome.Failed
                    }
            }

        /**
         * Which of the three shipped error strings this refusal is, decided **on the device**.
         *
         * §3.1 has one code for all three — `validation_failed` — and its `message` is for logs and
         * must never be displayed. But the client already holds everything needed to tell them
         * apart: `expires_at` came back with the challenge, and the attempt count is its own. So no
         * new error code is invented and the merchant still reads the right sentence.
         */
        private fun OtpChallenge.problemNow(): CodeProblem =
            if (!Instant.now(clock).isBefore(expiresAt)) CodeProblem.EXPIRED else CodeProblem.WRONG_CODE

        private fun parseInstant(raw: String): Instant =
            runCatching { Instant.parse(raw) }
                .getOrElse {
                    // An unparseable expiry must not make the code look permanently expired. §5's
                    // five minutes is the documented value and is the safe assumption.
                    Log.w(TAG, "unparseable expires_at; assuming §5's five minutes")
                    Instant.now(clock).plusSeconds(DEFAULT_EXPIRY_SECONDS)
                }

        private fun DeviceFingerprint.toDeviceFields() =
            DeviceFieldsDto(
                ssaid = ssaid,
                buildFp = buildFp,
                model = model,
                manufacturer = manufacturer,
                osVersion = osVersion,
                appVersion = appVersion,
                firstInstallAt = firstInstallAt,
            )

        private fun OtpConflictDto.toSummaries() =
            ConflictSummaries(
                existing =
                    KhataSummary(
                        shopName = existingSummary.shopName,
                        customerCount = existingSummary.customerCount,
                        outstandingPaise = existingSummary.totalOutstandingPaise,
                        lastUsedDate = existingSummary.lastUsedDate,
                    ),
                local =
                    KhataSummary(
                        shopName = localSummary.shopName,
                        customerCount = localSummary.customerCount,
                        outstandingPaise = localSummary.totalOutstandingPaise,
                        lastUsedDate = localSummary.lastUsedDate,
                    ),
            )

        private companion object {
            const val TAG = "Otp"
            const val DEFAULT_EXPIRY_SECONDS = 300L

            const val MODE_RESTORED = "restored"
            const val MODE_ATTACHED = "attached"
            const val MODE_CONFLICT = "conflict"
            const val MODE_KEPT_LOCAL = "kept_local"
            const val MODE_CHANGE_NUMBER_OLD = "change_number_old"
            const val MODE_CHANGE_NUMBER_NEW = "change_number_new"
        }
    }

/** §2's `otp_challenge.purpose`. */
enum class OtpPurpose(
    val wire: String,
) {
    SIGNIN("signin"),
    CHANGE_NUMBER_OLD("change_number_old"),
    CHANGE_NUMBER_NEW("change_number_new"),
}

/** §5's collision answer. The names are the buttons the merchant actually saw. */
enum class ConflictChoice(
    val wire: String,
) {
    /** `restore_conflict_keep_this` — and the number stays where it was. */
    KEEP_THIS("keep_this"),

    /** `restore_conflict_keep_old` — this device moves onto the older khata. */
    KEEP_OLD("keep_old"),
}

/**
 * A live challenge, as the client needs to hold it.
 *
 * [expiresAt] is kept because it is what makes `otp_error_expired` decidable without a round trip,
 * and [resendAfterSeconds] because `otp_resend_in` counts down in seconds.
 */
data class OtpChallenge(
    val id: String,
    val phoneE164: String,
    val purpose: OtpPurpose,
    val expiresAt: Instant,
    val resendAfterSeconds: Int,
)

sealed interface SendOutcome {
    data class Sent(
        val challenge: OtpChallenge,
    ) : SendOutcome

    /** §5's cooldown or §3.2's caps. [retryAfterSeconds] is the server's, where it gave one. */
    data class TooSoon(
        val retryAfterSeconds: Int?,
    ) : SendOutcome

    /** §5's format rule, refused server-side. The client checks first, so this is a backstop. */
    data object InvalidNumber : SendOutcome

    data object Offline : SendOutcome

    data object Failed : SendOutcome
}

sealed interface VerifyOutcome {
    /**
     * §5's `restored` and `attached` — the two outcomes that carry a token.
     *
     * [restored] separates them because only a restore can be an identity change; an attach returns
     * the account the device was already on.
     */
    data class Session(
        val accountId: String,
        val deviceToken: String,
        val restored: Boolean,
    ) : VerifyOutcome

    /** §5's collision. The challenge is still live and carries the answer back. */
    data class Conflict(
        val summaries: ConflictSummaries,
    ) : VerifyOutcome

    data object KeptLocal : VerifyOutcome

    /** One half of the change-number flow proved. No token, nothing attached. */
    data class NumberProved(
        val purpose: OtpPurpose,
    ) : VerifyOutcome

    /** The 2026-07-28 entry: no bearer and no khata on that number. Nothing was minted. */
    data object NoKhataOnThisNumber : VerifyOutcome

    data class Refused(
        val problem: CodeProblem,
    ) : VerifyOutcome

    data object Offline : VerifyOutcome

    data object Failed : VerifyOutcome
}

/** The three shipped `otp_error_*` strings, chosen on the device — see `problemNow`. */
enum class CodeProblem {
    WRONG_CODE,
    EXPIRED,
    TOO_MANY_TRIES,
}

sealed interface ChangeOutcome {
    data class Changed(
        val phoneE164: String,
    ) : ChangeOutcome

    /** §3.1's `phone_in_use` — `error_phone_in_use`. */
    data object NumberInUse : ChangeOutcome

    /** One or both halves were missing or stale. Both answers are "verify both numbers again". */
    data object NotProved : ChangeOutcome

    data object Offline : ChangeOutcome

    data object Failed : ChangeOutcome
}

data class ConflictSummaries(
    val existing: KhataSummary,
    val local: KhataSummary,
)

/**
 * §5's summary block: what tells two khatas apart.
 *
 * All four fields are rendered, through the four ordered placeholders on
 * `restore_conflict_this_summary` and `restore_conflict_old_summary` — the copy change that
 * closed the gap phase 6 shipped around. Nothing is
 * composed in Kotlin; the sentence is the translator's and the values go into it.
 */
data class KhataSummary(
    val shopName: String,
    val customerCount: Int,
    val outstandingPaise: Long,
    val lastUsedDate: String?,
)
