package dev.pocketledger.app.data.remote

import dev.pocketledger.app.data.identity.TokenStore
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `Authorization: Bearer <device_token>` on every request that has a token to send —
 * `docs/SPEC.md` §3.
 *
 * Reads [TokenStore.local], not [TokenStore.resolve]: the resolve path reaches Play services, and
 * putting that on every HTTP call would add a Block Store round trip to each one. The Block Store
 * lookup belongs to cold start, which runs it once.
 *
 * The header goes on unauthenticated endpoints too. `bootstrap/probe` and `bootstrap/create`
 * ignore it, and the alternative — a per-endpoint allowlist here — is a second place for the
 * §3.3/§3.4 split to be recorded and drift from.
 */
@Singleton
class AuthInterceptor
    @Inject
    constructor(
        private val tokenStore: TokenStore,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val token = tokenStore.local() ?: return chain.proceed(request)
            return chain.proceed(
                request
                    .newBuilder()
                    .header(HEADER, "Bearer $token")
                    .build(),
            )
        }

        companion object {
            const val HEADER = "Authorization"
        }
    }
