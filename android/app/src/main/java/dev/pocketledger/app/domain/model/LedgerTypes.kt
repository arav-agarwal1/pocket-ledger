package dev.pocketledger.app.domain.model

/*
 * The four enumerated columns `docs/SPEC.md` §2 puts on `entry`, `customer` and `shop`, with their
 * wire values attached.
 *
 * The wire value is the only representation that crosses a boundary: it is what MySQL stores, what
 * `/sync/push` sends, and what SQLite holds locally. Room's converters and the outbox payloads both
 * read [wire] rather than [Enum.name], so a rename here can never silently change the protocol.
 */

/** §7.2. `given` counts positive — the customer owes the merchant. */
enum class Direction(
    val wire: String,
) {
    GIVEN("given"),
    RECEIVED("received"),
    ;

    /** §7.1's `reverse`: an opposite-direction row of the same amount, both left `active`. */
    fun opposite(): Direction = if (this == GIVEN) RECEIVED else GIVEN

    companion object {
        fun fromWire(wire: String): Direction =
            entries.firstOrNull { it.wire == wire }
                ?: error("unknown direction: $wire")
    }
}

/** §7.5: an opening balance is `kind='opening_balance'`, `direction='given'`, at most one per customer. */
enum class EntryKind(
    val wire: String,
) {
    NORMAL("normal"),
    OPENING_BALANCE("opening_balance"),
    ;

    companion object {
        fun fromWire(wire: String): EntryKind =
            entries.firstOrNull { it.wire == wire }
                ?: error("unknown kind: $wire")
    }
}

/**
 * Invariant 3: nothing is ever hard-deleted. A row leaves the merchant's view by changing status,
 * and stays on disk — which is what gives §8.3's export a full record and §7.1's edit chain a
 * trail.
 *
 * [SUPERSEDED] exists only on `entry`; `shop` and `customer` use [ACTIVE] and [DELETED] alone.
 * Modelling one enum for all three matches §2, where the two column definitions differ only in
 * which members they permit.
 */
enum class RecordStatus(
    val wire: String,
) {
    ACTIVE("active"),
    SUPERSEDED("superseded"),
    DELETED("deleted"),
    ;

    companion object {
        fun fromWire(wire: String): RecordStatus =
            entries.firstOrNull { it.wire == wire }
                ?: error("unknown status: $wire")
    }
}

/** §10's `entry_created` logs `note_source`; D10 is why the note exists at all. */
enum class NoteSource(
    val wire: String,
) {
    TYPED("typed"),
    VOICE("voice"),
    ;

    companion object {
        fun fromWire(wire: String): NoteSource =
            entries.firstOrNull { it.wire == wire }
                ?: error("unknown note source: $wire")
    }
}
