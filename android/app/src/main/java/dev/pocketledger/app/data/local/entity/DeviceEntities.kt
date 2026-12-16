package dev.pocketledger.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant

/*
 * The local-only half of `docs/SPEC.md` §2's Room block, plus the event queue.
 *
 * Invariant 12 names four tables as device mechanics — `outbox`, `sync_state`, `nudge_state` and
 * `app_state` — and says they are *correctly lost on a device change*. That is the line these sit
 * on: none of them syncs, none of them is part of what comes back when a merchant signs in on a new
 * phone, and none of them may ever be the only home of something the merchant would miss.
 *
 * `app_event` is a queue rather than a mirror. §10 has it drained to `POST /v1/events`, best-effort,
 * dropped after three attempts and never surfaced to the merchant, so a lost row is a lost
 * analytics event and nothing else.
 */

/**
 * §2's `outbox`, and D5's ordering guarantee made physical.
 *
 * > Ops are sent in outbox insertion order and applied by the server in the order received, inside
 * > one transaction per batch. This matters because a merchant working offline creates a customer
 * > and then an entry against it — applying the entry first violates the foreign key. The client
 * > must never reorder or parallelise a batch.
 *
 * [id] is the only autoincrement key in the app that matters, and it is what "insertion order"
 * means: a monotonic local sequence, assigned by SQLite, that no later sort can reconstruct from
 * timestamps. Two ops written in the same millisecond still have an order, and it is this one.
 * `ORDER BY id` is therefore the only correct way to read this table.
 *
 * **Phase 3 writes this table and nothing reads it.** The pusher, the backoff, the batching and
 * `attempts` all belong to phase 4; [attempts] and [nextRetryAt] exist at version 1 so that phase
 * adds a reader rather than a migration.
 */
@Entity(tableName = "outbox")
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** One of §3.4's nine op names. Complete for v1; no others exist. */
    val op: String,
    /** The op body, already serialised. Carries the entity `id` and a `client_ts` (§3.4). */
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    val attempts: Int = 0,
    /** Epoch millis. §6's backoff ladder writes this; phase 3 leaves it at 0, meaning "send now". */
    @ColumnInfo(name = "next_retry_at") val nextRetryAt: Long = 0,
    /** Epoch millis. Diagnostic only — [id] is what orders the queue, never this. */
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** §6's pull cursor: *"The client stores the highest version seen in `sync_state`."* Phase 4. */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey @ColumnInfo(name = "shop_id") val shopId: String,
    @ColumnInfo(name = "last_version") val lastVersion: Long = 0,
)

/** §13's nudge engine state. *"The server is not involved."* Phase 9. */
@Entity(tableName = "nudge_state")
data class NudgeStateEntity(
    @PrimaryKey val key: String,
    @ColumnInfo(name = "last_shown_at") val lastShownAt: Long? = null,
    @ColumnInfo(name = "shown_count") val shownCount: Int = 0,
)

/**
 * §2: *"`app_state` holds `locale`, `active_shop_id`, `onboarding_complete`,
 * `clock_warning_shown_at`."*
 *
 * Phase 3 uses `active_shop_id`. The other three belong to phases 7, 7 and 4.
 */
@Entity(tableName = "app_state")
data class AppStateEntity(
    @PrimaryKey val key: String,
    val value: String?,
)

/**
 * §10's event queue, held locally until sync drains it.
 *
 * This is the one table with an autoincrement key that is not the outbox, and it is exempt from
 * invariant 4 for a concrete reason: §2 gives the server's `app_event.id` a `BIGINT AUTO_INCREMENT`
 * assigned server-side, and `POST /v1/events` takes a list of events with no client id in the
 * contract. There is nothing for the server to dedupe on, which is exactly why §10 makes the whole
 * pipeline best-effort — an event may be sent twice or not at all, and neither is a defect.
 *
 * Phase 9 owns this. It exists at version 1 so that phase writes rows rather than a migration.
 */
@Entity(tableName = "app_event")
data class AppEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "account_id") val accountId: String? = null,
    @ColumnInfo(name = "shop_id") val shopId: String? = null,
    /** One of §10's names. *"Anything not listed does not get logged."* */
    val name: String,
    /** A flat JSON object, per §10. */
    val props: String? = null,
    @ColumnInfo(name = "app_version") val appVersion: String? = null,
    @ColumnInfo(name = "client_ts") val clientTs: Instant,
    /** §10: dropped after 3 attempts, and never surfaced to the merchant. */
    val attempts: Int = 0,
)
