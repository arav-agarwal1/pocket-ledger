package dev.pocketledger.app.data.local.dao

import androidx.paging.PagingSource
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.LocalDate

/**
 * `docs/SPEC.md` §7.1's mutations, §7.2's balance and §7.4's period totals.
 *
 * Nothing here deletes a row. Invariant 3 and §7.1 together mean an entry only ever changes status:
 * `active` to `deleted` on a removal, `active` to `superseded` on an edit, and the replacement
 * arrives as a new row with its own client-generated UUID. There is no `@Delete` on this DAO and
 * there must never be one.
 */
@Dao
interface EntryDao {
    /**
     * The customer's ledger, newest first.
     *
     * Three statuses, three behaviours, and they are not the same thing:
     *
     * - `active` rows are the khata. Always shown.
     * - `deleted` rows are shown by default, behind `entry_show_removed` / `entry_hide_removed`,
     *   and badged `entry_deleted_label`. Invariant 3 keeps them on disk and D3 is why they stay
     *   visible — a ledger where records vanish is not trusted.
     * - `superseded` rows are not mixed into this ledger list. §7.1's replacement carries
     *   `supersedes_id` and is what the merchant sees here, badged `entry_edited_label`; the
     *   dedicated history query exposes the whole chain without presenting it as multiple money
     *   movements.
     *
     * Ordering is `entry_date` then `client_created_at` (D7): when the money moved, then when it
     * was recorded. Two entries on the same day have no order in the ledger, so the recording
     * instant is the only stable tie-break — without it the list reshuffles between reads.
     */
    @Query(
        """
        SELECT * FROM entry
        WHERE customer_id = :customerId
          AND (status = 'active' OR (:includeRemoved = 1 AND status = 'deleted'))
        ORDER BY entry_date DESC, client_created_at DESC, id DESC
        """,
    )
    fun pageForCustomer(
        customerId: String,
        includeRemoved: Boolean,
    ): PagingSource<Int, EntryEntity>

    @Query(
        """
        SELECT COUNT(*) FROM entry
        WHERE customer_id = :customerId
          AND (status = 'active' OR (:includeRemoved = 1 AND status = 'deleted'))
        """,
    )
    fun observeVisibleCount(
        customerId: String,
        includeRemoved: Boolean,
    ): Flow<Int>

    /**
     * The instant the merchant reached the tenth ordinary entry across every shop.
     *
     * Superseded rows are previous values of the same edit, not another submission. Deleted rows
     * still count because that entry really was submitted before it was removed.
     */
    @Query(
        """
        SELECT client_created_at FROM entry
        WHERE kind = 'normal' AND status != 'superseded'
        ORDER BY client_created_at ASC, id ASC
        LIMIT 1 OFFSET 9
        """,
    )
    suspend fun tenthEntryAt(): Instant?

    /** §7.2, for one customer, verbatim. */
    @Query(
        """
        SELECT COALESCE(SUM(CASE WHEN direction = 'given' THEN amount_paise ELSE -amount_paise END), 0)
        FROM entry WHERE customer_id = :customerId AND status = 'active'
        """,
    )
    fun observeBalance(customerId: String): Flow<Long>

    /**
     * §7.3's input for one customer, ordered as the FIFO match requires: by `entry_date`, with
     * `client_created_at` breaking ties so the same data always produces the same figure.
     */
    @Query(
        """
        SELECT customer_id, entry_date, direction, amount_paise FROM entry
        WHERE customer_id = :customerId AND status = 'active'
        ORDER BY entry_date ASC, client_created_at ASC
        """,
    )
    fun observeRepaymentRows(customerId: String): Flow<List<RepaymentRow>>

    /**
     * §7.3's input for a whole shop. Matching is per customer — FIFO across two customers would pay
     * one man's debt with another man's money — so the caller groups by [RepaymentRow.customerId]
     * before matching.
     */
    @Query(
        """
        SELECT e.customer_id, e.entry_date, e.direction, e.amount_paise FROM entry e
        INNER JOIN customer c ON c.id = e.customer_id AND c.status = 'active'
        WHERE e.shop_id = :shopId AND e.status = 'active'
        ORDER BY e.entry_date ASC, e.client_created_at ASC
        """,
    )
    fun observeShopRepaymentRows(shopId: String): Flow<List<RepaymentRow>>

