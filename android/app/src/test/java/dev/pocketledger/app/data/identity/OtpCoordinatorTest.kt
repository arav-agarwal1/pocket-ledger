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
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Phase 6's protocol half — `docs/SPEC.md` §5.
 *
 * The branches that matter here are the ones that decide whether a khata comes back, whether two of
 * them get merged, and which of three shipped error strings a merchant reads. None of them needs a
 * device or a server to test.
 */
class OtpCoordinatorTest {
    private val api = FakeLedgerApi()
    private var now: Instant = Instant.parse("2026-07-28T10:00:00Z")

    private fun coordinator() =
        OtpCoordinator(
            api,
            ApiCaller(Json { ignoreUnknownKeys = true }),
            FakeDeviceInfo(),
            Clock.fixed(now, ZoneOffset.UTC),
        )

    private fun challenge(expiresAt: Instant = now.plusSeconds(300)) =
        OtpChallenge(
            id = CHALLENGE_ID,
            phoneE164 = PHONE_E164,
            purpose = OtpPurpose.SIGNIN,
            expiresAt = expiresAt,
            resendAfterSeconds = 30,
        )

    @Nested
    @DisplayName("send — §5 and §3.2")
    inner class Send {
        @Test
        fun `a successful send returns a live challenge`() =
            runTest {
                api.onOtpSend = { sendOk() }

                val outcome = coordinator().send(PHONE_E164, OtpPurpose.SIGNIN)

                assertTrue(outcome is SendOutcome.Sent, "got $outcome")
                val sent = (outcome as SendOutcome.Sent).challenge
                assertEquals(CHALLENGE_ID, sent.id)
                assertEquals(30, sent.resendAfterSeconds)
                assertEquals(PHONE_E164, sent.phoneE164)
            }

        @Test
        fun `the purpose goes on the wire as §2's enum value`() =
            runTest {
                api.onOtpSend = { sendOk() }

                coordinator().send(PHONE_E164, OtpPurpose.CHANGE_NUMBER_OLD)

                assertEquals("change_number_old", api.lastSendBody?.purpose)
                assertEquals(PHONE_E164, api.lastSendBody?.phoneE164)
            }

        /** §5's cooldown and §3.2's two caps all arrive as `rate_limited`, and all three mean wait. */
        @Test
        fun `rate_limited becomes TooSoon and carries retry_after`() =
            runTest {
                api.onOtpSend = { envelope(429, "rate_limited", retryAfter = 25) }

                val outcome = coordinator().send(PHONE_E164, OtpPurpose.SIGNIN)

                assertEquals(SendOutcome.TooSoon(25), outcome)
            }

        @Test
        fun `no network is not a failure`() =
            runTest {
                api.onOtpSend = { networkFailure() }

                assertEquals(SendOutcome.Offline, coordinator().send(PHONE_E164, OtpPurpose.SIGNIN))
            }

        /**
         * An unparseable expiry must not make every code look expired the moment it arrives — that
         * would put `otp_error_expired` in front of a merchant holding a valid code.
         */
        @Test
        fun `an unparseable expires_at falls back to §5's five minutes`() =
            runTest {
                api.onOtpSend = { sendOk(expiresAt = "not-a-timestamp") }

                val outcome = coordinator().send(PHONE_E164, OtpPurpose.SIGNIN)

                val sent = (outcome as SendOutcome.Sent).challenge
                assertEquals(now.plusSeconds(300), sent.expiresAt)
            }
    }

