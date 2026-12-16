package dev.pocketledger.app.data.identity

import dev.pocketledger.app.data.remote.ApiCaller
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * What an OTP session does to the rows already on this device — `docs/SPEC.md` §4.4, and the
 * 2026-07-27 mirror-clearing entry reached through phase 6's door.
 *
 * This is the half of phase 6 that can destroy something. A restore moves the handset onto a
 * different account, and everything the mirror holds belongs to the account it is leaving.
 */
class OtpIdentityTest {
    private val api = FakeLedgerApi()
    private lateinit var tokenStore: FakeTokenStore
    private lateinit var mirror: FakeAccountMirror
    private lateinit var drain: FakeOutboxDrain

    private fun coordinator(
        local: String? = null,
        owning: String? = null,
        localAccount: String? = null,
        queued: Int = 0,
        drains: Boolean = true,
    ): BootstrapCoordinator {
        tokenStore = FakeTokenStore(localToken = local, blockStoreToken = local)
        mirror = FakeAccountMirror(storedOwningAccountId = owning, storedLocalAccountId = localAccount, queued = queued)
        drain = FakeOutboxDrain(drains = drains)
        return BootstrapCoordinator(
            tokenStore,
            FakeDeviceInfo(),
            api,
            ApiCaller(Json { ignoreUnknownKeys = true }),
            mirror,
            drain,
            NoPendingIdentityLinker,
        )
    }

    @Nested
    @DisplayName("adopting the session an otp/verify issued")
    inner class Adopt {
        /**
         * §18 phase 6's gate, at the point where it touches the device: a handset with no khata of
         * its own signs in and comes up NORMAL on the account the number belongs to.
         */
        @Test
        fun `a restore onto a fresh device stores the token and re-runs the tree`() =
            runTest {
                val subject = coordinator()
                api.onValidate = { validateOk() }

                val outcome = subject.adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertTrue(outcome is IdentityChange.Applied, "got $outcome")
                assertTrue((outcome as IdentityChange.Applied).state is BootstrapState.Normal)
                assertEquals(OTP_TOKEN, tokenStore.local())
                assertEquals(OTP_TOKEN, tokenStore.blockStoreToken, "a rotated token belongs off-device too")
                assertEquals(ACCOUNT_ID, mirror.storedOwningAccountId)
            }

        /** Account A's customers must never render inside account B's khata. */
        @Test
        fun `restoring onto a different account clears the mirror first`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, owning = OTHER_ACCOUNT_ID, localAccount = OTHER_ACCOUNT_ID)
                api.onValidate = { validateOk() }

                subject.adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertEquals(1, mirror.clearCount)
                assertEquals(ACCOUNT_ID, mirror.storedOwningAccountId)
            }

        /**
         * §5's `attached` returns the account the device was already on, so there is nothing to
         * clear. Wiping a merchant's ledger because he secured it would be an absurd punishment for
         * doing the thing the nudge asked him to do.
         */
        @Test
        fun `attaching a number to the account this device already holds clears nothing`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, owning = ACCOUNT_ID, localAccount = ACCOUNT_ID)
                api.onValidate = { validateOk() }

                subject.adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertEquals(0, mirror.clearCount)
                // The rotation still has to be stored: the old token is dead either way.
                assertEquals(OTP_TOKEN, tokenStore.local())
            }

        @Test
        fun `the queue is drained before a different account's mirror goes`() =
            runTest {
                val subject =
                    coordinator(local = STORED_TOKEN, owning = OTHER_ACCOUNT_ID, localAccount = OTHER_ACCOUNT_ID, queued = 4)
                api.onValidate = { validateOk() }

                subject.adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertEquals(1, drain.drainCalls, "unsent rows go to the server before the mirror goes")
                assertEquals(1, mirror.clearCount)
            }

        @Test
        fun `an attach never waits on the queue, because nothing is being cleared`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, owning = ACCOUNT_ID, localAccount = ACCOUNT_ID, queued = 4)
                api.onValidate = { validateOk() }

                subject.adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertEquals(0, drain.drainCalls)
            }

        /**
         * §4.4's NO_TOKEN path with rows still queued: there is no credential for the old account
         * and no way to get one, so those writes exist nowhere but this phone. Clearing destroys
         * them permanently, and the copy that would let a merchant decide does not exist.
         */
        @Test
        fun `a restore with unsent rows and no token to send them refuses`() =
            runTest {
                val subject = coordinator(owning = OTHER_ACCOUNT_ID, localAccount = OTHER_ACCOUNT_ID, queued = 3)

                val outcome = subject.adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertEquals(IdentityChange.WouldDestroyUnsentRows, outcome)
                assertEquals(0, mirror.clearCount, "nothing was destroyed")
                assertNull(tokenStore.local(), "and no token was taken up over rows that are still there")
            }

        @Test
        fun `a restore refuses when the queue will not drain`() =
            runTest {
                val subject =
                    coordinator(
                        local = STORED_TOKEN,
                        owning = OTHER_ACCOUNT_ID,
                        localAccount = OTHER_ACCOUNT_ID,
                        queued = 3,
                        drains = false,
                    )

                val outcome = subject.adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertEquals(IdentityChange.WouldDestroyUnsentRows, outcome)
                assertEquals(0, mirror.clearCount)
                assertEquals(STORED_TOKEN, tokenStore.local(), "the old token is still the one that works")
            }

        /**
         * The ordering is the point. Interrupted the other way round the device holds account B's
         * token over account A's rows — the exact state the mirror clear exists to prevent.
         */
        @Test
        fun `the mirror is cleared before the token is saved`() =
            runTest {
                val store = FakeTokenStore(localToken = STORED_TOKEN, blockStoreToken = STORED_TOKEN)
                var tokenWhenCleared: String? = "not recorded"
                val recordingMirror =
                    object : FakeAccountMirror(
                        storedOwningAccountId = OTHER_ACCOUNT_ID,
                        storedLocalAccountId = OTHER_ACCOUNT_ID,
                    ) {
                        override suspend fun clearForNewIdentity() {
                            tokenWhenCleared = store.local()
                            super.clearForNewIdentity()
                        }
                    }
                api.onValidate = { validateOk() }

                BootstrapCoordinator(
                    store,
                    FakeDeviceInfo(),
                    api,
                    ApiCaller(Json { ignoreUnknownKeys = true }),
                    recordingMirror,
                    FakeOutboxDrain(),
                    NoPendingIdentityLinker,
                ).adoptOtpSession(ACCOUNT_ID, OTP_TOKEN)

                assertEquals(STORED_TOKEN, tokenWhenCleared, "the new token must not be in place yet")
                assertEquals(1, recordingMirror.clearCount)
                assertEquals(OTP_TOKEN, store.local(), "and it is in place by the time it returns")
            }
    }
}
