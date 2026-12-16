package dev.pocketledger.app.data.remote

import dev.pocketledger.app.data.remote.dto.ClaimRequestDto
import dev.pocketledger.app.data.remote.dto.ClaimResponseDto
import dev.pocketledger.app.data.remote.dto.ClosureRequestDto
import dev.pocketledger.app.data.remote.dto.ConfigDto
import dev.pocketledger.app.data.remote.dto.CreateRequestDto
import dev.pocketledger.app.data.remote.dto.CreateResponseDto
import dev.pocketledger.app.data.remote.dto.EventsRequestDto
import dev.pocketledger.app.data.remote.dto.OtpSendRequestDto
import dev.pocketledger.app.data.remote.dto.OtpSendResponseDto
import dev.pocketledger.app.data.remote.dto.OtpVerifyRequestDto
import dev.pocketledger.app.data.remote.dto.OtpVerifyResponseDto
import dev.pocketledger.app.data.remote.dto.PhoneChangeRequestDto
import dev.pocketledger.app.data.remote.dto.PhoneChangeResponseDto
import dev.pocketledger.app.data.remote.dto.PhotoDto
import dev.pocketledger.app.data.remote.dto.PhotoManifestDto
import dev.pocketledger.app.data.remote.dto.PhotoUploadRequestDto
import dev.pocketledger.app.data.remote.dto.ProbeRequestDto
import dev.pocketledger.app.data.remote.dto.ProbeResponseDto
import dev.pocketledger.app.data.remote.dto.PullResponseDto
import dev.pocketledger.app.data.remote.dto.PushRequestDto
import dev.pocketledger.app.data.remote.dto.PushResponseDto
import dev.pocketledger.app.data.remote.dto.ValidateRequestDto
import dev.pocketledger.app.data.remote.dto.ValidateResponseDto
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/**
 * `docs/SPEC.md` §3.3 and §3.4. Phase 2 needs three calls and declares three; the rest of §3.4
 * arrives with the phase that uses it.
 *
 * Paths are relative — the base URL comes from `BuildConfig.API_BASE_URL` and already carries
 * `/v1`, per §16. Every method returns `Response<T>` rather than a bare body so [ApiCaller] can
 * read §3.1's envelope off a non-2xx instead of catching an exception for a documented outcome.
 */
interface LedgerApi {
    /** §12. Unauthenticated and always fail-open on the client. */
    @GET("config")
    suspend fun config(
        @Query("app_version") appVersion: String,
    ): Response<ConfigDto>

    /** Offers a restore, or doesn't. Never restores anything by itself — I6, §4.3. */
    @POST("bootstrap/probe")
    suspend fun probe(
        @Body body: ProbeRequestDto,
    ): Response<ProbeResponseDto>

    /** Idempotently links a provisional local account/shop, or serves a legacy server-minted create. */
    @POST("bootstrap/create")
    suspend fun create(
        @Body body: CreateRequestDto,
    ): Response<CreateResponseDto>

    /**
     * Authenticated by [AuthInterceptor]. Its four 401s are the whole of §4.4's decision tree, and
     * since 2026-07-27 a 200 can carry a rotated token — §4.5's third trigger.
     */
    @POST("session/validate")
    suspend fun validate(
        @Body body: ValidateRequestDto,
    ): Response<ValidateResponseDto>

    /**
     * Take this khata onto this handset — §4.4, §4.5.
     *
     * The only call in §3.4 that works without a bearer. [AuthInterceptor] attaches one when the
     * device holds a token (§4.4's ACTIVE_ELSEWHERE reclaim) and attaches nothing when it does not
     * (the RESTORE_PROMPT path), which is exactly the two-mode contract the server implements.
     */
    @POST("session/claim")
    suspend fun claim(
        @Body body: ClaimRequestDto,
    ): Response<ClaimResponseDto>

    /**
     * §6's push. Ops go in outbox insertion order and the server applies them in the order
     * received — **never reorder or parallelise a batch** (D5).
     */
    @POST("sync/push")
    suspend fun push(
        @Body body: PushRequestDto,
    ): Response<PushResponseDto>

    /** §6's pull: everything in this shop above `since_version`, ordered by version. */
    @GET("sync/pull")
    suspend fun pull(
        @Query("shop_id") shopId: String,
        @Query("since_version") sinceVersion: Long,
        @Query("limit") limit: Int,
    ): Response<PullResponseDto>

    /** §5: put six digits on a handset. Unauthenticated, and rate-limited by phone and by IP (§3.2). */
    @POST("otp/send")
    suspend fun otpSend(
        @Body body: OtpSendRequestDto,
    ): Response<OtpSendResponseDto>

    /**
     * §5's sign-in algorithm, plus the two change-number halves.
     *
     * The second call in §3 whose bearer is optional. [AuthInterceptor] attaches one when the device
     * holds a token — which names the khata currently on this handset and makes §5's `attached` and
     * `conflict` branches reachable — and attaches nothing on §4.4's SIGN_IN_TO_RESTORE path, where
     * a restore is the only thing the call can mean.
     */
    @POST("otp/verify")
    suspend fun otpVerify(
        @Body body: OtpVerifyRequestDto,
    ): Response<OtpVerifyResponseDto>

    /** §5's change of number. Authenticated, and refused unless both halves have already verified. */
    @POST("account/phone/change")
    suspend fun changePhone(
        @Body body: PhoneChangeRequestDto,
    ): Response<PhoneChangeResponseDto>

    /**
     * §9's upload — the transport behind the `upload_photo` outbox op, and **not** part of a
     * `/sync/push` batch.
     */
    @POST("photos")
    suspend fun uploadPhoto(
        @Body body: PhotoUploadRequestDto,
    ): Response<PhotoDto>

    /** §9's `delete_photo`. Invariant 3: the server marks the row deleted and keeps it. */
    @DELETE("photos/{id}")
    suspend fun deletePhoto(
        @Path("id") photoId: String,
    ): Response<Unit>

    /** §9's restore manifest, fetched after a full pull rather than on every cycle. */
    @GET("photos")
    suspend fun photoManifest(): Response<PhotoManifestDto>

    /**
     * One photo's bytes. §3.4 offers *"image bytes, or `{ data_b64, content_type }`"* and the server
     * sends bytes (D13: base64 wastes a third of the transfer).
     *
     * `@Streaming` is deliberate even at 200 KB: without it OkHttp buffers the whole body into
     * memory before the call returns, and this is called once per photo as a screen scrolls.
     */
    @Streaming
    @GET("photos/{id}")
    suspend fun photoBytes(
        @Path("id") photoId: String,
    ): Response<ResponseBody>

    /**
     * §15.2: send the closure request — one reason code and an optional note — and get a 204.
     *
     * The server writes the request row, marks the account `pending_delete` and deactivates every
     * device. **Nothing is destroyed, here or later.** An operator reviews the request
     * afterwards; the 204 is the app's signal to clear its own mirror and sign out.
     */
    @POST("account/closure-request")
    suspend fun requestClosure(
        @Body body: ClosureRequestDto,
    ): Response<Unit>

    /** §10. First-party, authenticated, maximum 50 events per batch. */
    @POST("events")
    suspend fun events(
        @Body body: EventsRequestDto,
    ): Response<Unit>
}
