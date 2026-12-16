package dev.pocketledger.app.data.remote

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Production-only HTTP diagnostics for `docs/SPEC.md` §16.
 *
 * The diagnostic deliberately has no access to bodies, headers, URLs, exception messages or stack
 * traces. A URL can contain a phone number or a ledger identifier, headers carry the bearer token,
 * and bodies carry the khata itself. Method, status and exception class are enough to distinguish a
 * refused response from a transport failure without copying merchant data into logcat.
 */
internal class ErrorOnlyLoggingInterceptor(
    private val log: (String) -> Unit = { message -> Log.w(TAG, message) },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val method = chain.request().method
        return try {
            chain.proceed(chain.request()).also { response ->
                if (!response.isSuccessful) {
                    log("HTTP $method failed with status ${response.code}")
                }
            }
        } catch (failure: IOException) {
            log("HTTP $method failed before a response (${failure.javaClass.simpleName})")
            throw failure
        }
    }

    private companion object {
        const val TAG = "LedgerNetwork"
    }
}
