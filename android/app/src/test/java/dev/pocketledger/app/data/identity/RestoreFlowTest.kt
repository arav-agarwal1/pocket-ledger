package dev.pocketledger.app.data.identity

import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.ProbeMaskedDto
import dev.pocketledger.app.data.remote.dto.ProbeResponseDto
import dev.pocketledger.app.data.remote.dto.ValidateResponseDto
import dev.pocketledger.app.platform.attribution.NoAttributionGateway
import dev.pocketledger.app.platform.integrity.NoIntegrityGateway
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import retrofit2.Response

/**
 * Phase 5's half of `docs/SPEC.md` §4.4: the two terminal choices at the restore prompt, the
 * ACTIVE_ELSEWHERE reclaim, §4.5's flap cap, and the identity change that clears the local mirror.
 *
 * These are the branches where a wrong answer is unrecoverable rather than annoying — one of them
 * deletes a merchant's rows, and one of them decides whether a stranger holding a handset gets
 * someone else's khata.
 */
class RestoreFlowTest {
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
        val calls = ApiCaller(Json { ignoreUnknownKeys = true })
        val pendingIdentity =
            LocalIdentityLinker(
                tokenStore,
                FakeDeviceInfo(),
                api,
                calls,
                mirror,
                NoAttributionGateway,
                NoIntegrityGateway,
            )
        return BootstrapCoordinator(
            tokenStore,
            FakeDeviceInfo(),
            api,
            calls,
            mirror,
            drain,
            pendingIdentity,
        )
    }

    @Nested
    @DisplayName("claim — §4.4's \"Open this khata\" and \"Bring it to this phone\"")
    inner class Claim {
        @Test
        fun `a claim saves the rotated token and re-runs the tree to NORMAL`() =
            runTest {
                val subject = coordinator()
                api.onClaim = { claimOk() }
                api.onValidate = { validateOk() }

                val state = subject.claimThisKhata()

                assertTrue(state is BootstrapState.Normal, "expected NORMAL, got $state")
                assertEquals(CLAIMED_TOKEN, tokenStore.local())
                assertEquals(CLAIMED_TOKEN, tokenStore.blockStoreToken, "a rotated token belongs off-device too")
            }

        @Test
        fun `the claim body carries the fingerprint under device`() =
            runTest {
                val subject = coordinator()
                api.onClaim = { claimOk() }
                api.onValidate = { validateOk() }

                subject.claimThisKhata()

                // §3.4 nests it, unlike probe and create, which take the fields flat.
                assertEquals("a1b2c3d4e5f60718", api.lastClaimBody?.device?.ssaid)
            }

        /**
         * §4.5's cap, and §3.1's mapping of `rotation_flap` to `restore_too_many_*`. The token in
         * hand is untouched: nothing rotated, so there is nothing to store and nothing to clear.
         */
        @Test
        fun `429 rotation_flap - TOO_MANY_SWITCHES, and the token is left alone`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onClaim = { envelope(429, "rotation_flap", retryAfter = 600) }

                val state = subject.claimThisKhata()

                assertEquals(BootstrapState.TooManySwitches, state)
                assertEquals(STORED_TOKEN, tokenStore.local())
                assertEquals(0, tokenStore.clearCount)
            }

        /**
         * **I8.** The server refuses an SSAID-only claim on an account with a verified phone, and
         * the app's answer is to run the tree again — which probes, sees `requires_otp`, and lands
         * on the screen §4.4 sends those accounts to.
         */
        @Test
        fun `401 on an account with a phone - back through probe to SIGN_IN_TO_RESTORE`() =
            runTest {
                val subject = coordinator()
                api.onClaim = { envelope(401, "token_invalid") }
                api.onProbe = {
                    probeOk(
                        ProbeResponseDto(
                            matchFound = true,
                            confidence = "strong",
                            requiresOtp = true,
                            phoneMasked = "4821",
                            masked = ProbeMaskedDto(customerCount = 23, shopNameMasked = "Sharma •••"),
                        ),
                    )
                }

                val state = subject.claimThisKhata()

                assertEquals(BootstrapState.SignInToRestore("4821"), state)
                assertEquals(0, api.createCalls, "a refused claim must never mint a second account")
            }

        @Test
        fun `no network - OFFLINE, and nothing is claimed`() =
            runTest {
                val subject = coordinator()
                api.onClaim = { networkFailure() }

                val state = subject.claimThisKhata()

                assertEquals(BootstrapState.Offline(OfflineReason.NO_NETWORK), state)
                assertNull(tokenStore.local())
            }
    }

    @Nested
    @DisplayName("identity change — whose rows are on this device")
    inner class Identity {
        /** The reclaim path: same account, same khata, and clearing it would be a self-inflicted outage. */
        @Test
        fun `claiming the same account never clears the mirror`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, owning = ACCOUNT_ID, localAccount = ACCOUNT_ID)
                api.onClaim = { claimOk(accountId = ACCOUNT_ID) }
                api.onValidate = { validateOk() }

                subject.claimThisKhata()

                assertEquals(0, mirror.clearCount, "the reclaim returns the same account id")
            }

        /** A different account: account A's ledger must not render inside account B's khata. */
        @Test
        fun `claiming a different account clears the mirror first`() =
            runTest {
                val subject = coordinator(owning = OTHER_ACCOUNT_ID, localAccount = OTHER_ACCOUNT_ID)
                api.onClaim = { claimOk(accountId = ACCOUNT_ID) }
                api.onValidate = { validateOk() }

                subject.claimThisKhata()

                assertEquals(1, mirror.clearCount)
                assertEquals(ACCOUNT_ID, mirror.storedOwningAccountId)
            }

        @Test
        fun `a device with no stored identity is adopted, never cleared`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = { validateOk() }

                subject.coldStart()

                assertEquals(0, mirror.clearCount)
                assertEquals(ACCOUNT_ID, mirror.storedOwningAccountId, "validate backfills the key")
            }

        /**
         * The phase-4 upgrade path. A device built before `owning_account_id` existed has a full
         * mirror and no key; reading only the key would call it unattributed and merge two ledgers.
         */
        @Test
        fun `an unkeyed mirror falls back to the local account row`() =
            runTest {
                val subject = coordinator(owning = null, localAccount = OTHER_ACCOUNT_ID)
                api.onClaim = { claimOk(accountId = ACCOUNT_ID) }
                api.onValidate = { validateOk() }

                subject.claimThisKhata()

                assertEquals(1, mirror.clearCount, "the account row is the identity when the key is absent")
            }

        @Test
        fun `linking the existing local identity never clears it`() =
            runTest {
                val subject = coordinator(owning = OTHER_ACCOUNT_ID, localAccount = OTHER_ACCOUNT_ID)
                api.onCreate = { createOk(accountId = OTHER_ACCOUNT_ID) }

                val result = subject.startFresh()

                assertTrue(result is IdentityChange.Applied)
                assertEquals(0, mirror.clearCount)
            }
    }

    @Nested
    @DisplayName("start fresh — the one branch that can destroy a write")
    inner class StartFresh {
        @Test
        fun `nothing queued - mints straight away`() =
            runTest {
                val subject = coordinator(owning = OTHER_ACCOUNT_ID, queued = 0)
                api.onCreate = { createOk() }

                val result = subject.startFresh()

                assertTrue(result is IdentityChange.Applied)
                assertEquals(0, drain.drainCalls, "an empty queue needs no drain")
                assertEquals(1, api.createCalls)
            }

        /**
         * A token for the old account still exists, so the ops can still reach the server. They are
         * sent **before** anything is cleared — the clear is what makes them unrecoverable.
         */
        @Test
        fun `queued ops and a live token - drains first, then mints`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, owning = OTHER_ACCOUNT_ID, queued = 3)
                api.onCreate = { createOk() }

                val result = subject.startFresh()

                assertTrue(result is IdentityChange.Applied)
                assertEquals(1, drain.drainCalls)
                assertEquals(1, api.createCalls)
            }

        /**
         * **The refusal.** §4.4's NO_TOKEN path has no credential for the old account and cannot get
         * one, so these rows can never be sent by anybody. Clearing would destroy the only copy of
         * something the merchant typed, and there is no `strings.xml` key to ask him with.
         */
        @Test
        fun `queued ops and no token - refuses, mints nothing, clears nothing`() =
            runTest {
                val subject = coordinator(local = null, owning = OTHER_ACCOUNT_ID, queued = 2)

                val result = subject.startFresh()

                assertEquals(IdentityChange.WouldDestroyUnsentRows, result)
                assertEquals(0, api.createCalls)
                assertEquals(0, mirror.clearCount)
                assertEquals(0, drain.drainCalls, "there is no credential to drain with")
            }

        @Test
        fun `a queue that will not drain also refuses`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, owning = OTHER_ACCOUNT_ID, queued = 1, drains = false)

                val result = subject.startFresh()

                assertEquals(IdentityChange.WouldDestroyUnsentRows, result)
                assertEquals(0, api.createCalls)
                assertEquals(0, mirror.clearCount)
            }

        /** A first-ever launch has no identity to lose, so the queue check cannot block it. */
        @Test
        fun `a device with no identity mints even with a queue`() =
            runTest {
                val subject = coordinator(owning = null, localAccount = null, queued = 4)
                api.onCreate = { createOk() }

                assertTrue(subject.startFresh() is IdentityChange.Applied)
            }
    }

    @Nested
    @DisplayName("§4.5's third rotation trigger — a cloud-restored token on a second handset")
    inner class ValidateRotation {
        @Test
        fun `validate sends the fingerprint`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = { validateOk() }

                subject.coldStart()

                assertEquals("a1b2c3d4e5f60718", api.lastValidateBody?.device?.ssaid)
            }

        /**
         * The Block Store cloud-restore case: this handset presented a token issued to another one,
         * and the server handed back a fresh token that belongs to *this* device.
         */
        @Test
        fun `a rotated token from validate is stored in both stores`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = {
                    Response.success(
                        ValidateResponseDto(
                            account = validateOk().body()!!.account,
                            shops = emptyList(),
                            deviceToken = CLAIMED_TOKEN,
                        ),
                    )
                }

                val state = subject.coldStart()

                assertTrue(state is BootstrapState.Normal)
                assertEquals(CLAIMED_TOKEN, tokenStore.local())
                assertEquals(CLAIMED_TOKEN, tokenStore.blockStoreToken)
            }

        @Test
        fun `no rotation leaves the token exactly as it was`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = { validateOk() }

                subject.coldStart()

                assertEquals(STORED_TOKEN, tokenStore.local())
                assertEquals(0, tokenStore.saveCount, "an unrotated cold start writes no token")
            }

        /** Both ends of a ping-pong land on the same screen, which is how the loop ends. */
        @Test
        fun `429 rotation_flap at validate - TOO_MANY_SWITCHES, token kept`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = { envelope(429, "rotation_flap", retryAfter = 600) }

                val state = subject.coldStart()

                assertEquals(BootstrapState.TooManySwitches, state)
                assertEquals(STORED_TOKEN, tokenStore.local(), "the cap refuses a rotation, not a session")
                assertEquals(0, tokenStore.clearCount)
            }

        @Test
        fun `the mirror is never cleared by a rotation`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, owning = ACCOUNT_ID, localAccount = ACCOUNT_ID)
                api.onValidate = {
                    Response.success(
                        ValidateResponseDto(
                            account = validateOk().body()!!.account,
                            deviceToken = CLAIMED_TOKEN,
                        ),
                    )
                }

                subject.coldStart()

                // Same account, new token. Nothing about whose khata this is has changed.
                assertEquals(0, mirror.clearCount)
                assertNotNull(mirror.storedOwningAccountId)
            }
    }
}
