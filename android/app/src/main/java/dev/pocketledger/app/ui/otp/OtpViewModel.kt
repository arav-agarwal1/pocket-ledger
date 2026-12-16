package dev.pocketledger.app.ui.otp

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.R
import dev.pocketledger.app.data.identity.BootstrapCoordinator
import dev.pocketledger.app.data.identity.ChangeOutcome
import dev.pocketledger.app.data.identity.CodeProblem
import dev.pocketledger.app.data.identity.ConflictChoice
import dev.pocketledger.app.data.identity.ConflictSummaries
import dev.pocketledger.app.data.identity.IdentityChange
import dev.pocketledger.app.data.identity.OtpChallenge
import dev.pocketledger.app.data.identity.OtpCoordinator
import dev.pocketledger.app.data.identity.OtpPurpose
import dev.pocketledger.app.data.identity.SendOutcome
import dev.pocketledger.app.data.identity.VerifyOutcome
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.sync.SyncTrigger
import dev.pocketledger.app.domain.matchesExpectedNumber
import dev.pocketledger.app.domain.toE164
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Drives all four of `docs/SPEC.md` §18 phase 6's flows: attach, restore, the collision, and change
 * of number. One view model, because they are one conversation — a number, then a code — and the
 * only thing that differs is what the server does at the end of it.
 *
 * **Every user-visible string is a resource id here** (invariant 11). Nothing composes a sentence
 * and nothing formats one; the screen resolves the id and that is the whole of the mapping.
 */
