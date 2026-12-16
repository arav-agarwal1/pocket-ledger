package dev.pocketledger.app.data.identity

/**
 * The device token, in the two places `docs/SPEC.md` §4.4 and decision I4 put it:
 * `EncryptedSharedPreferences` on the handset, and Play Block Store for everything that outlives
 * the handset.
 *
 * The token is the whole of the merchant's identity (I1, I5). It is a bearer credential, 32 random
 * bytes base64url, and the server keeps only its sha256 — so a token lost from both stores cannot
 * be recovered by any support process. That is the reason for the second store, and the reason
 * [resolve] writes back to the first one on a Block Store hit.
 */
interface TokenStore {
    /**
     * §4.4's opening move, exactly:
     *
     * ```
     * token = encryptedPrefs.get("device_token")
     * if token == null:
     *     token = blockStore.get("device_token")
     *     if token != null: encryptedPrefs.put(token)
     * ```
     *
     * The write-back is what makes a reinstall cost one Block Store round trip instead of one per
     * cold start.
     */
    suspend fun resolve(): String?

    /**
     * Encrypted prefs only, synchronously. This is what an OkHttp interceptor can afford to call
     * on every request — [resolve] reaches Play services and must not sit in that path.
     */
    fun local(): String?

    /**
     * The credential for a local account that has not linked to the server yet.
     *
     * Persisted in encrypted prefs before `bootstrap/create` starts, and deliberately absent
     * from Block Store and [local] so authenticated calls cannot race ahead of account creation.
     * Repeated calls return the same 32-byte base64url token across process death.
     */
    suspend fun pendingOrCreate(): String

    /**
     * Move the exact pending token into the normal two stores after the server confirms the
     * same-id link. False means the response did not confirm this device's pending credential.
     */
    suspend fun promotePending(token: String): Boolean

    /** Both stores. After `bootstrap/create`, and after any token rotation (§4.5). */
    suspend fun save(token: String)

    /**
     * §4.4's `blockStore.putIfMissing(token)`, run after a successful `session/validate`. A token
     * that reached the handset by some other route — a reinstall that read prefs, a future OTP
     * restore — gets its off-device copy the first time it validates.
     */
    suspend fun backupIfMissing(token: String)

    /** Both stores. §3.1's `token_invalid`, `token_revoked` and `account_deleted`, and §15 step 2. */
    suspend fun clear()
}
