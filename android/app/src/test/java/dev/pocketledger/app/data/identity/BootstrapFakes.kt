package dev.pocketledger.app.data.identity

import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.AccountDto
import dev.pocketledger.app.data.remote.dto.ClaimRequestDto
import dev.pocketledger.app.data.remote.dto.ClaimResponseDto
import dev.pocketledger.app.data.remote.dto.ClosureRequestDto
import dev.pocketledger.app.data.remote.dto.ConfigDto
import dev.pocketledger.app.data.remote.dto.CreateRequestDto
import dev.pocketledger.app.data.remote.dto.CreateResponseDto
import dev.pocketledger.app.data.remote.dto.CreateShopDto
import dev.pocketledger.app.data.remote.dto.EventsRequestDto
import dev.pocketledger.app.data.remote.dto.OtpConflictDto
import dev.pocketledger.app.data.remote.dto.OtpConflictSummaryDto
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
import dev.pocketledger.app.data.remote.dto.ShopDto
import dev.pocketledger.app.data.remote.dto.ValidateRequestDto
import dev.pocketledger.app.data.remote.dto.ValidateResponseDto
import dev.pocketledger.app.data.repo.AccountMirror
import dev.pocketledger.app.data.repo.LocalIdentity
import dev.pocketledger.app.data.sync.OutboxDrain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import java.io.IOException

/**
 * An in-memory [TokenStore] with the two halves kept separate, because that separation is the
 * whole of `docs/SPEC.md` §4.4's first four lines — and the reinstall case only exists because the
 * two can disagree.
 */
class FakeTokenStore(
    var localToken: String? = null,
    var blockStoreToken: String? = null,
    var pendingToken: String? = null,
) : TokenStore {
    var clearCount = 0
    var saveCount = 0
    var blockStoreWrites = 0

    override suspend fun resolve(): String? {
        local()?.let { return it }
        val backed = blockStoreToken ?: return null
        localToken = backed
        return backed
    }

    override fun local(): String? = localToken

    override suspend fun pendingOrCreate(): String = pendingToken ?: MINTED_TOKEN.also { pendingToken = it }

    override suspend fun promotePending(token: String): Boolean {
        if (pendingToken != token) return false
        pendingToken = null
        save(token)
        return true
    }

    override suspend fun save(token: String) {
        saveCount++
        localToken = token
        blockStoreToken = token
        pendingToken = null
        blockStoreWrites++
    }

    override suspend fun backupIfMissing(token: String) {
        if (blockStoreToken != null) return
        blockStoreToken = token
        blockStoreWrites++
    }

    override suspend fun clear() {
        clearCount++
        localToken = null
        blockStoreToken = null
        pendingToken = null
    }
}

class FakeDeviceInfo(
    private val fingerprint: DeviceFingerprint = testFingerprint(),
) : DeviceInfo {
    override fun fingerprint(): DeviceFingerprint = fingerprint
}

/** Each endpoint is a lambda so a test can hand back a 2xx, an envelope, or an [IOException]. */
class FakeLedgerApi : LedgerApi {
    var onConfig: (String) -> Response<ConfigDto> = { error("config was not expected") }
    var onEvents: suspend (EventsRequestDto) -> Response<Unit> = { error("events were not expected") }
    var onProbe: suspend () -> Response<ProbeResponseDto> = { error("probe was not expected") }
    var onCreate: suspend () -> Response<CreateResponseDto> = { error("create was not expected") }
    var onValidate: () -> Response<ValidateResponseDto> = { error("validate was not expected") }
    var onClaim: () -> Response<ClaimResponseDto> = { error("claim was not expected") }
    var onPush: (PushRequestDto) -> Response<PushResponseDto> = { error("push was not expected") }
    var onPull: (String, Long) -> Response<PullResponseDto> = { _, _ -> error("pull was not expected") }

    var probeCalls = 0
    var createCalls = 0
    var validateCalls = 0
    var claimCalls = 0
    var lastProbeBody: ProbeRequestDto? = null
    var lastCreateBody: CreateRequestDto? = null
    var lastValidateBody: ValidateRequestDto? = null
    var lastClaimBody: ClaimRequestDto? = null

