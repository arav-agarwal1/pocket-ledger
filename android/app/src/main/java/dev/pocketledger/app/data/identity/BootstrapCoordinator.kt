package dev.pocketledger.app.data.identity

import android.util.Log
import dev.pocketledger.app.data.remote.ApiCaller
import dev.pocketledger.app.data.remote.ApiErrorCode
import dev.pocketledger.app.data.remote.ApiResult
import dev.pocketledger.app.data.remote.LedgerApi
import dev.pocketledger.app.data.remote.dto.ClaimRequestDto
import dev.pocketledger.app.data.remote.dto.DeviceFieldsDto
import dev.pocketledger.app.data.remote.dto.ProbeResponseDto
import dev.pocketledger.app.data.remote.dto.ValidateRequestDto
import dev.pocketledger.app.data.repo.AccountMirror
import dev.pocketledger.app.data.sync.OutboxDrain
import dev.pocketledger.app.platform.integrity.IntegrityGateway
import dev.pocketledger.app.platform.integrity.NoIntegrityGateway
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §4.4's local-first cold-start algorithm.
 *
 * ```
 * onColdStart():
 *   token = encryptedPrefs.get("device_token")
 *   if token == null:
 *       token = blockStore.get("device_token")
 *       if token != null: encryptedPrefs.put(token)
 *
 *   if token != null:
 *       r = POST /v1/session/validate { device }
 *       200                 -> if r.device_token: store(r.device_token)   # rotated, §4.5
 *                              else:              blockStore.putIfMissing(token)
 *                              NORMAL
 *       401 token_rotated   -> ACTIVE_ELSEWHERE (offer reclaim -> /session/claim)
 *       401 token_revoked   -> clear stores; goto NO_TOKEN
 *       401 account_deleted -> clear stores; goto NO_TOKEN
 *       429 rotation_flap   -> RESTORE_TOO_MANY
 *       network error       -> OFFLINE (local data, retry with backoff)
 *       return
 *
 *   NO_TOKEN:
 *     local = room.ensureLocalIdentity()             # atomic; no network
 *     p = POST /v1/bootstrap/probe
 *     if network error:
 *         LOCAL_PENDING(local)                       # onboarding remains usable
 *     else if !p.match_found:
 *         pending = encryptedPrefs.pendingOrCreate()
 *         c = POST /v1/bootstrap/create {
 *                 account_id=local.accountId,
 *                 shop_id=local.shopId,
 *                 device_token=pending
 *             }
 *         require c ids == local ids
 *         promotePending(pending)
 *         ONBOARDING
 *     else if p.requires_otp:
 *         SIGN_IN_TO_RESTORE(p.phone_masked)
 *     else:
 *         RESTORE_PROMPT(p.masked, p.confidence)
 *           "restore"     -> POST /v1/session/claim -> full pull
 *           "start fresh" -> clear old local identity; create a new local identity; link it
 * ```
 *
 * `GET /v1/config` is **not** called here. §12 opens with it, but §18 scopes the version gate to
 * phase 9 and the algorithm above never mentions it. Invariant 7 makes `/config` fail open, so a
 * cold start that skips it behaves identically to one where it failed.
 *
 * Probe and link failures never clear the provisional local khata. Nothing in here restores a
 * matched server account on its own (I6): probe matches and reclaims wait for the merchant.
 *
 * **The one exception is §4.5's rotation at validate, and it is not a restore.** A token presented
 * by a handset that is not the one it was issued to gets replaced without asking, because the app
 * that asked is already holding the credential; what it is not holding is the *right* to leave a
 * second live device behind it (invariant 2). The handset that loses the token finds out on its own
 * next cold start and is offered it back.
 */
