package dev.pocketledger.app.data.remote

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import retrofit2.Response
import java.io.IOException

/** `docs/SPEC.md` §3.1, exhaustively — every code in the table, plus the shapes the table omits. */
class ApiCallerTest {
    private val caller = ApiCaller(Json { ignoreUnknownKeys = true })

    private fun error(
        status: Int,
        body: String,
        headers: Headers = Headers.headersOf(),
    ): Response<String> = Response.error(body.toResponseBody("application/json".toMediaType()), rawResponse(status, headers))

    private fun rawResponse(
        status: Int,
        headers: Headers,
    ) = okhttp3.Response
        .Builder()
        .code(status)
        .message("test")
        .protocol(okhttp3.Protocol.HTTP_1_1)
        .request(
            okhttp3.Request
                .Builder()
                .url("http://localhost/v1/session/validate")
                .build(),
        ).headers(headers)
        .body("".toResponseBody("application/json".toMediaType()))
        .build()

    private fun envelope(
        code: String,
        retryAfter: Int? = null,
    ): String {
        val retry = retryAfter?.let { """, "retry_after": $it""" }.orEmpty()
        return """{"error": {"code": "$code", "message": "device superseded"$retry}}"""
    }

    @Test
    fun `a 2xx with a body is a success`() =
        runTest {
            val result = caller.call { Response.success("ok") }

            assertEquals(ApiResult.Success("ok"), result)
        }

    /** §4.4's "network error" branch, and the only thing that reaches it. */
    @Test
    fun `an IOException is NoNetwork, not a server error`() =
        runTest {
            val result = caller.call<String> { throw IOException("connection refused") }

            assertEquals(ApiResult.NoNetwork, result)
        }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(
        "400, validation_failed",
        "401, token_invalid",
        "401, token_rotated",
        "401, token_revoked",
        "401, account_deleted",
        "404, not_found",
        "409, phone_in_use",
        "409, sync_conflict",
        "413, photo_too_large",
        "429, rate_limited",
        "429, rotation_flap",
        "500, server_error",
    )
    fun `every code in the section 3_1 table maps to itself`(
        status: Int,
        code: String,
    ) = runTest {
        val result = caller.call { error(status, envelope(code)) }

        val failure = result as ApiResult.Failure
        assertEquals(code, failure.code.wire)
        assertEquals(status, failure.httpStatus)
    }

    @Test
    fun `retry_after is read from the body`() =
        runTest {
            val result = caller.call { error(429, envelope("rate_limited", retryAfter = 3600)) }

            assertEquals(3600, (result as ApiResult.Failure).retryAfterSeconds)
        }

    /** The server sets both. A proxy that drops the body must not cost the app its backoff. */
    @Test
    fun `retry_after falls back to the header`() =
        runTest {
            val headers = Headers.headersOf("Retry-After", "600")
            val result = caller.call { error(429, envelope("rotation_flap"), headers) }

            assertEquals(600, (result as ApiResult.Failure).retryAfterSeconds)
        }

    @Test
    fun `retry_after is absent when neither carries it`() =
        runTest {
            val result = caller.call { error(401, envelope("token_rotated")) }

            assertNull((result as ApiResult.Failure).retryAfterSeconds)
        }

    /**
     * The important one. A captive portal or a misconfigured proxy answering 401 with an HTML page
     * must not be read as `token_invalid` — the app's response to `token_invalid` is to wipe the
     * merchant's only copy of his device token. `server_error` costs a retry and nothing else.
     */
    @Test
    fun `an unparseable 401 body is server_error, never token_invalid`() =
        runTest {
            val result = caller.call { error(401, "<html><body>Sign in to the Wi-Fi</body></html>") }

            assertEquals(ApiErrorCode.SERVER_ERROR, (result as ApiResult.Failure).code)
        }

    @Test
    fun `a code outside the section 3_1 set is server_error`() =
        runTest {
            val result = caller.call { error(401, envelope("token_expired_or_something")) }

            assertEquals(ApiErrorCode.SERVER_ERROR, (result as ApiResult.Failure).code)
        }

    @Test
    fun `an empty error body is server_error`() =
        runTest {
            val result = caller.call { error(500, "") }

            assertEquals(ApiErrorCode.SERVER_ERROR, (result as ApiResult.Failure).code)
        }

    @Test
    fun `message is parsed but never escapes the envelope`() =
        runTest {
            // §3.1: `message` is for logs only. ApiResult carries no slot for it, by construction.
            val result = caller.call { error(401, envelope("token_rotated")) } as ApiResult.Failure

            assertEquals(ApiErrorCode.TOKEN_ROTATED, result.code)
        }
}
