package dev.pocketledger.app.data.local.outbox

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `docs/SPEC.md` §3.4's op list, which the spec declares **complete — no others exist in v1**.
 *
 * ```
 * upsert_shop · upsert_customer · upsert_entry · delete_customer
 * delete_entry · supersede_entry · upsert_account_profile
 * upload_photo · delete_photo
 * ```
 *
 * All nine are named here because the list is the protocol and it is closed. Phase 3 emits six of
 * them, phase 7 added `upsert_account_profile`, and phase 8 the two photo ops.
 *
 * **Seven of the nine travel inside `/sync/push`. [UPLOAD_PHOTO] and [DELETE_PHOTO] do not** — they
 * are dispatched to `POST /v1/photos` and `DELETE /v1/photos/{id}` from the same queue, which is
 * what §9's *"the same durable outbox"* actually asks for.
 */
enum class SyncOp(
    val wire: String,
) {
    UPSERT_SHOP("upsert_shop"),
    UPSERT_CUSTOMER("upsert_customer"),
    UPSERT_ENTRY("upsert_entry"),
    DELETE_CUSTOMER("delete_customer"),
    DELETE_ENTRY("delete_entry"),
    SUPERSEDE_ENTRY("supersede_entry"),
    UPSERT_ACCOUNT_PROFILE("upsert_account_profile"),
    UPLOAD_PHOTO("upload_photo"),
    DELETE_PHOTO("delete_photo"),
    ;

    /**
     * Whether this op travels inside a `/sync/push` batch.
     *
     * The two photo ops do not, and `SyncEngine` splits the queue on exactly this predicate rather
     * than on a name comparison written at the call site — one property, one place to read it, and a
     * tenth op added later cannot be silently misrouted by a `when` that forgot it.
     */
    val isLedgerOp: Boolean get() = this != UPLOAD_PHOTO && this != DELETE_PHOTO

    companion object {
        /** An `outbox.op` string back into the op it names, or null if this build does not know it. */
        fun fromWire(wire: String): SyncOp? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * Whether this queued row belongs in a `/sync/push` batch.
 *
 * An op name this build does not recognise reads as a ledger op deliberately: that sends it down the
 * push path, where an undecodable payload is already dead-lettered rather than left at the head of
 * the queue blocking everything behind it. Routing it to the photo dispatcher instead would ask that
 * code to have an opinion about an op it has never heard of.
 */
fun dev.pocketledger.app.data.local.entity.OutboxEntity.isLedgerOp(): Boolean = SyncOp.fromWire(op)?.isLedgerOp ?: true

/**
 * The op bodies phase 3 writes.
 *
 * §3.4: *"Every op payload carries the entity `id` (client-generated UUID) and a `client_ts`. The
 * server is idempotent on `id` for `upsert_*` and on `(id, status)` for `delete_*`."* Both fields
 * are therefore on every payload below, and `id` is always the value already sitting in the row's
 * primary key — the same UUID this device generated, never a second one.
 *
 * `client_ts` is a UTC instant, ISO-8601 with `Z` (§14). It is stamped when the merchant tapped
 * save, not when the op is eventually pushed: §7.5's clock-skew check compares it against server
 * time, and re-stamping at push would hide exactly the wrong clock it is meant to catch.
 *
 * These are serialised into `outbox.payload_json` at write time and sent verbatim by phase 4. That
 * is deliberate — an op is a record of what the merchant did, so it must not be rebuilt later from
 * a row that has since been edited or deleted.
 *
 * The interface itself is **not** `@Serializable`. Annotating a sealed hierarchy would make
 * kotlinx-serialization write a class discriminator into every payload, and §3.4 already carries
 * the op name in `outbox.op` and on the wire. `OutboxWriter` encodes the concrete type, which also
 * makes the op name and the payload shape impossible to pair up wrongly.
 *
 * **No nullable field here carries a Kotlin default**, which is the same contract phase 2 wrote the
 * fingerprint DTOs under: the shared `Json` is configured `encodeDefaults = false`, so a property
 * with a default is dropped from the payload and one without is always written. Every optional
 * column — `city`, `phone_e164`, `note`, `note_source`, `supersedes_id` — therefore appears as an
 * explicit `null` rather than going missing. That matters because clearing a field and never having
 * set one are different intentions, and an absent key cannot express the first: a merchant deleting
 * a customer's phone number must not have that op read as "leave it alone".
 */
sealed interface OutboxPayload {
    val id: String
    val clientTs: String
}

@Serializable
data class UpsertShopPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
    val name: String,
    val city: String?,
    val status: String,
) : OutboxPayload

@Serializable
data class UpsertCustomerPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
    @SerialName("shop_id") val shopId: String,
    val name: String,
    @SerialName("phone_e164") val phoneE164: String?,
    val status: String,
) : OutboxPayload