@Singleton
class BootstrapCoordinator
    @Inject
    constructor(
        private val tokenStore: TokenStore,
        private val deviceInfo: DeviceInfo,
        private val api: LedgerApi,
        private val calls: ApiCaller,
        private val accountMirror: AccountMirror,
        private val drain: OutboxDrain,
        private val pendingIdentity: PendingIdentityLinker,
        private val integrity: IntegrityGateway = NoIntegrityGateway,
        private val refreshPolicy: DeviceRefreshPolicy = AlwaysDueDeviceRefreshPolicy,
    ) {
        suspend fun coldStart(): BootstrapState {
            val token = tokenStore.resolve()
            if (token != null) {
                // A null here is §4.4's "clear stores; goto NO_TOKEN" — the one path that falls
                // through rather than returning.
                validate(token)?.let { return it }
            }
            return noToken()
        }

        private suspend fun validate(token: String): BootstrapState? {
            val fingerprint = deviceInfo.fingerprint()
            val refreshDue = refreshPolicy.due()
            val integrityToken =
                if (refreshDue) {
                    integrity.token("session_validate", fingerprint)
                } else {
                    null
                }
            return when (
                val result =
                    calls.call {
                        api.validate(
                            ValidateRequestDto(
                                fingerprint.toDeviceFields(integrityToken),
                            ),
                        )
                    }
            ) {
                is ApiResult.Success -> {
                    if (refreshDue) refreshPolicy.markSucceeded()
                    // §4.5's third trigger. A token that arrived here on a *different* handset is a
                    // Block Store cloud restore, and the server has just issued this device its own.
                    // Saving it writes both stores; the handset that used to hold it will find out on
                    // its next cold start and land on ACTIVE_ELSEWHERE.
                    val rotated = result.body.deviceToken
                    if (rotated != null) {
                        Log.i(TAG, "token rotated at validate; this handset now holds it")
                        tokenStore.save(rotated)
                    } else {
                        tokenStore.backupIfMissing(token)
                    }

                    // Phase 3: the account and its shops go on disk here, and this is the only place
                    // they can. §4.4 returns to OFFLINE on the next cold start with no signal, and
                    // invariant 1 says the merchant keeps working against local SQLite in that state
                    // — which is only possible if a previous, online cold start left it there.
                    accountMirror.cacheSession(result.body.account, result.body.shops)
                    adoptIfUnattributed(result.body.account.id)
                    BootstrapState.Normal(
                        accountId = result.body.account.id,
                        shopCount = result.body.shops.size,
                    )
                }

                is ApiResult.NoNetwork -> BootstrapState.Offline(OfflineReason.NO_NETWORK)

                is ApiResult.Failure ->
                    when (result.code) {
                        // The khata is open on another phone. The token is still the merchant's, so
                        // the stores are left alone and `session/claim` offers it back.
                        ApiErrorCode.TOKEN_ROTATED -> BootstrapState.ActiveElsewhere

                        // §4.5's cap, hit by a rotation this call asked for. Nothing rotated and the
                        // token in hand is untouched — the merchant picks a phone and waits it out.
                        ApiErrorCode.ROTATION_FLAP -> BootstrapState.TooManySwitches

                        // §3.1: all three clear the stores and go back to bootstrap. `token_invalid`
                        // is not in §4.4's list but is in §3.1's table, with the same behaviour.
                        ApiErrorCode.TOKEN_INVALID,
                        ApiErrorCode.TOKEN_REVOKED,
                        ApiErrorCode.ACCOUNT_DELETED,
                        -> {
                            Log.i(TAG, "token no longer usable (${result.code.wire}); clearing both stores")
                            tokenStore.clear()
                            null
                        }

                        // Anything else is the server failing, not the token failing. Retry; never
                        // wipe a token over it.
                        else -> BootstrapState.Offline(OfflineReason.SERVER)
                    }
            }
        }

        private suspend fun noToken(): BootstrapState = pendingState(pendingIdentity.resolve())

        private fun afterProbe(probe: ProbeResponseDto): BootstrapState {
            // `masked` is absent only if the server contradicts §4.3. Treating that as "no match" is
            // the safe reading: it mints a new khata instead of offering a restore the prompt cannot
            // describe.
            val masked = probe.masked
            return when {
                !probe.matchFound || masked == null ->
                    error("PendingIdentityLinker must link a no-match response before returning")

                // I8: once an account has value, a device identifier alone must not unlock it. This
                // outranks confidence, which is why it is tested first.
                probe.requiresOtp -> BootstrapState.SignInToRestore(probe.phoneMasked)

                else ->
                    BootstrapState.RestorePrompt(
                        confidence = MatchConfidence.fromWire(probe.confidence),
                        shopNameMasked = masked.shopNameMasked,
                        customerCount = masked.customerCount,
                        lastUsedDate = masked.lastUsedDate,
                    )
            }
        }

        private fun pendingState(result: PendingIdentityResult): BootstrapState =
            when (result) {
                is PendingIdentityResult.Linked -> {
                    Log.i(TAG, "local account linked")
                    BootstrapState.Onboarding(
                        accountId = result.identity.accountId,
                        shopId = result.identity.shopId,
                    )
                }

                is PendingIdentityResult.LocalOnly ->
                    BootstrapState.LocalPending(
                        accountId = result.identity.accountId,
                        shopId = result.identity.shopId,
                        reason = result.reason,
                    )

                is PendingIdentityResult.Conflict ->
                    BootstrapState.LocalPending(
                        accountId = result.identity.accountId,
                        shopId = result.identity.shopId,
                        reason = OfflineReason.SERVER,
                    )

                is PendingIdentityResult.MatchFound -> afterProbe(result.probe)
                PendingIdentityResult.Unavailable -> BootstrapState.Offline(OfflineReason.SERVER)
            }

        // --- §4.4's two terminal choices --------------------------------------------------------

        /**
         * "Open this khata", and "Bring it to this phone".
         *
         * One method for both, because they *are* one call. §4.4 reaches `session/claim` from
         * RESTORE_PROMPT holding no token and from ACTIVE_ELSEWHERE holding a rotated one, and the
         * only difference is whether [AuthInterceptor] finds something to attach. The server reads
         * the presence of the bearer and picks its credential mode from that; the client does not
         * have to know which mode it is in, and inventing a flag here would be a second place for
         * that decision to live and drift.
         */
        suspend fun claimThisKhata(): BootstrapState {
            val fingerprint = deviceInfo.fingerprint()
            val body =
                ClaimRequestDto(
                    fingerprint.toDeviceFields(
                        integrity.token("session_claim", fingerprint),
                    ),
                )
            return when (val result = calls.call { api.claim(body) }) {
                is ApiResult.NoNetwork -> BootstrapState.Offline(OfflineReason.NO_NETWORK)

                is ApiResult.Failure ->
                    when (result.code) {
                        // §4.5's cap. §3.1 maps it to `restore_too_many_*`, which is a screen with a
                        // wait on it, not an error.
                        ApiErrorCode.ROTATION_FLAP -> BootstrapState.TooManySwitches

                        // The match went away between probe and claim, or I8 refused it because the
                        // account has a verified phone. Re-running the tree is the correct answer to
                        // both: it re-probes, and an account with a phone lands on
                        // SIGN_IN_TO_RESTORE, which is exactly where §4.4 sends it.
                        ApiErrorCode.TOKEN_INVALID,
                        ApiErrorCode.TOKEN_REVOKED,
                        ApiErrorCode.ACCOUNT_DELETED,
                        -> {
                            Log.i(TAG, "claim refused (${result.code.wire}); back to the tree")
                            tokenStore.clear()
                            coldStart()
                        }

                        else -> BootstrapState.Offline(OfflineReason.SERVER)
                    }

                is ApiResult.Success -> {
                    takeIdentity(result.body.accountId)
                    tokenStore.save(result.body.deviceToken)
                    Log.i(TAG, "claimed; re-running the tree to validate and pull")
                    // §4.4's "-> full pull". Running the tree again validates the new token and puts
                    // the account and its shops on disk, which is what the pull then walks. The
                    // caller asks for the pull itself, because it owns the sync trigger.
                    coldStart()
                }
            }
        }

        /**
         * "Start a new khata" — §4.4, and the one branch that can destroy something.
         *
         * A new account means the mirror on this device belongs to somebody else, so it is cleared.
         * Everything in it is on the server under the old account and comes back if that account is
         * ever claimed again — everything except an op that never got sent, which exists nowhere
         * else. Those are drained first where a credential for the old account still exists, and
         * where none does the answer is to stop and ask, not to clear and hope.
         */
        suspend fun startFresh(): IdentityChange {
            // `create` always mints a *new* account, so the identity always changes and the guard
            // always applies. The OTP path below knows its account id in advance and can tell.
            protectUnsentRows()?.let { return it }
            return IdentityChange.Applied(pendingState(pendingIdentity.linkFresh()))
        }

        /**
         * Take up the session an `otp/verify` just issued — §5's `restored` and `attached`.
         *
         * `restored` is an identity change and carries every consequence "start fresh" does: the
         * mirror on this device belongs to the account the merchant is leaving, and it goes. What it
         * does **not** carry is the loss — every row is on the server under that account and comes
         * back if he ever signs into it again (invariant 12). Only an op that never left the device
         * exists nowhere else, which is what the guard is protecting.
         *
         * `attached` returns the same account id the device already had, so nothing is cleared. It
         * takes this path anyway because the rotation still has to be stored and §4.4 still has to
         * re-run: the token in both stores is now stale, and the account row on disk has no phone on
         * it until validate brings one back.
         */
        suspend fun adoptOtpSession(
            accountId: String,
            token: String,
        ): IdentityChange {
            if (currentIdentity() != accountId) {
                protectUnsentRows()?.let { return it }
            }
            takeIdentity(accountId)
            tokenStore.save(token)
            Log.i(TAG, "otp session adopted; re-running the tree to validate and pull")
            // §4.4's "-> full pull", exactly as the claim path does it. Running the tree validates
            // the new token and puts the account and its shops on disk; the caller owns the pull.
            return IdentityChange.Applied(coldStart())
        }

        /**
         * Drain the outbox, or refuse — the precondition on every path that clears the mirror.
         *
         * Returns null when it is safe to proceed. The two failures are not the same shape and only
         * one of them is recoverable: a queue that will not drain may drain on the next attempt, but
         * a queue with no credential behind it can never be sent by anybody.
         */
        private suspend fun protectUnsentRows(): IdentityChange? {
            val queued = accountMirror.queuedOpCount()
            if (currentIdentity() == null || queued == 0) return null

            if (tokenStore.local() == null) {
                // §4.4's NO_TOKEN path: no credential for the old account, and no way to get one.
                Log.w(TAG, "identity change blocked: $queued unsent op(s) and no token to send them with")
                return IdentityChange.WouldDestroyUnsentRows
            }
            if (!drain.drainNow()) {
                Log.w(TAG, "identity change blocked: the queue would not drain")
                return IdentityChange.WouldDestroyUnsentRows
            }
            return null
        }

        // --- identity ---------------------------------------------------------------------------

        /**
         * Whose rows are on this device — §2's `owning_account_id`, with the mirrored `account` row
         * as a fallback.
         *
         * The fallback is not belt-and-braces, it is the upgrade path: every device built before
         * phase 5 has a full mirror and no such key, and reading only the key would call those
         * devices unattributed and merge two ledgers on the first identity change.
         */
        private suspend fun currentIdentity(): String? = accountMirror.owningAccountId() ?: accountMirror.localAccountId()

        /**
         * Point this device at [accountId], clearing the mirror first if it belonged to another
         * account. Called on the two paths that can change identity — claim and create.
         *
         * Clearing precedes saving the token deliberately. Interrupted the other way round, the
         * device would hold account B's token over account A's rows, which is the state this exists
         * to prevent; interrupted this way it holds nothing over nothing, and the next cold start
         * simply starts again.
         */
        private suspend fun takeIdentity(accountId: String) {
            val previous = currentIdentity()
            if (previous != null && previous != accountId) {
                Log.i(TAG, "identity changed; clearing the mirror that belonged to the old khata")
                accountMirror.clearForNewIdentity()
            }
            accountMirror.setOwningAccountId(accountId)
        }

        /**
         * Backfill after a successful validate, and **never a clear**.
         *
         * A device with a mirror and no `owning_account_id` is a phase-4 device on its first phase-5
         * launch. It has just proved which account it belongs to by validating that account's token,
         * so the key is written from the answer. Null means unknown, and unknown is not a reason to
         * delete a merchant's ledger.
         */
        private suspend fun adoptIfUnattributed(accountId: String) {
            if (accountMirror.owningAccountId() == null) {
                accountMirror.setOwningAccountId(accountId)
            }
        }

        /** §3.4's nested `device{}`, which claim and validate take and probe and create do not. */
        private fun DeviceFingerprint.toDeviceFields(integrityToken: String? = null) =
            DeviceFieldsDto(
                ssaid = ssaid,
                buildFp = buildFp,
                model = model,
                manufacturer = manufacturer,
                osVersion = osVersion,
                appVersion = appVersion,
                firstInstallAt = firstInstallAt,
                integrityToken = integrityToken,
            )

        private companion object {
            const val TAG = "Bootstrap"
        }
    }
