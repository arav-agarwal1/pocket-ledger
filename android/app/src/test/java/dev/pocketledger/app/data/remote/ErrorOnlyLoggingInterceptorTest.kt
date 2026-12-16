package dev.pocketledger.app.data.remote

import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException
import java.lang.reflect.Proxy

class ErrorOnlyLoggingInterceptorTest {
    private val sensitiveUrl =
        "https://api.example.com/v1/shops/ledger-7?phone=%2B919876543210&token=secret-token"
    private val request =
        Request
            .Builder()
            .url(sensitiveUrl)
            .header(AuthInterceptor.HEADER, "Bearer secret-token")
            .post("""{"customer":"Meena","amount_paise":50000}""".toRequestBody())
            .build()

    @Test
    fun `an HTTP failure logs only method and status`() {
        val messages = mutableListOf<String>()
        val response =
            Response
                .Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(503)
                .message("phone +919876543210 owes 500 rupees")
                .body("""{"ledger":"Meena owes 500 rupees","token":"secret-token"}""".toResponseBody())
                .build()

        val returned = ErrorOnlyLoggingInterceptor(messages::add).intercept(chainReturning(response))

        assertEquals(response, returned)
        assertEquals(listOf("HTTP POST failed with status 503"), messages)
        assertContainsNoMerchantData(messages.single())
    }

    @Test
    fun `a successful response records nothing`() {
        val messages = mutableListOf<String>()
        val response =
            Response
                .Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(204)
                .message("No Content")
                .body("".toResponseBody())
                .build()

        ErrorOnlyLoggingInterceptor(messages::add).intercept(chainReturning(response))

        assertEquals(emptyList<String>(), messages)
    }

    @Test
    fun `a transport failure logs its class without its sensitive message`() {
        val messages = mutableListOf<String>()
        val failure = IOException("failed for $sensitiveUrl with secret-token")

        assertThrows(IOException::class.java) {
            ErrorOnlyLoggingInterceptor(messages::add).intercept(chainThrowing(failure))
        }

        assertEquals(listOf("HTTP POST failed before a response (IOException)"), messages)
        assertContainsNoMerchantData(messages.single())
    }

    private fun chainReturning(response: Response): Interceptor.Chain = chain { response }

    private fun chainThrowing(failure: IOException): Interceptor.Chain = chain { throw failure }

    private fun chain(proceed: () -> Response): Interceptor.Chain =
        Proxy.newProxyInstance(
            Interceptor.Chain::class.java.classLoader,
            arrayOf(Interceptor.Chain::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "request" -> request
                "proceed" -> proceed()
                else -> error("unexpected Chain call: ${method.name}")
            }
        } as Interceptor.Chain

    private fun assertContainsNoMerchantData(message: String) {
        listOf("api.example.com", "ledger-7", "9876543210", "secret-token", "Meena", "50000")
            .forEach { secret -> assertFalse(message.contains(secret), "diagnostic leaked $secret") }
    }
}
