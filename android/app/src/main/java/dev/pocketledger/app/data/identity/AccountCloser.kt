package dev.pocketledger.app.data.identity

import android.util.Log
import dev.pocketledger.app.R
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiErrorCode
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.ClosureRequestDto
import dev.pocketledger.app.data.repo.AccountMirror
import dev.pocketledger.app.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §15's five reason codes.
 *
 * The wire value and the label are held together here so they cannot drift apart: the server's
 * ENUM is the `code`, the merchant reads [labelRes], and neither is ever written as a literal at a
 * call site. Enum order is the order the form lists them in.
 */
enum class ClosureReason(
    val code: String,
    val labelRes: Int,
) {
    NOT_USING("not_using", R.string.closure_reason_not_using),
    USING_ANOTHER_APP("using_another_app", R.string.closure_reason_using_another_app),
    BUSINESS_CLOSED("business_closed", R.string.closure_reason_business_closed),
    PRIVACY_CONCERN("privacy_concern", R.string.closure_reason_privacy_concern),
    OTHER("other", R.string.closure_reason_other),
}

/**
 * §15 on the device — was `AccountDeleter`, renamed because it no longer describes a deletion.
 *
 * > The app captures why, sends the request, signs the handset out and clears the local mirror. A
 * > operator reviews it afterwards.
 *
 * **The server call goes first, and nothing local is touched until it succeeds.** The order is the
 * whole safety of this operation: clearing first and failing to reach the server would leave a
 * merchant with an empty handset and a live khata he can no longer get to unless he happens to have
 * verified a number. Doing it the other way round, a failed call costs him nothing at all.
 *
 * What the local clear removes is a *mirror* — invariant 12. Every row it drops still exists on the
 * server and still exists after a person reviews the request, which is why this can be done at all
 * while invariant 3 says nothing is ever deleted. Nothing of the merchant's is destroyed here or
 * anywhere behind here.
 */
@Singleton
class AccountCloser
    @Inject
    constructor(
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val tokenStore: TokenStore,
        private val mirror: AccountMirror,
        @param:IoDispatcher private val io: CoroutineDispatcher,
    ) {
        suspend fun requestClosure(
            reason: ClosureReason,
            note: String?,
        ): ClosureOutcome =
            withContext(io) {
                val body =
                    ClosureRequestDto(
                        reasonCode = reason.code,
                        // Blank is not a note, and the server would only trim it back to null.
                        reasonNote = note?.trim()?.takeIf { it.isNotEmpty() },
                    )
                when (val result = calls.callEmpty { api.requestClosure(body) }) {
                    is ApiResult.Success -> {
                        clearEverythingLocal()
                        ClosureOutcome.SENT
                    }

                    is ApiResult.NoNetwork -> ClosureOutcome.NO_NETWORK

                    is ApiResult.Failure ->
                        if (result.code in ALREADY_CLOSED) {
                            // The account is already signed out on the server — a second tap, or a
                            // request made from the merchant's other handset. Clearing locally is
                            // the completion of something that has already happened, not a new
                            // decision, and leaving the mirror would strand rows this token can no
                            // longer sync.
                            Log.i(TAG, "khata already closed (${result.code.wire}); clearing locally")
                            clearEverythingLocal()
                            ClosureOutcome.SENT
                        } else {
                            ClosureOutcome.FAILED
                        }
                }
            }

        /**
         * §15.3's *"clears local storage and Block Store"*, in that order and in full.
         *
         * The token goes last. Everything before it is a mirror of rows the server still holds; the
         * token is the credential that could still fetch them back inside §15.4's window, and
         * dropping it first would mean a crash halfway leaving a device with rows it can no longer
         * sync or clear.
         */
        private suspend fun clearEverythingLocal() {
            mirror.clearAfterAccountDeletion()
            // Prefs *and* the Block Store copy — otherwise the next cold start recovers the token of
            // an account that no longer accepts it and lands on `account_deleted` forever.
            tokenStore.clear()
            Log.i(TAG, "local mirror and Block Store cleared after the closure request")
        }

        private companion object {
            const val TAG = "Bootstrap"

            /** §3.1's four 401s, all of which mean this token can no longer act for the account. */
            val ALREADY_CLOSED =
                setOf(
                    ApiErrorCode.ACCOUNT_DELETED,
                    ApiErrorCode.TOKEN_INVALID,
                    ApiErrorCode.TOKEN_REVOKED,
                    ApiErrorCode.TOKEN_ROTATED,
                )
        }
    }

enum class ClosureOutcome {
    SENT,

    /** §15 needs the server. `error_no_internet` says the true thing: nothing has happened yet. */
    NO_NETWORK,

    FAILED,
}
