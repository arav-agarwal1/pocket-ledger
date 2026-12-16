package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.remote.dto.AccountDto
import dev.pocketledger.app.data.remote.dto.CreateResponseDto
import dev.pocketledger.app.data.remote.dto.ShopDto

/** The parent ids every offline mutation is written under before a server is reachable. */
data class LocalIdentity(
    val accountId: String,
    val shopId: String,
)

/**
 * What `BootstrapCoordinator` needs from the local database, and nothing else.
 *
 * `docs/SPEC.md` §4.4 gains one obligation in phase 3 that it did not have in phase 2: a cold start
 * that succeeds has to leave the account and its shops on disk, or the *next* cold start with no
 * network has no khata to open. Invariant 1 and D1 make that mandatory rather than a nicety.
 *
 * It is an interface so the §4.4 decision tree can go on being tested with fakes. That tree is
 * where three branches wipe the merchant's only copy of his device token and a fourth mints a
 * second account for a merchant who already has one; its tests are worth more than the small cost
 * of a seam here, and handing the coordinator a concrete repository would drag three DAOs and a
 * Room database into every one of them.
 */
interface AccountMirror {
    /**
     * Ensure the account, first shop and their two app-state pointers exist in one Room
     * transaction. Idempotent across process death and concurrent bootstrap/sync triggers.
     */
    suspend fun ensureLocalIdentity(): LocalIdentity

    /** After a successful `POST /v1/session/validate`. */
    suspend fun cacheSession(
        account: AccountDto,
        shops: List<ShopDto>,
    )

    /**
     * After the server confirms the same-id link. Updates server-owned identity fields only;
     * offline shop/profile edits and their queued payloads remain untouched.
     */
    suspend fun linkCreated(response: CreateResponseDto)

    /**
     * §2's `app_state.owning_account_id` — whose khata the rows on this device are.
     *
     * Null on a device that has never completed a create or a claim, which includes every device
     * built before phase 5. Null is "unknown", never "different": a mirror that cannot be attributed
     * is adopted by the account that validates against it, never cleared on suspicion.
     */
    suspend fun owningAccountId(): String?

    /** Written at `bootstrap/create` and at every `session/claim` — §2, as amended 2026-07-27. */
    suspend fun setOwningAccountId(accountId: String)

    /**
     * The mirrored `account` row's id, if there is one.
     *
     * The upgrade path for [owningAccountId]: a device built before phase 5 has a full mirror and no
     * such key, and treating it as unattributed would merge two ledgers on its first identity change.
     */
    suspend fun localAccountId(): String?

    /** Ops written and not yet accepted by the server, dead-lettered ones included. */
    suspend fun queuedOpCount(): Int

    /**
     * Empty the mirror because this device now belongs to a different account.
     *
     * The caller decides *whether*; this only does it. Everything cleared here exists on the server
     * under the old account — except a queued op, which is why the decision is made upstairs.
     */
    suspend fun clearForNewIdentity()

    /**
     * §15.2's *"the app clears local storage"* — the same clear, plus the owning-account key.
     *
     * [clearForNewIdentity] deliberately leaves that key behind because its caller writes the new
     * owner in the next breath. Deletion has no next owner: the merchant ends up at
     * `bootstrap/create` with a fresh account, and a key naming the khata he just deleted would
     * make that mint look like an identity *change* rather than a first one.
     */
    suspend fun clearAfterAccountDeletion()
}