    /** Every batch, in the order it was sent — which is what D5's ordering rule is asserted on. */
    val pushedBatches = mutableListOf<PushRequestDto>()
    val pulled = mutableListOf<Pair<String, Long>>()

    var onOtpSend: (OtpSendRequestDto) -> Response<OtpSendResponseDto> = { error("otp/send was not expected") }
    var onOtpVerify: (OtpVerifyRequestDto) -> Response<OtpVerifyResponseDto> = { error("otp/verify was not expected") }
    var onChangePhone: (PhoneChangeRequestDto) -> Response<PhoneChangeResponseDto> = {
        error("phone/change was not expected")
    }

    var sendCalls = 0
    var lastSendBody: OtpSendRequestDto? = null

    // Phase 8. §9's photo transport and §15's closure request, all five defaulted to "not expected"
    // so a test that reaches one it did not mean to fails loudly rather than on a null.
    var onUploadPhoto: (PhotoUploadRequestDto) -> Response<PhotoDto> = { error("photo upload was not expected") }
    var onDeletePhoto: (String) -> Response<Unit> = { error("photo delete was not expected") }
    var onPhotoManifest: () -> Response<PhotoManifestDto> = { error("photo manifest was not expected") }
    var onPhotoBytes: (String) -> Response<ResponseBody> = { error("photo bytes were not expected") }
    var onRequestClosure: (ClosureRequestDto) -> Response<Unit> = {
        error("closure request was not expected")
    }

    val uploadedPhotos = mutableListOf<PhotoUploadRequestDto>()
    val deletedPhotoIds = mutableListOf<String>()

    /** Every body, in order — what §15's reason and note assertions are made against. */
    val closureRequests = mutableListOf<ClosureRequestDto>()

    /** Both calls of a resolved collision, in order — the first has no `choice`, the second does. */
    val verifyBodies = mutableListOf<OtpVerifyRequestDto>()
    val changeBodies = mutableListOf<PhoneChangeRequestDto>()

    override suspend fun config(appVersion: String): Response<ConfigDto> = onConfig(appVersion)

    override suspend fun events(body: EventsRequestDto): Response<Unit> = onEvents(body)

    override suspend fun uploadPhoto(body: PhotoUploadRequestDto): Response<PhotoDto> {
        uploadedPhotos += body
        return onUploadPhoto(body)
    }

    override suspend fun deletePhoto(photoId: String): Response<Unit> {
        deletedPhotoIds += photoId
        return onDeletePhoto(photoId)
    }

    override suspend fun photoManifest(): Response<PhotoManifestDto> = onPhotoManifest()

    override suspend fun photoBytes(photoId: String): Response<ResponseBody> = onPhotoBytes(photoId)

    override suspend fun requestClosure(body: ClosureRequestDto): Response<Unit> {
        closureRequests += body
        return onRequestClosure(body)
    }

    override suspend fun probe(body: ProbeRequestDto): Response<ProbeResponseDto> {
        probeCalls++
        lastProbeBody = body
        return onProbe()
    }

    override suspend fun create(body: CreateRequestDto): Response<CreateResponseDto> {
        createCalls++
        lastCreateBody = body
        return onCreate()
    }

    override suspend fun validate(body: ValidateRequestDto): Response<ValidateResponseDto> {
        validateCalls++
        lastValidateBody = body
        return onValidate()
    }

    override suspend fun claim(body: ClaimRequestDto): Response<ClaimResponseDto> {
        claimCalls++
        lastClaimBody = body
        return onClaim()
    }

    override suspend fun push(body: PushRequestDto): Response<PushResponseDto> {
        pushedBatches += body
        return onPush(body)
    }

    override suspend fun pull(
        shopId: String,
        sinceVersion: Long,
        limit: Int,
    ): Response<PullResponseDto> {
        pulled += shopId to sinceVersion
        return onPull(shopId, sinceVersion)
    }

    override suspend fun otpSend(body: OtpSendRequestDto): Response<OtpSendResponseDto> {
        sendCalls++
        lastSendBody = body
        return onOtpSend(body)
    }