@HiltViewModel
class OtpViewModel
    @Inject
    constructor(
        private val otp: OtpCoordinator,
        private val bootstrap: BootstrapCoordinator,
        private val syncTrigger: SyncTrigger,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(OtpUiState())
        val state: StateFlow<OtpUiState> = mutableState.asStateFlow()

        /**
         * Start a flow.
         *
         * [expectedLastFour] is §4.4's SIGN_IN_TO_RESTORE case: probe already told the app which
         * number this khata is behind, and the screen has already told the merchant. Holding it here
         * is what lets [sendCode] refuse a mistyped number without spending an SMS.
         */
        fun begin(
            flow: OtpFlow,
            expectedLastFour: String? = null,
        ) {
            mutableState.value =
                OtpUiState(
                    flow = flow,
                    step = OtpStep.PHONE_ENTRY,
                    expectedLastFour = expectedLastFour,
                )
        }

        /**
         * §5 is India-only in v1, so what belongs in this field is ten digits.
         *
         * Filtered and capped rather than taken as typed. `toE164` already refuses anything else,
         * but it refuses it at the moment the merchant taps send — after he has watched the field
         * accept a paste that could never have been a number, and after `otp_send`'s three-per-
         * fifteen-minutes has one fewer left in it if the refusal had been the server's.
         */
        fun onPhoneChanged(input: String) {
            mutableState.update {
                it.copy(phoneInput = input.filter(Char::isDigit).take(NATIONAL_DIGITS), message = null)
            }
        }

        /** §5's code is six digits. The filter was here; the length is new. */
        fun onCodeChanged(input: String) {
            mutableState.update {
                it.copy(codeInput = input.filter(Char::isDigit).take(OTP_CODE_LENGTH), message = null)
            }
        }

        /**
         * §5's `otp/send`, with the precheck in front of it.
         *
         * The precheck is deliberate and it exists to keep the
         * ordinary typo off the server path entirely: on a restore, the app knows the last four
         * digits of the number the khata is actually behind, so a mismatch is a mistake it can
         * catch before an SMS is paid for and before a `404` has to explain itself with a string
         * that does not exist.
         */
        fun sendCode() {
            val state = mutableState.value
            if (state.inFlight) return

            val e164 = toE164(state.phoneInput)
            if (e164 == null) {
                show(R.string.error_phone_invalid)
                return
            }
            if (!matchesExpectedNumber(e164, state.expectedLastFour)) {
                // `restore_signin_body` has already named the ending on screen, so a mismatch is a
                // mistyped number. `error_phone_not_found` says exactly that, one layer before the
                // server would — and no SMS is spent. The string is the 2026-07-28 copy decision;
                // before it this fell back to `error_generic`, which told the merchant nothing.
                Log.i(TAG, "sign-in number does not match the probed ending; not sending")
                show(R.string.error_phone_not_found)
                return
            }

            launch {
                applySend(otp.send(e164, state.flow.sendPurpose), state.flow.sendPurpose)
            }
        }

        /** §5's resend, offered once the 30-second cooldown has run out. */
        fun resend() {
            val challenge = mutableState.value.challenge ?: return
            mutableState.update { it.copy(phoneInput = it.phoneInput, codeInput = "") }
            launch {
                applySend(otp.send(challenge.phoneE164, challenge.purpose), challenge.purpose)
            }
        }

        /** Back to the number, keeping the flow — `otp_change_number`. */
        fun editNumber() {
            mutableState.update {
                it.copy(step = OtpStep.PHONE_ENTRY, challenge = null, codeInput = "", message = null)
            }
        }

        fun verify() {
            val state = mutableState.value
            val challenge = state.challenge ?: return
            if (state.inFlight) return
            launch { apply(otp.verify(challenge, state.codeInput), challenge, null) }
        }

        /** §5's explicit choice, carried back on the challenge the conflict deliberately kept live. */
        fun resolveConflict(choice: ConflictChoice) {
            val state = mutableState.value
            val challenge = state.challenge ?: return
            if (state.inFlight) return
            launch { apply(otp.verify(challenge, state.codeInput, choice), challenge, choice) }
        }

        private suspend fun applySend(
            outcome: SendOutcome,
            purpose: OtpPurpose,
        ) {
            when (outcome) {
                is SendOutcome.Sent -> {
                    events.emit("otp_requested", mapOf("purpose" to purpose.wire))
                    onChallenge(outcome.challenge)
                }

                is SendOutcome.TooSoon -> {
                    events.emit("otp_failed", mapOf("reason" to "too_soon"))
                    show(R.string.otp_error_too_many)
                }

                is SendOutcome.InvalidNumber -> {
                    events.emit("otp_failed", mapOf("reason" to "invalid_number"))
                    show(R.string.error_phone_invalid)
                }

                is SendOutcome.Offline -> {
                    events.emit("otp_failed", mapOf("reason" to "offline"))
                    show(R.string.error_no_internet)
                }

                is SendOutcome.Failed -> {
                    events.emit("otp_failed", mapOf("reason" to "server"))
                    show(R.string.error_server)
                }
            }
        }

        private suspend fun apply(
            outcome: VerifyOutcome,
            challenge: OtpChallenge,
            choice: ConflictChoice?,
        ) {
            recordVerifyOutcome(outcome)
            if (choice != null && (outcome is VerifyOutcome.Session || outcome is VerifyOutcome.KeptLocal)) {
                events.emit("conflict_resolved", mapOf("choice" to choice.wire))
            }
            when (outcome) {
                is VerifyOutcome.Session -> adopt(outcome.accountId, outcome.deviceToken)

                is VerifyOutcome.Conflict ->
                    run {
                        events.emit("conflict_shown")
                        mutableState.update {
                            it.copy(step = OtpStep.CONFLICT, summaries = outcome.summaries, message = null)
                        }
                    }

                // Nothing moved and nothing rotated: this device carries on exactly as it was.
                is VerifyOutcome.KeptLocal -> finish(R.string.restore_conflict_keep_this)

                is VerifyOutcome.NumberProved -> onNumberProved(outcome.purpose, challenge)

                // §3.1's `phone_not_found`. Nothing was minted, so the merchant stays on the
                // sign-in screen and re-enters the number, and the screen says which thing went
                // wrong rather than that something did.
                is VerifyOutcome.NoKhataOnThisNumber -> {
                    mutableState.update { it.copy(step = OtpStep.PHONE_ENTRY, challenge = null, codeInput = "") }
                    show(R.string.error_phone_not_found)
                }

                is VerifyOutcome.Refused -> show(outcome.problem.stringRes())
                is VerifyOutcome.Offline -> show(R.string.error_no_internet)
                is VerifyOutcome.Failed -> show(R.string.error_server)
            }
        }

        private suspend fun recordVerifyOutcome(outcome: VerifyOutcome) {
            val verifiedMode =
                when (outcome) {
                    is VerifyOutcome.Session -> if (outcome.restored) "restored" else "attached"
                    is VerifyOutcome.Conflict -> "conflict"
                    is VerifyOutcome.KeptLocal -> "kept_local"
                    is VerifyOutcome.NumberProved -> outcome.purpose.wire
                    else -> null
                }
            if (verifiedMode != null) {
                events.emit("otp_verified", mapOf("mode" to verifiedMode))
                return
            }

            val failedReason =
                when (outcome) {
                    is VerifyOutcome.NoKhataOnThisNumber -> "phone_not_found"
                    is VerifyOutcome.Refused -> outcome.problem.name.lowercase()
                    is VerifyOutcome.Offline -> "offline"
                    is VerifyOutcome.Failed -> "server"
                    else -> null
                }
            if (failedReason != null) {
                events.emit("otp_failed", mapOf("reason" to failedReason))
            }
        }

        /**
         * The change-number flow's two halves, in order.
         *
         * The old number is proved first, then the screen asks for the new one; only when both are
         * proved does `/account/phone/change` have anything to check.
         */
        private suspend fun onNumberProved(
            purpose: OtpPurpose,
            challenge: OtpChallenge,
        ) {
            if (purpose == OtpPurpose.CHANGE_NUMBER_OLD) {
                mutableState.update {
                    it.copy(
                        step = OtpStep.PHONE_ENTRY,
                        flow = OtpFlow.CHANGE_NUMBER_NEW,
                        challenge = null,
                        phoneInput = "",
                        codeInput = "",
                        message = null,
                    )
                }
                return
            }

            when (val outcome = otp.changePhone(challenge.phoneE164)) {
                is ChangeOutcome.Changed -> {
                    syncTrigger.requestSync(fullPull = true)
                    finish(R.string.otp_verified)
                }

                is ChangeOutcome.NumberInUse -> show(R.string.error_phone_in_use)
                // Both halves have to be proved again; the flow restarts at the old number.
                is ChangeOutcome.NotProved -> restartChangeNumber()
                is ChangeOutcome.Offline -> show(R.string.error_no_internet)
                is ChangeOutcome.Failed -> show(R.string.error_server)
            }
        }

        private fun restartChangeNumber() {
            mutableState.update {
                it.copy(
                    step = OtpStep.PHONE_ENTRY,
                    flow = OtpFlow.CHANGE_NUMBER_OLD,
                    challenge = null,
                    phoneInput = "",
                    codeInput = "",
                    inFlight = false,
                    message = R.string.error_generic,
                )
            }
        }

        /**
         * Hand the new session to [BootstrapCoordinator], which owns the identity change.
         *
         * A restore onto a different account clears the local mirror, so the same guard that
         * protects "start fresh" protects this: rows that never reached the server exist nowhere
         * else, and where they cannot be drained the app refuses rather than destroying them.
         */
        private suspend fun adopt(
            accountId: String,
            deviceToken: String,
        ) {
            when (bootstrap.adoptOtpSession(accountId, deviceToken)) {
                is IdentityChange.Applied -> {
                    syncTrigger.requestSync(fullPull = true)
                    finish(R.string.otp_verified)
                }

                is IdentityChange.WouldDestroyUnsentRows -> {
                    // Same dead end phase 5 recorded, reached from a second door. The copy that
                    // would let a merchant decide does not exist, so nothing is destroyed.
                    Log.w(TAG, "otp restore blocked: unsent rows with no way to send them")
                    show(R.string.error_generic)
                }
            }
        }

        private fun onChallenge(challenge: OtpChallenge) {
            mutableState.update {
                it.copy(
                    step = OtpStep.CODE_ENTRY,
                    challenge = challenge,
                    codeInput = "",
                    message = null,
                    resendInSeconds = challenge.resendAfterSeconds,
                )
            }
            countDownResend()
        }

        /** `otp_resend_in` — §5's 30 seconds, ticking, then `otp_resend`. */
        private fun countDownResend() {
            viewModelScope.launch {
                while (mutableState.value.resendInSeconds > 0) {
                    delay(ONE_SECOND_MILLIS)
                    mutableState.update { it.copy(resendInSeconds = (it.resendInSeconds - 1).coerceAtLeast(0)) }
                }
            }
        }

        private fun finish(
            @StringRes message: Int,
        ) {
            mutableState.update {
                it.copy(step = OtpStep.DONE, inFlight = false, message = message, challenge = null)
            }
        }

        private fun show(
            @StringRes message: Int,
        ) {
            mutableState.update { it.copy(inFlight = false, message = message) }
        }

        private fun launch(block: suspend () -> Unit) {
            mutableState.update { it.copy(inFlight = true, message = null) }
            viewModelScope.launch {
                block()
                mutableState.update { if (it.step == OtpStep.DONE) it else it.copy(inFlight = false) }
            }
        }

        private fun CodeProblem.stringRes(): Int =
            when (this) {
                CodeProblem.WRONG_CODE -> R.string.otp_error_wrong
                CodeProblem.EXPIRED -> R.string.otp_error_expired
                CodeProblem.TOO_MANY_TRIES -> R.string.otp_error_too_many
            }

        private companion object {
            /** §5 is India-only in v1: ten national digits, and a six-digit code. */
            const val NATIONAL_DIGITS = 10
            const val OTP_CODE_LENGTH = 6

            const val TAG = "Otp"
            const val ONE_SECOND_MILLIS = 1_000L
        }
    }

