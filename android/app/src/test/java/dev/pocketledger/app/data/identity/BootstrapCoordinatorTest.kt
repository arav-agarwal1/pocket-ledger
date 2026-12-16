package dev.pocketledger.app.data.identity

import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.dto.ProbeMaskedDto
import dev.pocketledger.app.data.remote.dto.ProbeResponseDto
import dev.pocketledger.app.platform.attribution.NoAttributionGateway
import dev.pocketledger.app.platform.integrity.IntegrityGateway
import dev.pocketledger.app.platform.integrity.NoIntegrityGateway
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * One test per branch of `docs/SPEC.md` §4.4 — §19's first line of testing focus.
 *
 * The tree is the part of the app where a mistake is unrecoverable rather than annoying: three of
 * its branches wipe the merchant's only copy of his device token, and one of them mints a second
 * account for a merchant who already had one.
 */
class BootstrapCoordinatorTest {
    private val api = FakeLedgerApi()
    private lateinit var tokenStore: FakeTokenStore
    private lateinit var accountMirror: FakeAccountMirror
    private lateinit var drain: FakeOutboxDrain

    private fun coordinator(
        local: String? = null,
        blockStore: String? = null,
        deviceInfo: DeviceInfo = FakeDeviceInfo(),
        mirror: FakeAccountMirror = FakeAccountMirror(),
        outboxDrain: FakeOutboxDrain = FakeOutboxDrain(),
        integrity: IntegrityGateway = NoIntegrityGateway,
        refreshPolicy: DeviceRefreshPolicy = AlwaysDueDeviceRefreshPolicy,
    ): BootstrapCoordinator {
        tokenStore = FakeTokenStore(localToken = local, blockStoreToken = blockStore)
        accountMirror = mirror
        drain = outboxDrain
        val calls = ApiCaller(Json { ignoreUnknownKeys = true })
        val pendingIdentity =
            LocalIdentityLinker(
                tokenStore = tokenStore,
                deviceInfo = deviceInfo,
                api = api,
                calls = calls,
                accountMirror = accountMirror,
                attribution = NoAttributionGateway,
                integrity = integrity,
            )
        return BootstrapCoordinator(
            tokenStore,
            deviceInfo,
            api,
            calls,
            accountMirror,
            drain,
            pendingIdentity,
            integrity = integrity,
            refreshPolicy = refreshPolicy,
        )
    }

    @Nested
    @DisplayName("a token is present")
    inner class WithToken {
        @Test
        fun `encrypted prefs hold the token and validate returns 200 - NORMAL`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = { validateOk(shopCount = 2) }

                val state = subject.coldStart()

                assertEquals(BootstrapState.Normal(ACCOUNT_ID, shopCount = 2), state)
                assertEquals(0, api.probeCalls, "a live token must never reach probe")
                assertEquals(0, api.createCalls, "a live token must never mint a second account")
            }

        /**
         * **Phase 2's completion test: "reinstall on the same device silently restores."**
         *
         * An uninstall takes `EncryptedSharedPreferences` with it and leaves Block Store alone, so
         * this is exactly the state a reinstalled app wakes up in. Silent is the operative word —
         * no prompt, no OTP, no probe.
         */
        @Test
        fun `prefs are empty but Block Store holds the token - written back, then NORMAL`() =
            runTest {
                val subject = coordinator(local = null, blockStore = STORED_TOKEN)
                api.onValidate = { validateOk() }

                val state = subject.coldStart()

                assertTrue(state is BootstrapState.Normal, "expected NORMAL, got $state")
                assertEquals(STORED_TOKEN, tokenStore.local(), "§4.4 writes the token back to prefs")
                assertEquals(0, api.probeCalls, "a recovered token must not trigger a restore prompt")
                assertEquals(0, api.createCalls, "a reinstall must never mint a second account")
            }