    override suspend fun otpVerify(body: OtpVerifyRequestDto): Response<OtpVerifyResponseDto> {
        verifyBodies += body
        return onOtpVerify(body)
    }

    override suspend fun changePhone(body: PhoneChangeRequestDto): Response<PhoneChangeResponseDto> {
        changeBodies += body
        return onChangePhone(body)
    }
}

fun testFingerprint(
    ssaid: String? = "a1b2c3d4e5f60718",
    buildFp: String? = "Xiaomi/redwood/redwood:15/AP3A/V1.0:user/release-keys",
) = DeviceFingerprint(
    ssaid = ssaid,
    buildFp = buildFp,
    model = "Redmi 13C",
    manufacturer = "Xiaomi",
    osVersion = "15+35",
    appVersion = "0.1.0+1",
    firstInstallAt = "2026-07-20T09:15:00Z",
)

/** §3.1's envelope, as the server actually emits it. */
fun errorEnvelope(
    status: Int,
    code: String,
    retryAfter: Int? = null,
): Response<Nothing> {
    val retry = retryAfter?.let { """, "retry_after": $it""" }.orEmpty()
    val body = """{"error": {"code": "$code", "message": "for logs only"$retry}}"""
    return Response.error(status, body.toResponseBody("application/json".toMediaType()))
}

@Suppress("UNCHECKED_CAST")
fun <T> envelope(
    status: Int,
    code: String,
    retryAfter: Int? = null,
): Response<T> = errorEnvelope(status, code, retryAfter) as Response<T>

fun validateOk(shopCount: Int = 1): Response<ValidateResponseDto> =
    Response.success(
        ValidateResponseDto(
            account = AccountDto(id = ACCOUNT_ID, referralCode = "K7M2QP"),
            shops = List(shopCount) { ShopDto(id = "shop-$it", name = "") },
        ),
    )

fun createOk(
    token: String = MINTED_TOKEN,
    accountId: String = ACCOUNT_ID,
    shopId: String = SHOP_ID,
): Response<CreateResponseDto> =
    Response.success(
        CreateResponseDto(
            accountId = accountId,
            deviceToken = token,
            referralCode = "K7M2QP",
            // §4.2 and the 2026-07-27 decision: empty, not a server-authored English literal.
            shop = CreateShopDto(id = shopId, name = ""),
        ),
    )

fun probeOk(response: ProbeResponseDto): Response<ProbeResponseDto> = Response.success(response)

fun networkFailure(): Nothing = throw IOException("connection refused")

const val ACCOUNT_ID = "8f14e45f-ceea-467a-9c3a-0f1e2d3c4b5a"
const val SHOP_ID = "1c4d2b3a-7e8f-4a5b-9c0d-1e2f3a4b5c6d"
const val STORED_TOKEN = "kQ8vJ3nR7pL2xW9zT4mC6bY1hF5dG0sA8eN3uV7qK2M"
const val MINTED_TOKEN = "zP4kR9tB2mX7wL5nQ8vJ3cY6hD1fG0sA5eN8uV2qK7M"

/**
 * Records what `docs/SPEC.md` §4.4 wrote to the local database, without bringing Room into the
 * decision-tree tests.
 *
 * Phase 3 gave the coordinator one new obligation — a successful cold start leaves the account and
 * its shops on disk so the *next* one can work offline — and these counters are how the tests
 * assert it happened on exactly the branches where it should, and on no others.
 */
