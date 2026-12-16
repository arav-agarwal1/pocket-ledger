package dev.pocketledger.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.NoteSource
import dev.pocketledger.app.domain.model.RecordStatus
import java.time.Instant
import java.time.LocalDate

/*
 * The mirrored half of `docs/SPEC.md` §2's "Local SQLite (Room)" block: *"Mirror the server tables"*.
 *
 * Invariant 12 is what these are for. Every ledger row is owned by an `account_id` and lives on the
 * server; local SQLite is a mirror for speed and offline use, never the only copy — and D1 makes
 * that mirror the source of truth for the UI, so the app never blocks on network to draw a screen.
 * Nothing here is a cache in the sense of being disposable; it is the merchant's khata, and losing
 * it is only survivable because the server has the same rows.
 *
 * **Three columns behave differently to their MySQL counterparts and every one of them is
 * deliberate.**
 *
 * 1. **Primary keys are client-generated UUIDs** (invariant 4, D4). Every `id` here is a
 *    `uuid4()` written by this device at the moment the merchant tapped save, offline, with no
 *    server involved. The server dedupes `/sync/push` on exactly these values, so a retried push
 *    cannot duplicate a row — which D4 calls the defect that destroys trust faster than any other.
 *    No mirrored entity may ever take an autoincrement key: it would be a different number on every
 *    device and idempotency would have nothing to key on.
 * 2. **`created_at` and `updated_at` are nullable.** §2 declares both `NOT NULL DEFAULT
 *    CURRENT_TIMESTAMP` because the server assigns them (invariant 8: `created_at` is
 *    server-assigned and immutable). A row this device wrote thirty seconds ago while offline has
 *    no server timestamp yet and will not have one until `/sync/pull` returns it. Inventing a local
 *    value would be inventing the field the invariant protects. `entry.client_created_at` is the
 *    non-null client-side timestamp and is what the app orders by.
 * 3. **There are no foreign-key constraints.** §6 puts referential validation on the server, where
 *    a bad `shop_id` is rejected with `validation_failed` and a missing parent with
 *    `missing_parent`. Locally a constraint would only fire during a `/sync/pull` that delivered a
 *    child before its parent, and its effect would be to throw away a row the server had already
 *    accepted. The indexes §2 declares are all here; the constraints are not.
 */

/**
 * §2's `account`, minus nothing. One row — this device's merchant.
 *
 * Held locally so the app knows whose khata it is with no network. `status` is stored as its raw
 * wire value rather than through [RecordStatus]: §2's account enum is
 * `active | pending_delete | deleted`, which is a different set from the ledger's, and collapsing
 * them into one Kotlin enum would put `superseded` on an account and `pending_delete` on an entry.
 */
@Entity(tableName = "account")
data class AccountEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "referral_code") val referralCode: String,
    @ColumnInfo(name = "referred_by") val referredBy: String? = null,
    @ColumnInfo(name = "phone_e164") val phoneE164: String? = null,
    @ColumnInfo(name = "phone_verified_at") val phoneVerifiedAt: Instant? = null,
    @ColumnInfo(name = "owner_name") val ownerName: String? = null,
    /** Invariant 9. Persisted here and to `app_state`; nothing auto-switches on the device locale. */
    val locale: String = "en",
    val status: String = "active",
    @ColumnInfo(name = "delete_requested_at") val deleteRequestedAt: Instant? = null,
    @ColumnInfo(name = "created_at") val createdAt: Instant? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant? = null,
)

/** §2's `shop`. Created locally with an empty name, then renamed during onboarding. */
@Entity(
    tableName = "shop",
    indices = [Index(value = ["account_id", "status"])],
)
data class ShopEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    val name: String,
    val city: String? = null,
    val status: RecordStatus = RecordStatus.ACTIVE,
    /** §6: bumped by the server on every accepted write, and read back by `/sync/pull`. */
    val version: Long = 0,
    @ColumnInfo(name = "created_at") val createdAt: Instant? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant? = null,
)