    @Nested
    @DisplayName("verify — §5's algorithm")
    inner class Verify {
        @Test
        fun `restored carries a session and is an identity change`() =
            runTest {
                api.onOtpVerify = { verifyOk("restored") }

                val outcome = coordinator().verify(challenge(), "123456")

                assertTrue(outcome is VerifyOutcome.Session)
                val session = outcome as VerifyOutcome.Session
                assertEquals(OTP_TOKEN, session.deviceToken)
                assertEquals(ACCOUNT_ID, session.accountId)
                assertTrue(session.restored, "a restore can change which account this device is on")
            }

        @Test
        fun `attached carries a session and is not an identity change`() =
            runTest {
                api.onOtpVerify = { verifyOk("attached") }

                val outcome = coordinator().verify(challenge(), "123456")

                assertEquals(false, (outcome as VerifyOutcome.Session).restored)
            }

        /**
         * A mode that says a session exists while carrying none is the server contradicting §3.3.
         * Adopting half of it would leave the device holding an account id and no token.
         */
        @Test
        fun `a session mode with no token is refused rather than half-applied`() =
            runTest {
                api.onOtpVerify = { verifyOk("restored", token = null) }

                assertEquals(VerifyOutcome.Failed, coordinator().verify(challenge(), "123456"))
            }

        @Test
        fun `conflict carries both summaries and no token`() =
            runTest {
                api.onOtpVerify = { verifyOk("conflict", token = null, accountId = null, conflict = conflictOf()) }

                val outcome = coordinator().verify(challenge(), "123456")

                assertTrue(outcome is VerifyOutcome.Conflict)
                val summaries = (outcome as VerifyOutcome.Conflict).summaries
                assertEquals(23, summaries.existing.customerCount)
                assertEquals(2, summaries.local.customerCount)
                assertEquals(1_240_000L, summaries.existing.outstandingPaise)
            }

        /** §5's explicit choice, carried on the challenge the conflict deliberately kept alive. */
        @Test
        fun `a choice goes on the wire on the second call and not the first`() =
            runTest {
                api.onOtpVerify = { verifyOk("conflict", token = null, accountId = null, conflict = conflictOf()) }
                val subject = coordinator()

                subject.verify(challenge(), "123456")
                api.onOtpVerify = { verifyOk("restored") }
                subject.verify(challenge(), "123456", ConflictChoice.KEEP_OLD)

                assertNull(api.verifyBodies[0].choice, "the first call asks, it does not answer")
                assertEquals("keep_old", api.verifyBodies[1].choice)
                assertEquals(CHALLENGE_ID, api.verifyBodies[1].challengeId, "the same challenge answers")
            }

        @Test
        fun `keep_this goes on the wire and rotates nothing`() =
            runTest {
                api.onOtpVerify = { verifyOk("kept_local", token = null) }

                val outcome = coordinator().verify(challenge(), "123456", ConflictChoice.KEEP_THIS)

                assertEquals(VerifyOutcome.KeptLocal, outcome)
                assertEquals("keep_this", api.verifyBodies.single().choice)
            }

        @Test
        fun `a change-number mode proves a number and issues nothing`() =
            runTest {
                api.onOtpVerify = { verifyOk("change_number_old", token = null, accountId = null) }

                val outcome = coordinator().verify(challenge(), "123456")

                assertEquals(VerifyOutcome.NumberProved(OtpPurpose.CHANGE_NUMBER_OLD), outcome)
            }

        /**
         * The 2026-07-28 entries: with no bearer, verify is restore-only, and the code is
         * `phone_not_found` rather than the general `not_found`. Nothing was minted.
         */
        @Test
        fun `phone_not_found is a number with no khata behind it`() =
            runTest {
                api.onOtpVerify = { envelope(404, "phone_not_found") }

                assertEquals(VerifyOutcome.NoKhataOnThisNumber, coordinator().verify(challenge(), "123456"))
            }

        /**
         * A plain `not_found` is **not** this condition, and must not be read as it.
         *
         * §3.1 keeps `not_found` for everything else — an unknown challenge id, for one — and the
         * two mean different things to the merchant: one is "that number has no khata", the other is
         * a request that named something gone. Collapsing them would put `error_phone_not_found` in
         * front of someone whose number is perfectly fine.
         */
        @Test
        fun `a general not_found is not treated as an unknown number`() =
            runTest {
                api.onOtpVerify = { envelope(404, "not_found") }

                assertEquals(VerifyOutcome.Failed, coordinator().verify(challenge(), "123456"))
            }

        @Test
        fun `an unknown mode is refused rather than guessed at`() =
            runTest {
                api.onOtpVerify = { verifyOk("merged") }

                assertEquals(VerifyOutcome.Failed, coordinator().verify(challenge(), "123456"))
            }

        @Test
        fun `the fingerprint goes with the verify, so the new device row is this handset`() =
            runTest {
                api.onOtpVerify = { verifyOk("restored") }

                coordinator().verify(challenge(), "123456")

                assertEquals(
                    "a1b2c3d4e5f60718",
                    api.verifyBodies
                        .single()
                        .device.ssaid,
                )
            }
    }

    /**
     * §3.1 has one code for all three refusals — `validation_failed` — and its `message` must never
     * be displayed. The client tells them apart itself, from data it already holds, which is why no
     * new error code had to be invented.
     */
    @Nested
    @DisplayName("which otp_error_* the merchant reads")
    inner class CodeProblems {
        @Test
        fun `a wrong code inside the window is otp_error_wrong`() =
            runTest {
                api.onOtpVerify = { envelope(400, "validation_failed") }

                val outcome = coordinator().verify(challenge(expiresAt = now.plusSeconds(60)), "000000")

                assertEquals(VerifyOutcome.Refused(CodeProblem.WRONG_CODE), outcome)
            }

        @Test
        fun `a refusal after the expiry is otp_error_expired`() =
            runTest {
                api.onOtpVerify = { envelope(400, "validation_failed") }

                val outcome = coordinator().verify(challenge(expiresAt = now.minusSeconds(1)), "123456")

                assertEquals(VerifyOutcome.Refused(CodeProblem.EXPIRED), outcome)
            }

        /** §3.2: five attempts, then the challenge is dead — and the server says so with a 429. */
        @Test
        fun `rate_limited is otp_error_too_many`() =
            runTest {
                api.onOtpVerify = { envelope(429, "rate_limited") }

                val outcome = coordinator().verify(challenge(), "000000")

                assertEquals(VerifyOutcome.Refused(CodeProblem.TOO_MANY_TRIES), outcome)
            }

        /** The boundary: expiry is exclusive, so a code presented on the exact second still counts. */
        @Test
        fun `the expiry instant itself reads as expired`() =
            runTest {
                api.onOtpVerify = { envelope(400, "validation_failed") }

                val outcome = coordinator().verify(challenge(expiresAt = now), "123456")

                assertEquals(VerifyOutcome.Refused(CodeProblem.EXPIRED), outcome)
            }
    }

    @Nested
    @DisplayName("change of number — §5")
    inner class ChangeNumber {
        @Test
        fun `a successful change reports the new number`() =
            runTest {
                api.onChangePhone = { changeOk() }

                assertEquals(ChangeOutcome.Changed(PHONE_E164), coordinator().changePhone(PHONE_E164))
                assertEquals(PHONE_E164, api.changeBodies.single().newPhone)
            }

        @Test
        fun `409 is error_phone_in_use`() =
            runTest {
                api.onChangePhone = { envelope(409, "phone_in_use") }

                assertEquals(ChangeOutcome.NumberInUse, coordinator().changePhone(PHONE_E164))
            }

        /** Either half missing or stale. Both answers are "verify both numbers again". */
        @Test
        fun `400 means the two halves were not proved`() =
            runTest {
                api.onChangePhone = { envelope(400, "validation_failed") }

                assertEquals(ChangeOutcome.NotProved, coordinator().changePhone(PHONE_E164))
            }
    }
}