/** Which of §18 phase 6's flows the merchant is in. Decides the copy and the send purpose. */
enum class OtpFlow(
    val sendPurpose: OtpPurpose,
) {
    /** The nudge and the settings banner — `otp_phone_title`. §5's `attached`. */
    ADD_NUMBER(OtpPurpose.SIGNIN),

    /** §4.4's SIGN_IN_TO_RESTORE — `restore_signin_title`. §5's `restored`. */
    SIGN_IN_TO_RESTORE(OtpPurpose.SIGNIN),

    /** §5's change of number, first half — `otp_change_title`. */
    CHANGE_NUMBER_OLD(OtpPurpose.CHANGE_NUMBER_OLD),

    /** Second half, on the new number. */
    CHANGE_NUMBER_NEW(OtpPurpose.CHANGE_NUMBER_NEW),
}

enum class OtpStep {
    PHONE_ENTRY,
    CODE_ENTRY,
    CONFLICT,
    DONE,
}

data class OtpUiState(
    val flow: OtpFlow = OtpFlow.ADD_NUMBER,
    val step: OtpStep = OtpStep.PHONE_ENTRY,
    val phoneInput: String = "",
    val codeInput: String = "",
    val challenge: OtpChallenge? = null,
    val summaries: ConflictSummaries? = null,
    val inFlight: Boolean = false,
    val resendInSeconds: Int = 0,
    /**
     * The last four digits of the number this khata is behind, on the restore path only.
     *
     * §4.3's `phone_masked`, taken straight from the probe response — never sliced on the client.
     */
    val expectedLastFour: String? = null,
    /** A `strings.xml` id, never a sentence. Invariant 11 has no exception for error text. */
    @StringRes val message: Int? = null,
)