open class FakeAccountMirror(
    // Not named for their accessors: a `var owningAccountId` would generate a
    // `setOwningAccountId(String)` that collides with the interface method after erasure.
    var storedOwningAccountId: String? = null,
    var storedLocalAccountId: String? = null,
    var queued: Int = 0,
) : AccountMirror {
    var cachedSessions = 0
    var cachedCreates = 0
    var lastShopCount: Int? = null
    var localShopId: String? = null

    override suspend fun ensureLocalIdentity(): LocalIdentity {
        val created = storedLocalAccountId == null
        val accountId = storedLocalAccountId ?: ACCOUNT_ID.also { storedLocalAccountId = it }
        val shopId = localShopId ?: SHOP_ID.also { localShopId = it }
        if (created || storedOwningAccountId == null) storedOwningAccountId = accountId
        return LocalIdentity(accountId, shopId)
    }

    /** Phase 5: the count is what the identity tests assert on — clearing is not idempotent to them. */
    var clearCount = 0

    override suspend fun cacheSession(
        account: AccountDto,
        shops: List<ShopDto>,
    ) {
        cachedSessions++
        lastShopCount = shops.size
    }

    override suspend fun linkCreated(response: CreateResponseDto) {
        cachedCreates++
    }

    override suspend fun owningAccountId(): String? = storedOwningAccountId

    override suspend fun setOwningAccountId(accountId: String) {
        storedOwningAccountId = accountId
    }

    override suspend fun localAccountId(): String? = storedLocalAccountId

    override suspend fun queuedOpCount(): Int = queued

    override suspend fun clearForNewIdentity() {
        clearCount++
        queued = 0
        storedLocalAccountId = null
        localShopId = null
    }

    /** §15.2. Recorded separately from the identity clear — the two are different decisions. */
    var clearedAfterDeletion = false

    override suspend fun clearAfterAccountDeletion() {
        clearedAfterDeletion = true
        clearForNewIdentity()
        storedOwningAccountId = null
    }
}

/** [OutboxDrain] as a switch: did the caller wait for the queue, and did the queue empty? */
class FakeOutboxDrain(
    var drains: Boolean = true,
) : OutboxDrain {
    var drainCalls = 0

    override suspend fun drainNow(): Boolean {
        drainCalls++
        return drains
    }
}

fun claimOk(
    token: String = CLAIMED_TOKEN,
    accountId: String = ACCOUNT_ID,
): Response<ClaimResponseDto> = Response.success(ClaimResponseDto(deviceToken = token, accountId = accountId))

const val CLAIMED_TOKEN = "wR2tY7uI9oP4aS6dF8gH0jK3lZ5xC1vB7nM4qW9eR2T"
const val OTHER_ACCOUNT_ID = "3b2a1c9d-8e7f-4a6b-9c5d-2e1f0a3b4c5d"

// --- phase 6, `docs/SPEC.md` §5 ---------------------------------------------------------------

const val CHALLENGE_ID = "5d4c3b2a-1e0f-4a9b-8c7d-6e5f4a3b2c1d"
const val PHONE_E164 = "+919876543210"
const val OTP_TOKEN = "mB6nJ2kQ8wE4rT7yU1iO5pA9sD3fG0hL4zX8cV2bN6M"

fun sendOk(
    challengeId: String = CHALLENGE_ID,
    expiresAt: String = "2099-01-01T00:00:00Z",
    resendAfter: Int = 30,
): Response<OtpSendResponseDto> =
    Response.success(
        OtpSendResponseDto(challengeId = challengeId, expiresAt = expiresAt, resendAfter = resendAfter),
    )

fun verifyOk(
    mode: String,
    token: String? = OTP_TOKEN,
    accountId: String? = ACCOUNT_ID,
    conflict: OtpConflictDto? = null,
): Response<OtpVerifyResponseDto> =
    Response.success(
        OtpVerifyResponseDto(mode = mode, deviceToken = token, accountId = accountId, conflict = conflict),
    )

/** §5's two summaries, which the client parses and does not yet render. */
fun conflictOf(
    existingCustomers: Int = 23,
    localCustomers: Int = 2,
): OtpConflictDto =
    OtpConflictDto(
        existingSummary =
            OtpConflictSummaryDto(
                shopName = "Sharma Kirana Store",
                customerCount = existingCustomers,
                totalOutstandingPaise = 1_240_000,
                lastUsedDate = "2026-07-12",
            ),
        localSummary =
            OtpConflictSummaryDto(
                shopName = "",
                customerCount = localCustomers,
                totalOutstandingPaise = 80_000,
                lastUsedDate = "2026-07-28",
            ),
    )

fun changeOk(phone: String = PHONE_E164): Response<PhoneChangeResponseDto> =
    Response.success(
        PhoneChangeResponseDto(
            account =
                AccountDto(id = ACCOUNT_ID, referralCode = "K7M2QP", phoneE164 = phone),
        ),
    )
