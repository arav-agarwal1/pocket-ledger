package dev.pocketledger.app.data.remote

import android.util.Log
import kotlinx.serialization.json.Json
import retrofit2.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns a Retrofit [Response] into an [ApiResult], applying `docs/SPEC.md` §3.1.
 *
 * One place does this for the whole app so that a `token_rotated` cannot be read as a
 * `token_revoked` at one call site and not another — the two differ by whether the merchant's
 * token gets wiped.
 */
@Singleton
class ApiCaller
    @Inject
    constructor(
        private val json: Json,
    ) {
        suspend fun <T : Any> call(block: suspend () -> Response<T>): ApiResult<T> =
            try {
                classify(block())
            } catch (e: IOException) {
                // §4.4's "network error" branch, and only this. Everything else is the server talking.
                Log.i(TAG, "no usable connection", e)
                ApiResult.NoNetwork
            }

        /**
         * For the endpoints §3.4 answers with a bodyless 2xx — `DELETE /v1/photos/{id}` and
         * `DELETE /v1/account`, both 204.
         *
         * [call] cannot serve these: it reads a null body on a success as the server contradicting
         * its own contract, which is the right reading everywhere a body is promised and the wrong
         * one where none is. Separating them keeps that check strict rather than loosening it for
         * every call in the app.
         */
        suspend fun callEmpty(block: suspend () -> Response<Unit>): ApiResult<Unit> =
            try {
                val response = block()
                if (response.isSuccessful) ApiResult.Success(Unit) else failure(response)
            } catch (e: IOException) {
                Log.i(TAG, "no usable connection", e)
                ApiResult.NoNetwork
            }

        private fun <T : Any> classify(response: Response<T>): ApiResult<T> {
            val body = response.body()
            if (response.isSuccessful) {
                return if (body != null) {
                    ApiResult.Success(body)
                } else {
                    // A 2xx with nothing in it is the server contradicting §3.3. Nothing in phase 2
                    // has a bodyless success, so this is a defect somewhere, not a state to model.
                    Log.w(TAG, "empty body on a ${response.code()}")
                    ApiResult.Failure(ApiErrorCode.SERVER_ERROR, response.code())
                }
            }
            return failure(response)
        }

        /**
         * An unparseable body, or a `code` outside §3.1's set, becomes `server_error` **whatever the
         * status was**. That is deliberate and it is the non-destructive choice: a captive portal or a
         * proxy answering 401 with an HTML page must not be read as `token_invalid`, because the app's
         * response to `token_invalid` is to wipe the merchant's only copy of his token. `server_error`
         * retries with backoff, which costs a delay and nothing else.
         */
        private fun failure(response: Response<*>): ApiResult.Failure {
            val status = response.code()
            val raw = runCatching { response.errorBody()?.string() }.getOrNull()
            val envelope =
                raw
                    ?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { json.decodeFromString<ErrorEnvelopeDto>(it) }.getOrNull() }

            val code = ApiErrorCode.fromWire(envelope?.error?.code)
            if (code == null) {
                Log.w(TAG, "unrecognised error envelope on a $status; treating as server_error")
                return ApiResult.Failure(ApiErrorCode.SERVER_ERROR, status, retryAfterHeader(response))
            }

            // §3.1 puts retry_after in the body. The header is set alongside it and is read as a
            // fallback so a proxy that strips the body still gets the backoff right.
            val retryAfter = envelope?.error?.retryAfter ?: retryAfterHeader(response)
            Log.i(TAG, "api error ${code.wire} on a $status")
            return ApiResult.Failure(code, status, retryAfter)
        }

        private fun retryAfterHeader(response: Response<*>): Int? = response.headers()["Retry-After"]?.toIntOrNull()

        private companion object {
            const val TAG = "ApiCaller"
        }
    }
