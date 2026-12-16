package dev.pocketledger.app.data.identity

/**
 * Where `docs/SPEC.md` §4.4's cold-start algorithm ends up. One state per terminal branch, and no
 * others.
 *
 * Three of these are reached in phase 2 and rendered by a later one. §18 gives restore flows —
 * `session/claim`, the flap cap and the sign-in collision — to phase 5, OTP to phase 6, and every
 * real screen to phase 7. Phase 2's job is to arrive at the right state; [ActiveElsewhere],
 * [RestorePrompt] and [SignInToRestore] therefore carry the data their screens will need and
 * nothing acts on them yet.
 */
sealed interface BootstrapState {
    /** In flight. §4.4 has no name for it, but a cold start is not instant. */
    data object Resolving : BootstrapState

    /** §4.4's NORMAL: a live token, validated. */
    data class Normal(
        val accountId: String,
        val shopCount: Int,
    ) : BootstrapState

    /** §4.4's ONBOARDING: the local identity is linked and its empty shop still needs a name. */
    data class Onboarding(
        val accountId: String,
        val shopId: String,
    ) : BootstrapState

    /**
     * The first-ever khata exists locally and is usable while probe/link is pending.
     *
     * Unlike [Offline], this state carries the local parent ids explicitly, so the screen never
     * waits for a Flow subscription to notice the transaction that just created them.
     */
    data class LocalPending(
        val accountId: String,
        val shopId: String,
        val reason: OfflineReason,
    ) : BootstrapState

    /**
     * §4.4's OFFLINE. Invariant 1 — the app never blocks on network — so this is a state the
     * merchant works in, not an error he is stopped by. Phase 3 puts the local ledger behind it.
     */
    data class Offline(
        val reason: OfflineReason,
    ) : BootstrapState

    /** §4.4's ACTIVE_ELSEWHERE, from `401 token_rotated`. The reclaim is `session/claim`, phase 5. */
    data object ActiveElsewhere : BootstrapState

    /**
     * §4.4's RESTORE_PROMPT. [confidence] decides which of the two buttons is primary and
     * **nothing else** (§4.3) — it never bypasses OTP and never causes a silent restore.
     */
    data class RestorePrompt(
        val confidence: MatchConfidence,
        val shopNameMasked: String,
        val customerCount: Int,
        val lastUsedDate: String?,
    ) : BootstrapState

    /** §4.4's SIGN_IN_TO_RESTORE: the matched account has a verified phone, so I8 requires OTP. */
    data class SignInToRestore(
        /** The last four digits. `restore_signin_body` takes them directly, with no slicing here. */
        val phoneMasked: String?,
    ) : BootstrapState

    /**
     * A claim or a validate is in flight and the khata is on its way — `restore_restoring`.
     *
     * §4.4 names no state here either, but a claim is a round trip followed by a full pull, and
     * leaving the merchant on the prompt he just answered would invite a second tap on a button
     * that rotates a token.
     */
    data object Restoring : BootstrapState

    /**
     * §4.5's flap cap, from `429 rotation_flap`. §3.1 maps the code to `restore_too_many_*`.
     *
     * Reachable from both ends of a ping-pong now that validate rotates too — the handset that keeps
     * taking the token and the one that keeps taking it back land on the same screen, which is the
     * point: the loop stops and a person chooses.
     */
    data object TooManySwitches : BootstrapState
}

/**
 * What a change of identity did, or refused to do.
 *
 * Two paths reach it and they share the whole of the risk: §4.4's "start fresh", which mints a new
 * account, and phase 6's OTP restore, which moves this handset onto an account it was not on. Both
 * end with the local mirror belonging to somebody else, and both therefore clear it.
 *
 * The refusal exists because the outbox can hold ops that never reached the server, and clearing the
 * mirror destroys the rows those ops describe. Where a token for the old account is still held they
 * are drained first; where it is not — §4.4's NO_TOKEN path, which has no credential for the old
 * account and cannot get one — they are unsendable, and clearing destroys the only copy of a write
 * the merchant made.
 */
sealed interface IdentityChange {
    data class Applied(
        val state: BootstrapState,
    ) : IdentityChange

    /**
     * Blocked: there are unsent rows and no way to send them.
     *
     * **`strings.xml` has no key for the confirmation this needs.** Every confirm string in the deck
     * promises retention — `customer_delete_confirm` and `entry_delete_confirm` both say the rows
     * stay saved, and `closure_body` says the merchant's records stay safe with us, which is true
     * of a closure request and false of this. This one has to promise permanent loss of rows that
     * genuinely never reached the server, and inventing the copy would violate invariant 11. Until
     * the key exists the app refuses rather than destroying anything silently.
     */
    data object WouldDestroyUnsentRows : IdentityChange
}

/**
 * §4.4 has one OFFLINE state; §3.1 distinguishes a dead connection from a live server that failed.
 * Both retry with backoff, and they say different things to the merchant — `error_no_internet`
 * promises his entries are safe on the phone, `error_server` does not.
 */
enum class OfflineReason {
    NO_NETWORK,
    SERVER,
}

/** §4.3. `weak` is the safe default: it puts "start a new khata" in front of a possible new owner. */
enum class MatchConfidence {
    STRONG,
    WEAK,
    ;

    companion object {
        fun fromWire(wire: String?): MatchConfidence = if (wire == "strong") STRONG else WEAK
    }
}
