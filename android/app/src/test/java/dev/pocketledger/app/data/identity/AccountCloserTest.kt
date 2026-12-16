package dev.pocketledger.app.data.identity

import dev.pocketledger.app.data.remote.ApiCaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response

/**
 * §15 on the device.
 *
 * The order is the whole safety of this: **the server call first, nothing local touched until it
 * succeeds.** Clearing first and failing to reach the server would leave a merchant with an empty
 * handset and a live khata he can no longer get to unless he happened to have verified a number.
 *
 * The local clear is a *mirror* clear (invariant 12) and not a deletion of anything: every row it
 * drops is still on the server, still there when a person reviews the request, and still there
 * afterwards. Invariant 3 is not engaged by any line in this file.
 */
@DisplayName("§15 closing a khata")
class AccountCloserTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    private val api = FakeLedgerApi()
    private val tokenStore = FakeTokenStore(localToken = "token")
    private val mirror = FakeAccountMirror()

    private fun closer() =
        AccountCloser(
            api = api,
            calls = ApiCaller(json),
            tokenStore = tokenStore,
            mirror = mirror,
            io = Dispatchers.Unconfined,
        )

    private suspend fun request(
        reason: ClosureReason = ClosureReason.NOT_USING,
        note: String? = null,
    ) = closer().requestClosure(reason, note)

    @Test
    @DisplayName("a 204 clears the mirror, the photo files and both token stores")
    fun successClearsEverything() =
        runTest {
            api.onRequestClosure = { Response.success(204, Unit) }

            assertEquals(ClosureOutcome.SENT, request())

            assertEquals(1, api.closureRequests.size)
            assertTrue(mirror.clearedAfterDeletion)
            // §15.3: *"the app clears local storage and Block Store"* — both, or the next cold start
            // recovers a token for an account that will only ever answer `account_deleted`.
            assertNull(tokenStore.local())
            assertTrue(tokenStore.clearCount > 0)
        }

    @Test
    @DisplayName("the chosen reason travels as its wire code, never as a label")
    fun theReasonCodeIsWhatGoesOnTheWire() =
        runTest {
            api.onRequestClosure = { Response.success(204, Unit) }

            request(reason = ClosureReason.BUSINESS_CLOSED)

            assertEquals("business_closed", api.closureRequests.single().reasonCode)
        }

    @Test
    @DisplayName("every reason the form offers has a code the server accepts")
    fun everyReasonHasAServerCode() {
        assertEquals(
            listOf(
                "not_using",
                "using_another_app",
                "business_closed",
                "privacy_concern",
                "other",
            ),
            ClosureReason.entries.map { it.code },
        )
    }

    @Test
    @DisplayName("a note is trimmed, and a blank one is sent as no note at all")
    fun theNoteIsTrimmed() =
        runTest {
            api.onRequestClosure = { Response.success(204, Unit) }

            request(note = "  dukaan band ho gayi  ")
            assertEquals("dukaan band ho gayi", api.closureRequests.last().reasonNote)

            request(note = "   ")
            assertNull(api.closureRequests.last().reasonNote)

            request(note = null)
            assertNull(api.closureRequests.last().reasonNote)
        }

    @Test
    @DisplayName("no network clears nothing at all — the khata is exactly where it was")
    fun offlineClearsNothing() =
        runTest {
            api.onRequestClosure = { throw java.io.IOException("down") }

            assertEquals(ClosureOutcome.NO_NETWORK, request())

            assertFalse(mirror.clearedAfterDeletion)
            assertEquals("token", tokenStore.local())
        }

    @Test
    @DisplayName("a 500 clears nothing either")
    fun serverErrorClearsNothing() =
        runTest {
            api.onRequestClosure = { envelope(500, "server_error") }

            assertEquals(ClosureOutcome.FAILED, request())

            assertFalse(mirror.clearedAfterDeletion)
            assertEquals("token", tokenStore.local())
        }

    @Test
    @DisplayName("a 400 clears nothing — a rejected request is not a closed khata")
    fun validationFailureClearsNothing() =
        runTest {
            api.onRequestClosure = { envelope(400, "validation_failed") }

            assertEquals(ClosureOutcome.FAILED, request())

            assertFalse(mirror.clearedAfterDeletion)
            assertEquals("token", tokenStore.local())
        }

    @Test
    @DisplayName("a khata already closed finishes the job rather than stranding the device")
    fun alreadyClosedStillClears() =
        runTest {
            // A second tap, or a request made from the merchant's other handset. Refusing to clear
            // here would leave this device holding a mirror and a token that can do nothing with it.
            api.onRequestClosure = { envelope(401, "account_deleted") }

            assertEquals(ClosureOutcome.SENT, request())

            assertTrue(mirror.clearedAfterDeletion)
            assertNull(tokenStore.local())
        }

    @Test
    @DisplayName("a revoked token is the same case")
    fun revokedTokenAlsoClears() =
        runTest {
            api.onRequestClosure = { envelope(401, "token_revoked") }

            assertEquals(ClosureOutcome.SENT, request())

            assertTrue(mirror.clearedAfterDeletion)
        }
}
