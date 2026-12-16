package dev.pocketledger.app.data.repo

import androidx.paging.Pager
import androidx.paging.PagingData
import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.outbox.DeleteEntryPayload
import dev.pocketledger.app.data.local.outbox.SupersedeEntryPayload
import dev.pocketledger.app.domain.RepaymentEntry
import dev.pocketledger.app.domain.averageRepaymentDays
import dev.pocketledger.app.domain.matchRepayments
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.NoteSource
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.domain.newId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §7.1's four mutations, and nothing else touches an `entry` row.
 *
 * ```
 * create:    INSERT status='active'
 * edit:      UPDATE old SET status='superseded'
 *            INSERT new (status='active', supersedes_id=old.id)
 * delete:    UPDATE SET status='deleted'      -- row retained forever
 * reverse:   INSERT opposite-direction row, same amount, both remain 'active'
 * ```
 *
 * Every one of them is a status change or an insert. Nothing is removed (invariant 3), and every
 * new row carries a client-generated UUID (invariant 4) so a retried push cannot duplicate it.
 */
@Singleton
class EntryRepository
    @Inject
    constructor(
        private val entryDao: EntryDao,
        private val customerDao: CustomerDao,
        private val ledger: LedgerWriter,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
    ) {
        fun pageEntries(
            customerId: String,
            includeRemoved: Boolean = true,
        ): Flow<PagingData<EntryEntity>> =
            Pager(config = LedgerPaging.config) {
                entryDao.pageForCustomer(customerId, includeRemoved)
            }.flow

        fun observeVisibleEntryCount(
            customerId: String,
            includeRemoved: Boolean = true,
        ): Flow<Int> = entryDao.observeVisibleCount(customerId, includeRemoved)

        fun observeEditHistory(entryId: String): Flow<List<EntryEntity>> = entryDao.observeEditHistory(entryId)

        fun observeBalance(customerId: String): Flow<Long> = entryDao.observeBalance(customerId)

        /**
         * §7.3's figure for one customer, or `null` when it must be hidden.
         *
         * Computed here on the device rather than server-side on pull (§7.3). `null` means hide the row; it never means zero.
         */
        fun observeAverageRepaymentDays(customerId: String): Flow<Int?> =
            entryDao.observeRepaymentRows(customerId).map { rows ->
                averageRepaymentDays(
                    matchRepayments(rows.map { RepaymentEntry(it.entryDate, it.direction, it.amountPaise) }),
                )
            }

        /** §7.1 `create`. [kind] is [EntryKind.OPENING_BALANCE] only from the customer form (§7.5). */
        suspend fun create(
            customerId: String,
            direction: Direction,
            amountPaise: Long,
            entryDate: LocalDate,
            note: String?,
            noteSource: NoteSource?,
            kind: EntryKind = EntryKind.NORMAL,
        ): String? {
            val customer = customerDao.find(customerId) ?: return null
            val now = Instant.now(clock)
            val entry =
                EntryEntity(
                    id = newId(),
                    customerId = customerId,
                    // §6's referential rule: taken from the customer, never from the caller.
                    shopId = customer.shopId,
                    direction = direction,
                    amountPaise = amountPaise,
                    entryDate = entryDate,
                    note = note?.trim()?.takeIf { it.isNotEmpty() },
                    noteSource = noteSource,
                    kind = kind,
                    clientCreatedAt = now,
                )
            ledger.transaction {
                entryDao.upsert(entry)
                enqueue(entry.toUpsertPayload(now))
            }
            if (kind == EntryKind.NORMAL) {
                events.emitBestEffort(
                    name = "entry_created",
                    props =
                        mapOf(
                            "direction" to direction.wire,
                            "has_note" to !entry.note.isNullOrBlank(),
                            "note_source" to noteSource?.wire,
                            "backdated_days" to
                                ChronoUnit.DAYS
                                    .between(entryDate, LocalDate.now(clock))
                                    .coerceAtLeast(0),
                        ),
                    shopId = customer.shopId,
                )
            }
            return entry.id
        }

        /**
         * §7.1 `edit`. The old row is superseded and a **new** row replaces it, carrying a new UUID
         * and `supersedes_id` pointing back.
         *
         * An edit is not an update. D3's audit trail is the reason: the ledger keeps what the merchant
         * first wrote alongside what he corrected it to, which is what settles a dispute about whether
         * a figure was changed after the fact.
         *
         * **The two ops are enqueued supersede-first.** Both rows exist on the server either way and
         * §6 applies a batch in one transaction, so within a batch the order is invisible. It matters
         * at a batch boundary: 100 ops is the cap, and if the split falls between these two, superseding
         * first leaves the entry briefly missing while upserting first leaves the same money counted
         * twice. A balance that is briefly short is a bad moment; a balance that is briefly doubled is a
         * merchant who thinks he is owed money he is not.
         */
        suspend fun edit(
            entryId: String,
            direction: Direction,
            amountPaise: Long,
            entryDate: LocalDate,
            note: String?,
            noteSource: NoteSource?,
        ): String? {
            val old = entryDao.find(entryId) ?: return null
            val now = Instant.now(clock)
            val replacement =
                old.copy(
                    id = newId(),
                    direction = direction,
                    amountPaise = amountPaise,
                    entryDate = entryDate,
                    note = note?.trim()?.takeIf { it.isNotEmpty() },
                    noteSource = noteSource,
                    status = RecordStatus.ACTIVE,
                    supersedesId = old.id,
                    // The replacement is a new row: its version and server timestamps start empty and
                    // are filled by the next pull, not inherited from the row it replaces.
                    version = 0,
                    clientCreatedAt = now,
                    createdAt = null,
                    updatedAt = null,
                )

            ledger.transaction {
                entryDao.setStatus(old.id, RecordStatus.SUPERSEDED)
                enqueue(SupersedeEntryPayload(id = old.id, clientTs = now.toString()))

                entryDao.upsert(replacement)
                enqueue(replacement.toUpsertPayload(now))
            }
            events.emitBestEffort("entry_edited", shopId = old.shopId)
            return replacement.id
        }

        /** §7.1 `delete`: status only. `entry_delete_confirm` promises exactly this. */
        suspend fun delete(entryId: String) {
            val entry = entryDao.find(entryId) ?: return
            val now = Instant.now(clock)
            ledger.transaction {
                entryDao.setStatus(entryId, RecordStatus.DELETED)
                enqueue(DeleteEntryPayload(id = entryId, clientTs = now.toString()))
            }
            events.emitBestEffort("entry_deleted", shopId = entry.shopId)
        }

        /**
         * §7.1 `reverse`: *"INSERT opposite-direction row, same amount, both remain 'active'"*.
         *
         * A reversal is not a deletion and not an edit — it is a second, real movement of money that
         * cancels the first, and both stay on the khata because both happened as far as the ledger is
         * concerned. It needs no new op: the new row is an ordinary `upsert_entry`.
         *
         * The reversal is dated today rather than inheriting the original's `entry_date`. §7.4's
         * periods run on `entry_date`, and backdating the correction into a closed week would silently
         * restate a summary the merchant has already read.
         */
        suspend fun reverse(entryId: String): String? {
            val original = entryDao.find(entryId) ?: return null
            val now = Instant.now(clock)
            val reversal =
                original.copy(
                    id = newId(),
                    direction = original.direction.opposite(),
                    entryDate = LocalDate.now(clock),
                    // A reversal is its own entry, not an edit of the original.
                    supersedesId = null,
                    // §7.5 allows one opening balance per customer; a reversal of one is a normal entry.
                    kind = EntryKind.NORMAL,
                    status = RecordStatus.ACTIVE,
                    version = 0,
                    clientCreatedAt = now,
                    createdAt = null,
                    updatedAt = null,
                )
            ledger.transaction {
                entryDao.upsert(reversal)
                enqueue(reversal.toUpsertPayload(now))
            }
            events.emitBestEffort("entry_reversed", shopId = original.shopId)
            return reversal.id
        }
    }
