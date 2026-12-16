package dev.pocketledger.app.data.local.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.flow.Flow

/**
 * `docs/SPEC.md` §7.2's balance query, §7.6's search and P7's ordering.
 *
 * The balance is computed in SQL rather than in Kotlin because §7.2 is a `SUM` over every active
 * entry a customer has ever had, and the khata screen needs one per customer on every frame. Doing
 * it in the database is the difference between one query and N.
 */
@Dao
interface CustomerDao {
    /**
     * §7.2's sum, per customer, with P7's ordering applied.
     *
     * ```sql
     * SUM(CASE WHEN direction='given' THEN amount_paise ELSE -amount_paise END) WHERE status='active'
     * ```
     *
     * `LEFT JOIN` keeps a customer with no entries in the list — a merchant who has just added
     * someone must see them — and `COALESCE` turns their null sum into a settled zero.
     *
     * The `ORDER BY` is P7 and §7.2 together: `balance_paise = 0` evaluates to 1 for a settled
     * customer and 0 for everyone else, so settled rows sort last while staying visible; the rest
     * sort by what they owe, descending. Name breaks ties so the list does not reshuffle between
     * two customers on the same amount.
     */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'active'
        GROUP BY c.id
        ORDER BY (balance_paise = 0) ASC, balance_paise DESC, c.name ASC, c.id ASC
        """,
    )
    fun pageBalances(shopId: String): PagingSource<Int, CustomerBalanceRow>

    /*
     * §7.7's four other orderings.
     *
     * Written out rather than assembled, because a `PagingSource` needs SQL Room can verify at
     * compile time and an `ORDER BY` built from a string is the one place a typo becomes a runtime
     * crash on a merchant's phone. `CustomerRepository` picks between them; nothing else may.
     *
     * Every one of them ends `c.name ASC, c.id ASC`. Without a total order the list reshuffles
     * between two rows the ordering cannot separate — two customers added the same second, two
     * with no activity at all — and a list that moves while it is being read is worse than one
     * ordered wrongly.
     *
     * Settled-last appears only in [pageBalances]. Under these four the merchant has named the
     * question he is asking, and a settled customer sorting away from where his name or his date
     * puts him would be answering a different one.
     */

    /** A–Z. `COLLATE NOCASE` so `anil` and `Anil` interleave rather than forming two blocks. */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'active'
        GROUP BY c.id
        ORDER BY c.name COLLATE NOCASE ASC, c.id ASC
        """,
    )
    fun pageByName(shopId: String): PagingSource<Int, CustomerBalanceRow>

    /**
     * Most recent activity first.
     *
     * `COALESCE(MAX(entry_date), substr(created_at, 1, 10))` is
     * `CustomerBalanceRow.lastActivityDate` expressed in SQL — the same fallback the row already
     * prints under the name, so the list orders by very nearly the date the merchant is reading.
     * A row with neither sorts last under both activity orderings: `NULL` is not "very old", it is
     * "nothing to say", and putting it at the top of "oldest first" would answer the question
     * wrongly in the loudest position.
     *
     * Both columns are `yyyy-MM-dd`-prefixed TEXT (see `Converters`), and §14's two formats sort
     * lexicographically in the order they sort chronologically, which is what makes comparing them
     * as strings correct.
     *
     * **`substr` takes the UTC date where the row shows the local one.** `created_at` is a UTC
     * instant and `CustomerBalanceRow.lastActivityDate` converts it to the device's zone, so a
     * customer added after 05:30 IST is dated one day earlier here than on screen. Deliberately
     * not corrected: `date(..., 'localtime')` needs SQLite's `Z`-suffix parsing, which arrived in
     * 3.38 and is not on every handset above minSdk 24. The cost is a one-position tie-break
     * difference for customers added around midnight, on rows that have no entries at all.
     */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'active'
        GROUP BY c.id
        ORDER BY COALESCE(MAX(e.entry_date), substr(c.created_at, 1, 10)) IS NULL ASC,
                 COALESCE(MAX(e.entry_date), substr(c.created_at, 1, 10)) DESC,
                 c.name COLLATE NOCASE ASC, c.id ASC
        """,
    )
    fun pageByRecentActivity(shopId: String): PagingSource<Int, CustomerBalanceRow>

    /** Oldest activity first — who the merchant has not seen in months, which is who to chase. */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'active'
        GROUP BY c.id
        ORDER BY COALESCE(MAX(e.entry_date), substr(c.created_at, 1, 10)) IS NULL ASC,
                 COALESCE(MAX(e.entry_date), substr(c.created_at, 1, 10)) ASC,
                 c.name COLLATE NOCASE ASC, c.id ASC
        """,
    )
    fun pageByOldestActivity(shopId: String): PagingSource<Int, CustomerBalanceRow>

    /**
     * Newest customer first.
     *
     * Invariant 8 makes `created_at` server-assigned, so a customer added offline has none until
     * the first pull brings it back. `IS NULL ASC` would put him last, which is wrong for the one
     * ordering he is guaranteed to top — he is by definition the newest — so unsynced rows sort
     * **first** here. It is the only ordering where a null is information rather than an absence.
     */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'active'
        GROUP BY c.id
        ORDER BY c.created_at IS NULL DESC, c.created_at DESC, c.name COLLATE NOCASE ASC, c.id ASC
        """,
    )
    fun pageByNewest(shopId: String): PagingSource<Int, CustomerBalanceRow>

    /**
     * §7.8's name check: is this name already on an **active** customer of this shop?
     *
     * `replace(lower(trim(name)), ' ', '')` is §7.8's comparison in one expression — case, edge
     * whitespace and internal spacing all folded, so `Ram Kumar`, `ram  kumar` and `RamKumar` are
     * one name. Wider than equality on purpose: this raises a prompt the merchant can overrule, so
     * a near-miss it catches costs one tap and a near-miss it misses costs a split ledger.
     * SQLite's `lower()` folds ASCII only, which is exactly the alphabet with the problem —
     * Devanagari has no case to fold.
     *
     * `status = 'active'` is the load-bearing clause. Invariant 3 keeps a removed customer forever,
     * and matching one would leave a merchant who removed Ramesh in March unable to add Ramesh in
     * August, blocked by a row he cannot see and cannot reach.
     *
     * [excludeId] is the customer being edited, so re-saving an unchanged row cannot collide with
     * itself. It is never null in practice on the edit path and is `''` on the create path, which
     * matches no UUID.
     */
    @Query(
        """
        SELECT * FROM customer
        WHERE shop_id = :shopId AND status = 'active' AND id != :excludeId
          AND replace(lower(trim(name)), ' ', '') = :normalisedName
        LIMIT 1
        """,
    )
    suspend fun findActiveByNormalisedName(
        shopId: String,
        normalisedName: String,
        excludeId: String,
    ): CustomerEntity?

    /**
     * §7.8's phone check. Exact match on the stored E.164 — one number is one person, which is why
     * this one is a refusal rather than a warning.
     *
     * No normalisation, because there is nothing left to normalise: `toE164` has already reduced
     * whatever the merchant typed to `+91` and ten digits before this is called, and every stored
     * number went through the same function.
     */
    @Query(
        """
        SELECT * FROM customer
        WHERE shop_id = :shopId AND status = 'active' AND id != :excludeId
          AND phone_e164 = :phoneE164
        LIMIT 1
        """,
    )
    suspend fun findActiveByPhone(
        shopId: String,
        phoneE164: String,
        excludeId: String,
    ): CustomerEntity?

    @Query("SELECT COUNT(*) FROM customer WHERE shop_id = :shopId AND status = 'active'")
    fun observeActiveCount(shopId: String): Flow<Int>

    /**
     * The history doorway for soft-deleted customers.
     *
     * These rows never feed the khata list or shop totals. Their balance is historical context on
     * the dedicated screen and still counts active entry rows only, so deleted/superseded entries
     * cannot re-enter a number through this view.
     */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'deleted'
        GROUP BY c.id
        ORDER BY c.name ASC, c.id ASC
        """,
    )
    fun pageDeletedBalances(shopId: String): PagingSource<Int, CustomerBalanceRow>

    @Query("SELECT COUNT(*) FROM customer WHERE shop_id = :shopId AND status = 'deleted'")
    fun observeDeletedCount(shopId: String): Flow<Int>

    /** §7.2's two active-customer totals in one bounded aggregate row. */
    @Query(
        """
        SELECT
          COALESCE(SUM(CASE WHEN customer_balance > 0 THEN customer_balance ELSE 0 END), 0)
            AS receivable_paise,
          COALESCE(SUM(CASE WHEN customer_balance < 0 THEN -customer_balance ELSE 0 END), 0)
            AS payable_paise
        FROM (
          SELECT COALESCE(
            SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END),
            0
          ) AS customer_balance
          FROM customer c
          LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
          WHERE c.shop_id = :shopId AND c.status = 'active'
          GROUP BY c.id
        )
        """,
    )
    fun observeShopTotals(shopId: String): Flow<CustomerShopTotalsRow>

    /**
     * §7.6's search: a case-insensitive substring on `customer.name`, **or** a match anywhere in
     * `phone_e164`.
     *
     * `LIKE` is case-insensitive for ASCII in SQLite by default, which covers Latin names. A
     * Devanagari name has no case to fold, so a substring match is already case-insensitive there —
     * the two scripts arrive at the same behaviour by different routes and neither needs ICU.
     *
     * Both patterns are built by `Search`, which escapes `%` and `_`; the `ESCAPE` clause is what
     * makes that escaping mean anything. [phonePattern] is null unless the query is a run of digits,
     * so a name search never touches the phone column — and `Search.phoneDigits` is where the wider
     * rule and the reason for it are written down.
     */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'active'
          AND (c.name LIKE :namePattern ESCAPE '\'
               OR (:phonePattern IS NOT NULL AND c.phone_e164 LIKE :phonePattern ESCAPE '\'))
        GROUP BY c.id
        ORDER BY (balance_paise = 0) ASC, balance_paise DESC, c.name ASC, c.id ASC
        """,
    )
    fun searchPage(
        shopId: String,
        namePattern: String,
        phonePattern: String?,
    ): PagingSource<Int, CustomerBalanceRow>

    @Query(
        """
        SELECT COUNT(*) FROM customer c
        WHERE c.shop_id = :shopId AND c.status = 'active'
          AND (c.name LIKE :namePattern ESCAPE '\'
               OR (:phonePattern IS NOT NULL AND c.phone_e164 LIKE :phonePattern ESCAPE '\'))
        """,
    )
    fun observeSearchCount(
        shopId: String,
        namePattern: String,
        phonePattern: String?,
    ): Flow<Int>

    @Query("SELECT * FROM customer WHERE id = :customerId")
    fun observe(customerId: String): Flow<CustomerEntity?>

    @Query("SELECT * FROM customer WHERE id = :customerId")
    suspend fun find(customerId: String): CustomerEntity?

    /**
     * Every customer of this shop, removed ones included — §8.3's export.
     *
     * Invariant 12 keeps a removed customer and all his entries, and §8.3 calls the bundle *"the
     * merchant's full record, not a filtered view"*. The screens filter; the export does not.
     */
    @Query("SELECT * FROM customer WHERE shop_id = :shopId ORDER BY name ASC")
    suspend fun allForShop(shopId: String): List<CustomerEntity>

    /** §7.2's per-customer balances, once rather than as a flow — the shop statement needs a snapshot. */
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.phone_e164 AS phone_e164,
               COALESCE(SUM(CASE WHEN e.direction = 'given' THEN e.amount_paise ELSE -e.amount_paise END), 0)
                   AS balance_paise,
               MAX(e.entry_date) AS last_entry_date, c.created_at AS created_at
        FROM customer c
        LEFT JOIN entry e ON e.customer_id = c.id AND e.status = 'active'
        WHERE c.shop_id = :shopId AND c.status = 'active'
        GROUP BY c.id
        ORDER BY (balance_paise = 0) ASC, balance_paise DESC, c.name ASC, c.id ASC
        """,
    )
    suspend fun balancesOnce(shopId: String): List<CustomerBalanceRow>

    @Upsert
    suspend fun upsert(customer: CustomerEntity)

    /**
     * A page of `/sync/pull`, applied as an upsert and never as a replace.
     *
     * The design is explicit that a pull merges: it writes what the server
     * sent and **never removes a local row the server did not send**, because a row the server has
     * not heard of is exactly the one the merchant would lose.
     */
    @Upsert
    suspend fun upsertAll(customers: List<CustomerEntity>)

    /** Invariant 3: a removal is a status change. The row and every entry against it stay. */
    @Query("UPDATE customer SET status = :status WHERE id = :customerId")
    suspend fun setStatus(
        customerId: String,
        status: RecordStatus,
    )
}

/**
 * One row of the khata screen: who, and how much.
 *
 * `balance_paise` is signed — positive is receivable, negative is payable (§7.2) — and the screen
 * renders its magnitude with P6's colours. Nothing here carries an entry row; the list needs a name,
 * a number and a date.
 */
data class CustomerBalanceRow(
    val id: String,
    val name: String,
    @androidx.room.ColumnInfo(name = "phone_e164") val phoneE164: String?,
    @androidx.room.ColumnInfo(name = "balance_paise") val balancePaise: Long,
    /**
     * The most recent `entry_date` against this customer, or null where he has no active entries.
     *
     * P7's list is scanned for two things — how much, and how long has it been — and this is the
     * second. `entry_date` and not `created_at`: D7 separates when the money moved from when it was
     * recorded, and the merchant is asking the first (§7.4 applies the same rule to the hisaab
     * screen). The `MAX` rides the same `GROUP BY` as the balance, so it costs no extra query.
     */
    @androidx.room.ColumnInfo(name = "last_entry_date") val lastEntryDate: java.time.LocalDate? = null,
    /**
     * When the customer was added, as the server dated it.
     *
     * Invariant 8: `created_at` is assigned server-side, so this is null on a row that has not
     * synced yet. It exists only as the fallback below.
     */
    @androidx.room.ColumnInfo(name = "created_at") val createdAt: java.time.Instant? = null,
) {
    /**
     * The date the row shows under the name — *"how long has it been"*, answered for every customer
     * rather than only for the ones with entries.
     *
     * A customer with no entries used to show nothing at all, which made the newest rows in the
     * khata the emptiest-looking ones. When there is no entry to date him by, the day he was added
     * is the last thing that happened on his account and is a true answer to the same question.
     *
     * Local time zone, because `created_at` is an instant and the merchant reads it as the day it
     * was on his counter. Still null on an unsynced row that has no entries — a customer added
     * offline dates himself as soon as the first pull brings his `created_at` back, and until then
     * the row reads exactly as it did before.
     */
    val lastActivityDate: java.time.LocalDate?
        get() = lastEntryDate ?: createdAt?.atZone(java.time.ZoneId.systemDefault())?.toLocalDate()
}

data class CustomerShopTotalsRow(
    @androidx.room.ColumnInfo(name = "receivable_paise") val receivablePaise: Long,
    @androidx.room.ColumnInfo(name = "payable_paise") val payablePaise: Long,
)
