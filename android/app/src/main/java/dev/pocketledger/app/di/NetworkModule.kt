package dev.pocketledger.app.di

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.pocketledger.app.BuildConfig
import dev.pocketledger.app.data.remote.AuthInterceptor
import dev.pocketledger.app.data.remote.ErrorOnlyLoggingInterceptor
import dev.pocketledger.app.data.remote.LedgerApi
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun json(): Json =
        Json {
            // The server adds fields over time and an old app must not fall over on one.
            ignoreUnknownKeys = true
            // The other half of the `extra="forbid"` contract: a property carrying `= null` is
            // dropped, a nullable property without a default is always written. That is what
            // keeps the six required-but-nullable fingerprint keys on the wire and keeps
            // `gaid`, `referred_by` and `install_referrer` off it until they have values.
            encodeDefaults = false
        }

    @Provides
    @Singleton
    fun okHttpClient(auth: AuthInterceptor): OkHttpClient {
        val builder =
            OkHttpClient
                .Builder()
                .addInterceptor(auth)
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (BuildConfig.DEBUG) {
            builder.addInterceptor(verboseLoggingInterceptor())
        } else {
            builder.addInterceptor(ErrorOnlyLoggingInterceptor())
        }
        return builder.build()
    }

    /**
     * `docs/SPEC.md` §16: verbose locally and on staging. Production uses
     * [ErrorOnlyLoggingInterceptor], which cannot inspect or emit request/response content.
     *
     * `Authorization` is redacted. The bearer token is the merchant's entire identity and the
     * server keeps only its sha256, so it must not sit in logcat on every request.
     */
    private fun verboseLoggingInterceptor(): HttpLoggingInterceptor =
        HttpLoggingInterceptor()
            .apply {
                level = HttpLoggingInterceptor.Level.BODY
                redactHeader(AuthInterceptor.HEADER)
            }

    @Provides
    @Singleton
    fun retrofit(
        client: OkHttpClient,
        json: Json,
    ): Retrofit =
        Retrofit
            .Builder()
            // §16 and docs/CONVENTIONS.md: never hardcoded, always from the build type. Retrofit
            // requires a trailing slash and BuildConfig carries none, so it is added here rather
            // than duplicated into three buildConfigField literals.
            .baseUrl(BuildConfig.API_BASE_URL.trimEnd('/') + "/")
            .client(client)
            .addConverterFactory(json.asConverterFactory(JSON_MEDIA_TYPE.toMediaType()))
            .build()

    @Provides
    @Singleton
    fun ledgerApi(retrofit: Retrofit): LedgerApi = retrofit.create(LedgerApi::class.java)

    private const val JSON_MEDIA_TYPE = "application/json"
    private const val CONNECT_TIMEOUT_SECONDS = 15L
    private const val READ_TIMEOUT_SECONDS = 30L
}