/** §2's `customer`. Invariant 3: removing one sets `status = 'deleted'` and keeps every entry. */
@Entity(
    tableName = "customer",
    indices = [Index(value = ["shop_id", "status"])],
)
data class CustomerEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "shop_id") val shopId: String,
    val name: String,
    /** E.164, or null. §7.6 suffix-matches the last four digits of this. */
    @ColumnInfo(name = "phone_e164") val phoneE164: String? = null,
    val status: RecordStatus = RecordStatus.ACTIVE,
    val version: Long = 0,
    @ColumnInfo(name = "created_at") val createdAt: Instant? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant? = null,
)

/**
 * §2's `entry` — the ledger row itself.
 *
 * [amountPaise] is integer paise (invariant 10, D6): no float, no decimal in transit, and no string
 * concatenation anywhere between here and the screen.
 *
 * [entryDate] and [clientCreatedAt] are the two halves of D7, and they answer different questions.
 * [entryDate] is when the money moved — client-declared, editable, backdatable (D8), a bare
 * calendar date. [clientCreatedAt] is when this device recorded it — a UTC instant, never edited,
 * and the tie-break that orders two entries sharing a date.
 *
 * [shopId] is denormalised for §2's `idx_shop_date` and `idx_shop_version`, and §6 is explicit that
 * it must never disagree with the customer's shop: the server asserts
 * `entry.shop_id == customer.shop_id` and rejects a mismatch with `validation_failed`. The
 * repository takes it from the customer row rather than from the caller for that reason.
 */
@Entity(
    tableName = "entry",
    indices = [
        Index(value = ["customer_id", "status"]),
        Index(value = ["shop_id", "entry_date"]),
        Index(value = ["shop_id", "version"]),
    ],
)
data class EntryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "customer_id") val customerId: String,
    @ColumnInfo(name = "shop_id") val shopId: String,
    val direction: Direction,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "entry_date") val entryDate: LocalDate,
    val note: String? = null,
    @ColumnInfo(name = "note_source") val noteSource: NoteSource? = null,
    /** §7.5: at most one `opening_balance` per customer, and it is always `given`. */
    val kind: EntryKind = EntryKind.NORMAL,
    val status: RecordStatus = RecordStatus.ACTIVE,
    /** §7.1's edit chain: the row this one replaced. Null on everything but an edit's replacement. */
    @ColumnInfo(name = "supersedes_id") val supersedesId: String? = null,
    val version: Long = 0,
    @ColumnInfo(name = "client_created_at") val clientCreatedAt: Instant,
    @ColumnInfo(name = "created_at") val createdAt: Instant? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant? = null,
)

/**
 * §2's `photo`, with §9's storage rule applied to the client side.
 *
 * The server column is a `MEDIUMBLOB`; here it is a path. §9 stages pending bytes in
 * `filesDir/pending_photos/` and caches fetched ones locally, so the bytes belong on the filesystem
 * and the row belongs in SQLite. Holding up to 200 KB per photo inside the database would put every
 * blob in the same file the ledger lives in, and Room reads a row whole.
 *
 * Phase 8 owns photos. This table exists at version 1 so that phase writes rows rather than a
 * migration.
 */
@Entity(
    tableName = "photo",
    indices = [Index(value = ["account_id", "slot", "status"])],
)
data class PhotoEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "shop_id") val shopId: String? = null,
    /** `owner` / `nameboard` / `inside` / `inventory` — §9's slots. */
    val slot: String,
    @ColumnInfo(name = "storage_kind") val storageKind: String = "inline",
    @ColumnInfo(name = "content_type") val contentType: String = "image/jpeg",
    @ColumnInfo(name = "byte_size") val byteSize: Int,
    val status: RecordStatus = RecordStatus.ACTIVE,
    /** Where the bytes actually are on this device, or null if they have not been fetched yet. */
    @ColumnInfo(name = "local_path") val localPath: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Instant? = null,
)