@Serializable
data class UpsertEntryPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
    @SerialName("customer_id") val customerId: String,
    /** §6: the server asserts this equals the customer's shop and rejects a mismatch. */
    @SerialName("shop_id") val shopId: String,
    val direction: String,
    @SerialName("amount_paise") val amountPaise: Long,
    /** `yyyy-MM-dd`, never an instant (§14). */
    @SerialName("entry_date") val entryDate: String,
    val note: String?,
    @SerialName("note_source") val noteSource: String?,
    val kind: String,
    /** §7.1's edit chain. Set only on the replacement row an edit creates. */
    @SerialName("supersedes_id") val supersedesId: String?,
) : OutboxPayload

/** §7.1 `delete`: `UPDATE SET status='deleted'`. Invariant 3 — the row is retained forever. */
@Serializable
data class DeleteCustomerPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
) : OutboxPayload

@Serializable
data class DeleteEntryPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
) : OutboxPayload

/** §7.1 `edit`, first half: `UPDATE old SET status='superseded'`. The replacement rides an `upsert_entry`. */
@Serializable
data class SupersedeEntryPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
) : OutboxPayload

/**
 * §3.4's `upsert_account_profile` — `owner_name` and `locale`, and nothing else.
 *
 * [id] is the `account_id`. Unlike every other payload here it names a row the merchant did not
 * create, which is why the server checks it against the bearer rather than trusting it.
 *
 * **Both fields are always written, never omitted**, and that is a deliberate narrowing of what the
 * contract permits. The server distinguishes an absent key ("leave alone") from an explicit null
 * ("clear it"), because `owner_name` is nullable in §2 and both are real intentions — but
 * kotlinx-serialization cannot express that distinction: with `encodeDefaults = false` a property
 * whose value equals its default is dropped, so a `null` default and a deliberate `null` would go
 * on the wire identically. Writing both fields every time removes the question. This device holds
 * the authoritative copy of both values (I3: one active device, so there is no second writer to
 * race), so a full profile upsert is never a guess.
 *
 * This is the client half of the profile-sync design. `PATCH /v1/account` exists in §3.4
 * and is deliberately not implemented: a settings edit made with no signal has to survive, and the
 * outbox is the only machinery in the app that makes that true.
 */

@Serializable
data class UpsertAccountProfilePayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
    @SerialName("owner_name") val ownerName: String?,
    val locale: String?,
) : OutboxPayload

/**
 * §9's `upload_photo`, and the one payload here that is **not** an op body on the `/sync/push` wire.
 *
 * By design: §9's *"the same durable outbox"* is about the queue and its
 * retry discipline, not about the transport. The bytes go to `POST /v1/photos`; this row is a
 * **pointer** — the slot, the shop, and where the staged file sits — so the queue keeps its
 * ordering, its backoff and its survival across an app kill without ever carrying 200 KB of base64
 * through a batch of a hundred ops on a 2G connection.
 *
 * [localPath] is a `filesDir/pending_photos/` file. It is read at upload time and deleted only once
 * the server confirms (§9), so a retry re-reads the same bytes and a crash costs at worst one
 * orphaned file.
 */
@Serializable
data class UploadPhotoPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
    val slot: String,
    /** Null for the `owner` slot, which hangs off the account (§2, §9). */
    @SerialName("shop_id") val shopId: String?,
    @SerialName("local_path") val localPath: String,
    @SerialName("content_type") val contentType: String,
) : OutboxPayload

/** §9's `delete_photo` → `DELETE /v1/photos/{id}`. Invariant 3: the server keeps the row. */
@Serializable
data class DeletePhotoPayload(
    override val id: String,
    @SerialName("client_ts") override val clientTs: String,
) : OutboxPayload