    /**
     * §7.4's given and received for a period. Both bounds inclusive, both on `entry_date` and never
     * on `created_at`.
     */
    @Query(
        """
        SELECT COALESCE(SUM(CASE WHEN direction = 'given'    THEN amount_paise ELSE 0 END), 0) AS given_paise,
               COALESCE(SUM(CASE WHEN direction = 'received' THEN amount_paise ELSE 0 END), 0) AS received_paise
        FROM entry e
        INNER JOIN customer c ON c.id = e.customer_id AND c.status = 'active'
        WHERE e.shop_id = :shopId AND e.status = 'active' AND e.entry_date BETWEEN :from AND :to
        """,
    )
    fun observePeriodTotals(
        shopId: String,
        from: LocalDate,
        to: LocalDate,
    ): Flow<PeriodTotalsRow>

    /** §7.5: *"at most one per customer"*. Checked before an opening balance is written, not after. */
    @Query(
        """
        SELECT COUNT(*) FROM entry
        WHERE customer_id = :customerId AND kind = 'opening_balance' AND status != 'deleted'
        """,
    )
    suspend fun countOpeningBalances(customerId: String): Int

    @Query("SELECT * FROM entry WHERE id = :entryId")
    suspend fun find(entryId: String): EntryEntity?

    /**
     * §7.1's immutable edit chain, newest row first.
     *
     * The recursive step follows `supersedes_id` backwards. It never includes an unrelated
     * superseded row, and returning the current row in the same list lets the history screen show
     * old and new values together without constructing a second source of truth.
     */
    @Query(
        """
        WITH RECURSIVE edit_history(id, supersedes_id, depth) AS (
            SELECT id, supersedes_id, 0 FROM entry WHERE id = :entryId
            UNION ALL
            SELECT e.id, e.supersedes_id, newer.depth + 1 FROM entry e
            INNER JOIN edit_history newer ON e.id = newer.supersedes_id
        )
        SELECT e.* FROM entry e
        INNER JOIN edit_history history ON e.id = history.id
        ORDER BY history.depth ASC
        """,
    )
    fun observeEditHistory(entryId: String): Flow<List<EntryEntity>>

    /**
     * Every row against this customer, whatever its status, oldest first.
     *
     * Unfiltered on purpose. §8.1's statement excludes `superseded` and `deleted` and §8.3's export
     * includes them, so the filter belongs to the caller — one query with the rule stated twice at
     * the two call sites beats two queries whose difference has to be inferred.
     */
    @Query(
        """
        SELECT * FROM entry WHERE customer_id = :customerId
        ORDER BY entry_date ASC, client_created_at ASC
        """,
    )
    suspend fun allForCustomer(customerId: String): List<EntryEntity>

    /** The same, for a whole shop — §8.3's export walks a shop at a time. */
    @Query(
        """
        SELECT * FROM entry WHERE shop_id = :shopId
        ORDER BY entry_date ASC, client_created_at ASC
        """,
    )
    suspend fun allForShop(shopId: String): List<EntryEntity>

    @Upsert
    suspend fun upsert(entry: EntryEntity)

    /** A page of `/sync/pull`. Merges, never replaces — see [CustomerDao.upsertAll]. */
    @Upsert
    suspend fun upsertAll(entries: List<EntryEntity>)

    /** §7.1's `delete` and the first half of its `edit`. Never a row removal. */
    @Query("UPDATE entry SET status = :status WHERE id = :entryId")
    suspend fun setStatus(
        entryId: String,
        status: RecordStatus,
    )
}

/**
 * §7.3's three fields, plus the customer to group by when matching a whole shop.
 *
 * `customer_id` is selected by the single-customer query too, where it is the same value on every
 * row. One row type for both queries is worth a redundant column: the alternative is two shapes
 * that must stay in step, and §7.3's match is the one calculation in the app that is silently wrong
 * rather than visibly broken if its input differs between call sites.
 */
data class RepaymentRow(
    @ColumnInfo(name = "customer_id") val customerId: String,
    @ColumnInfo(name = "entry_date") val entryDate: LocalDate,
    val direction: Direction,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
)

/** §7.4's two sums. Outstanding change is derived from them, never stored. */
data class PeriodTotalsRow(
    @ColumnInfo(name = "given_paise") val givenPaise: Long,
    @ColumnInfo(name = "received_paise") val receivedPaise: Long,
)
