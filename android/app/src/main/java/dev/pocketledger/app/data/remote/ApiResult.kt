package dev.pocketledger.app.data.remote

/**
 * The outcome of one API call, in the three shapes `docs/SPEC.md` §4.4 actually branches on.
 *
 * [NoNetwork] is kept separate from a [Failure] carrying `server_error` on purpose. §4.4 sends a
 * network error to OFFLINE, where invariant 1 says the merchant keeps working against local
 * SQLite; a 500 is the server saying something, and §3.1 sends that to `error_server`. Collapsing
 * them would tell a merchant with a working connection that he has none.
 */
sealed interface ApiResult<out T> {
    data class Success<out T>(
        val body: T,
    ) : ApiResult<T>

    data class Failure(
        val code: ApiErrorCode,
        val httpStatus: Int,
        /** §3.1's `retry_after`, in seconds. Present on `rate_limited` and `rotation_flap`. */
        val retryAfterSeconds: Int? = null,
    ) : ApiResult<Nothing>

    /** No usable connection: DNS, timeout, connection refused. §4.4's "network error". */
    data object NoNetwork : ApiResult<Nothing>
}