        @Test
        fun `validate returns 200 and Block Store is empty - putIfMissing backs it up`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, blockStore = null)
                api.onValidate = { validateOk() }

                subject.coldStart()

                assertEquals(STORED_TOKEN, tokenStore.blockStoreToken)
                assertEquals(1, tokenStore.blockStoreWrites)
            }

        @Test
        fun `validate returns 200 and Block Store already holds it - not rewritten`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, blockStore = STORED_TOKEN)
                api.onValidate = { validateOk() }

                subject.coldStart()

                assertEquals(0, tokenStore.blockStoreWrites, "putIfMissing must not write over a present copy")
            }

        @Test
        fun `a validate inside the rolling window does not move the daily refresh baseline`() =
            runTest {
                var integrityCalls = 0
                var marks = 0
                val policy =
                    object : DeviceRefreshPolicy {
                        override fun due(nowMillis: Long) = false

                        override fun markSucceeded(nowMillis: Long) {
                            marks++
                        }
                    }
                val integrity =
                    object : IntegrityGateway {
                        override suspend fun token(
                            purpose: String,
                            fingerprint: DeviceFingerprint,
                        ): String? {
                            integrityCalls++
                            return "token"
                        }
                    }
                val subject =
                    coordinator(
                        local = STORED_TOKEN,
                        integrity = integrity,
                        refreshPolicy = policy,
                    )
                api.onValidate = { validateOk() }

                subject.coldStart()

                assertEquals(0, integrityCalls)
                assertEquals(0, marks)
            }

        @Test
        fun `401 token_rotated - ACTIVE_ELSEWHERE, and the token is kept`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, blockStore = STORED_TOKEN)
                api.onValidate = { envelope(401, "token_rotated") }

                val state = subject.coldStart()

                assertEquals(BootstrapState.ActiveElsewhere, state)
                // The khata is open elsewhere, not gone. Wiping here would cost the merchant the
                // reclaim path that phase 5 builds on `session/claim`.
                assertEquals(0, tokenStore.clearCount, "token_rotated must not clear the stores")
                assertEquals(STORED_TOKEN, tokenStore.local())
            }

        @Test
        fun `401 token_revoked - stores cleared, falls through to NO_TOKEN`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, blockStore = STORED_TOKEN)
                api.onValidate = { envelope(401, "token_revoked") }
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { createOk() }

                val state = subject.coldStart()

                assertEquals(1, tokenStore.clearCount)
                assertEquals(1, api.probeCalls, "§4.4 goes to NO_TOKEN, which starts at probe")
                assertTrue(state is BootstrapState.Onboarding, "expected ONBOARDING, got $state")
            }

        @Test
        fun `401 account_deleted - stores cleared, falls through to NO_TOKEN`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, blockStore = STORED_TOKEN)
                api.onValidate = { envelope(401, "account_deleted") }
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { createOk() }

                subject.coldStart()

                assertEquals(1, tokenStore.clearCount)
                assertEquals(1, api.probeCalls)
                // §15 step 2 clears Block Store as well as prefs. What is there afterwards is the
                // token the new account minted, never the deleted account's.
                assertEquals(MINTED_TOKEN, tokenStore.blockStoreToken)
            }

        /**
         * The clear on its own, with nothing minted after it. §15 step 2 requires both stores to
         * go: a token left in Block Store would be recovered by the next cold start and
         * re-presented to a server that has already deactivated it, forever.
         */
        @Test
        fun `a cleared token is gone from both stores`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, blockStore = STORED_TOKEN)
                api.onValidate = { envelope(401, "account_deleted") }
                api.onProbe = { networkFailure() }

                val state = subject.coldStart()

                assertNull(tokenStore.local())
                assertNull(tokenStore.blockStoreToken)
                assertEquals(
                    BootstrapState.LocalPending(ACCOUNT_ID, SHOP_ID, OfflineReason.NO_NETWORK),
                    state,
                )
            }

        /** Not in §4.4's list, but §3.1's table gives it the same behaviour as `token_revoked`. */
        @Test
        fun `401 token_invalid - stores cleared, falls through to NO_TOKEN`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = { envelope(401, "token_invalid") }
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { createOk() }

                subject.coldStart()

                assertEquals(1, tokenStore.clearCount)
                assertEquals(1, api.createCalls)
            }

        @Test
        fun `network error - OFFLINE, and nothing is cleared`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN, blockStore = STORED_TOKEN)
                api.onValidate = { networkFailure() }

                val state = subject.coldStart()

                assertEquals(BootstrapState.Offline(OfflineReason.NO_NETWORK), state)
                // Invariant 1: the app never blocks on network, and a dead connection is not
                // evidence that a token died.
                assertEquals(0, tokenStore.clearCount)
                assertEquals(STORED_TOKEN, tokenStore.local())
            }

        /**
         * §4.4 has no 5xx branch; §3.1 sends `server_error` to a backoff. Both end in a retry, and
         * neither may wipe a token — a bad deploy would otherwise log out every merchant at once.
         */
        @Test
        fun `500 server_error - OFFLINE for a server reason, and nothing is cleared`() =
            runTest {
                val subject = coordinator(local = STORED_TOKEN)
                api.onValidate = { envelope(500, "server_error") }

                val state = subject.coldStart()

                assertEquals(BootstrapState.Offline(OfflineReason.SERVER), state)
                assertEquals(0, tokenStore.clearCount)
            }
    }

    @Nested
    @DisplayName("no token anywhere")
    inner class NoToken {
        @Test
        fun `probe finds no match - create mints an account and stores the token in both places`() =
            runTest {
                val subject = coordinator()
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { createOk() }

                val state = subject.coldStart()

                assertEquals(BootstrapState.Onboarding(ACCOUNT_ID, SHOP_ID), state)
                assertEquals(MINTED_TOKEN, tokenStore.local())
                assertEquals(MINTED_TOKEN, tokenStore.blockStoreToken, "I4: the off-device copy is the point")
                assertNull(tokenStore.pendingToken)
                assertEquals(ACCOUNT_ID, api.lastCreateBody?.accountId)
                assertEquals(SHOP_ID, api.lastCreateBody?.shopId)
                assertEquals(MINTED_TOKEN, api.lastCreateBody?.deviceToken)
                assertEquals(0, api.validateCalls, "a token that was just minted needs no validation")
            }

        @Test
        fun `probe matches and the account has a verified phone - SIGN_IN_TO_RESTORE`() =
            runTest {
                val subject = coordinator()
                api.onProbe = {
                    probeOk(
                        ProbeResponseDto(
                            matchFound = true,
                            confidence = "strong",
                            requiresOtp = true,
                            phoneMasked = "4821",
                            masked = ProbeMaskedDto(customerCount = 12, shopNameMasked = "Sharma •••"),
                        ),
                    )
                }

                val state = subject.coldStart()

                // I8: once an account has value, a device identifier alone must not unlock it —
                // and `strong` confidence does not change that.
                assertEquals(BootstrapState.SignInToRestore("4821"), state)
                assertEquals(0, api.createCalls, "a matched account must never be silently replaced")
            }

        @Test
        fun `probe matches with strong confidence and no phone - RESTORE_PROMPT`() =
            runTest {
                val subject = coordinator()
                api.onProbe = {
                    probeOk(
                        ProbeResponseDto(
                            matchFound = true,
                            confidence = "strong",
                            requiresOtp = false,
                            masked =
                                ProbeMaskedDto(
                                    customerCount = 12,
                                    lastUsedDate = "2026-07-19",
                                    shopNameMasked = "Sharma •••",
                                ),
                        ),
                    )
                }

                val state = subject.coldStart()

                assertEquals(
                    BootstrapState.RestorePrompt(MatchConfidence.STRONG, "Sharma •••", 12, "2026-07-19"),
                    state,
                )
                // I6: never auto-restore on a device match. The phone may have changed hands.
                assertEquals(0, api.createCalls)
            }

        /**
         * §19: "same SSAID with a different `build_fp` must return `weak` and put 'start fresh'
         * first". The server decides `weak`; this asserts the client carries it through rather
         * than defaulting the prompt to the confident shape.
         */
        @Test
        fun `probe matches weakly - RESTORE_PROMPT carries weak through`() =
            runTest {
                val subject = coordinator()
                api.onProbe = {
                    probeOk(
                        ProbeResponseDto(
                            matchFound = true,
                            confidence = "weak",
                            masked = ProbeMaskedDto(customerCount = 3, shopNameMasked = "Gupta"),
                        ),
                    )
                }

                val state = subject.coldStart()

                assertEquals(MatchConfidence.WEAK, (state as BootstrapState.RestorePrompt).confidence)
            }

        /** An absent or unrecognised confidence is `weak`: the safe default belongs in front. */
        @Test
        fun `probe matches with no confidence field - treated as weak`() =
            runTest {
                val subject = coordinator()
                api.onProbe = {
                    probeOk(
                        ProbeResponseDto(
                            matchFound = true,
                            confidence = null,
                            masked = ProbeMaskedDto(customerCount = 1, shopNameMasked = "Verma"),
                        ),
                    )
                }

                val state = subject.coldStart()

                assertEquals(MatchConfidence.WEAK, (state as BootstrapState.RestorePrompt).confidence)
            }

        /**
         * §4.1: a null SSAID means "no match possible", never a match key. The server enforces it
         * too, but the client must not invent a value to fill the field — an emulator reporting an
         * empty string would otherwise match every other emulator.
         */
        @Test
        fun `null ssaid is sent as null and the flow still mints an account`() =
            runTest {
                val subject = coordinator(deviceInfo = FakeDeviceInfo(testFingerprint(ssaid = null)))
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { createOk() }

                val state = subject.coldStart()

                assertNull(api.lastProbeBody?.ssaid)
                assertTrue(state is BootstrapState.Onboarding)
            }

        @Test
        fun `probe hits a network error - local onboarding opens and no server account is minted`() =
            runTest {
                val subject = coordinator()
                api.onProbe = { networkFailure() }

                val state = subject.coldStart()

                assertEquals(
                    BootstrapState.LocalPending(ACCOUNT_ID, SHOP_ID, OfflineReason.NO_NETWORK),
                    state,
                )
                assertEquals(ACCOUNT_ID, accountMirror.storedLocalAccountId)
                assertEquals(0, api.createCalls, "a failed probe must not create anything on the server")
            }

        @Test
        fun `create is rate limited - OFFLINE, and no token is stored`() =
            runTest {
                val subject = coordinator()
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { envelope(429, "rate_limited", retryAfter = 3600) }

                val state = subject.coldStart()

                assertEquals(
                    BootstrapState.LocalPending(ACCOUNT_ID, SHOP_ID, OfflineReason.SERVER),
                    state,
                )
                assertNull(tokenStore.local())
            }

        @Test
        fun `server-side link conflict keeps the local identity and pending token`() =
            runTest {
                val mirror = FakeAccountMirror(queued = 3)
                val subject = coordinator(mirror = mirror)
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { envelope(409, "sync_conflict") }

                val state = subject.coldStart()

                assertEquals(
                    BootstrapState.LocalPending(ACCOUNT_ID, SHOP_ID, OfflineReason.SERVER),
                    state,
                )
                assertEquals(ACCOUNT_ID, mirror.storedLocalAccountId)
                assertEquals(3, mirror.queued)
                assertEquals(MINTED_TOKEN, tokenStore.pendingToken)
                assertEquals(0, mirror.clearCount)
            }

        @Test
        fun `bootstrap and sync racing the first reconnect share exactly one server link`() =
            runTest {
                val subject = coordinator()
                api.onProbe = {
                    delay(10)
                    probeOk(ProbeResponseDto(matchFound = false))
                }
                api.onCreate = {
                    delay(10)
                    createOk()
                }

                val states =
                    listOf(
                        async { subject.coldStart() },
                        async { subject.coldStart() },
                    ).awaitAll()

                assertEquals(
                    listOf(
                        BootstrapState.Onboarding(ACCOUNT_ID, SHOP_ID),
                        BootstrapState.Onboarding(ACCOUNT_ID, SHOP_ID),
                    ),
                    states,
                )
                assertEquals(1, api.probeCalls)
                assertEquals(1, api.createCalls)
            }

        /** Invariant 9. The picker that could change this is phase 7; nothing reads the device locale. */
        @Test
        fun `create sends locale en and no attribution fields`() =
            runTest {
                val subject = coordinator()
                api.onProbe = { probeOk(ProbeResponseDto(matchFound = false)) }
                api.onCreate = { createOk() }

                subject.coldStart()

                val body = requireNotNull(api.lastCreateBody)
                assertEquals("en", body.locale)
                assertNull(body.gaid, "GAID is §11 and phase 9")
                assertNull(body.installReferrer, "Play Install Referrer is §11 and phase 9")
                assertNull(body.referredBy)
            }
    }
}
