package dev.pocketledger.app.data.repo

import androidx.paging.Pager
import androidx.paging.PagingData
import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.outbox.DeleteCustomerPayload
import dev.pocketledger.app.domain.CustomerSort
import dev.pocketledger.app.domain.Search
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.domain.newId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §7.6's search, §7.5's opening-balance rule, and invariant 3's version of deletion.
 */
@Singleton
class CustomerRepository
    @Inject
    constructor(
        private val customerDao: CustomerDao,
        private val entryDao: EntryDao,
        private val ledger: LedgerWriter,
        private val clock: Clock,
        private val events: EventSink = NoOpEventSink,
    ) {
        /**
         * The khata screen's list. An empty [query] is the whole shop; anything else is §7.6.
         *
         * The two are separate queries rather than one with a disabled predicate, because the
         * unfiltered list is what the merchant looks at all day and it should not carry a `LIKE`
         * against every customer name to produce it.
         */
        fun pageCustomers(
            shopId: String,
            query: String,
            sort: CustomerSort = CustomerSort.DEFAULT,
        ): Flow<PagingData<CustomerBalanceRow>> {
            val trimmed = query.trim()
            val namePattern = "%${Search.escapeLike(trimmed)}%"
            val phonePattern = Search.phonePattern(trimmed)
            return Pager(config = LedgerPaging.config) {
                if (trimmed.isEmpty()) {
                    // §7.7. The `when` is exhaustive over the enum, so adding an ordering without
                    // a query to serve it is a compile error rather than a list that silently
                    // stays where it was.
                    when (sort) {
                        CustomerSort.OUTSTANDING -> customerDao.pageBalances(shopId)
                        CustomerSort.NAME -> customerDao.pageByName(shopId)
                        CustomerSort.RECENT_ACTIVITY -> customerDao.pageByRecentActivity(shopId)
                        CustomerSort.OLDEST_ACTIVITY -> customerDao.pageByOldestActivity(shopId)
                        CustomerSort.NEWEST -> customerDao.pageByNewest(shopId)
                    }
                } else {
                    // §7.7: search results keep P7's ordering whatever the merchant's sort is. He
                    // has already named what he is looking for, and re-ordering the handful of
                    // rows that match answers a question he did not ask.
                    customerDao.searchPage(
                        shopId = shopId,
                        namePattern = namePattern,
                        phonePattern = phonePattern,
                    )
                }
            }.flow
        }

        /**
         * §7.8's two checks, run before the write and never as part of it.
         *
         * Returns what the form needs to decide: a name clash is [DuplicateMatch.Field.NAME] and is
         * overrulable, a phone clash is [DuplicateMatch.Field.PHONE] and is not. The phone is
         * checked first — where both collide, the refusal is the answer that matters, and telling a
         * merchant about the name when the number is what will stop him would be one dialog too
         * many.
         *
         * Both queries exclude deleted customers and the row being edited; see [CustomerDao].
         */
        suspend fun findDuplicate(
            shopId: String,
            name: String,
            phoneE164: String?,
            excludeCustomerId: String? = null,
        ): DuplicateMatch? {
            val exclude = excludeCustomerId.orEmpty()
            if (phoneE164 != null) {
                customerDao.findActiveByPhone(shopId, phoneE164, exclude)?.let {
                    return DuplicateMatch(DuplicateMatch.Field.PHONE, it.id, it.name, phoneE164)
                }
            }
            val normalised = normaliseForMatch(name)
            if (normalised.isEmpty()) return null
            return customerDao.findActiveByNormalisedName(shopId, normalised, exclude)?.let {
                DuplicateMatch(DuplicateMatch.Field.NAME, it.id, it.name)
            }
        }

        fun observeCustomerCount(
            shopId: String,
            query: String,
        ): Flow<Int> {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return customerDao.observeActiveCount(shopId)
            return customerDao.observeSearchCount(
                shopId = shopId,
                namePattern = "%${Search.escapeLike(trimmed)}%",
                phonePattern = Search.phonePattern(trimmed),
            )
        }

        fun observeCustomer(customerId: String): Flow<CustomerEntity?> = customerDao.observe(customerId)

        fun pageDeletedCustomers(shopId: String): Flow<PagingData<CustomerBalanceRow>> =
            Pager(config = LedgerPaging.config) {
                customerDao.pageDeletedBalances(shopId)
            }.flow

        fun observeDeletedCustomerCount(shopId: String): Flow<Int> = customerDao.observeDeletedCount(shopId)

        /**
         * Creates a customer, and optionally the opening balance that comes with him.
         *
         * D9 is why the opening balance is here at all: without it a merchant migrating from a paper
         * book has to fake entries, and most will not bother. §7.5 fixes its shape —
         * `kind='opening_balance'`, `direction='given'`, at most one per customer — and
         * `customer_opening_balance_date` is the "as on" date the merchant carries over, which is a
         * backdate and therefore allowed by D8.
         *
         * Both rows and both ops commit together. That ordering is D5's case exactly: the customer op
         * is enqueued before the entry op, so the server cannot be asked to attach an entry to a
         * customer it has not seen.
         */
        suspend fun create(
            shopId: String,
            name: String,
            phoneE164: String?,
            openingBalancePaise: Long? = null,
            openingBalanceDate: LocalDate? = null,
        ): String {
            val now = Instant.now(clock)
            val customer =
                CustomerEntity(
                    // Invariant 4: this device generates the id, offline, and the server dedupes on it.
                    id = newId(),
                    shopId = shopId,
                    name = name.trim(),
                    phoneE164 = phoneE164,
                )

            ledger.transaction {
                customerDao.upsert(customer)
                enqueue(customer.toUpsertPayload(now))

                if (openingBalancePaise != null && openingBalancePaise > 0) {
                    val opening =
                        EntryEntity(
                            id = newId(),
                            customerId = customer.id,
                            // §6: never the caller's shop id — the customer's, so the server's
                            // `entry.shop_id == customer.shop_id` assertion cannot fail.
                            shopId = customer.shopId,
                            direction = Direction.GIVEN,
                            amountPaise = openingBalancePaise,
                            entryDate = openingBalanceDate ?: LocalDate.now(clock),
                            kind = EntryKind.OPENING_BALANCE,
                            clientCreatedAt = now,
                        )
                    entryDao.upsert(opening)
                    enqueue(opening.toUpsertPayload(now))
                }
            }
            events.emitBestEffort(
                name = "customer_created",
                props =
                    mapOf(
                        "has_phone" to (phoneE164 != null),
                        "has_opening_balance" to (openingBalancePaise != null && openingBalancePaise > 0),
                    ),
                shopId = shopId,
            )
            return customer.id
        }

        suspend fun update(
            customerId: String,
            name: String,
            phoneE164: String?,
            phoneSource: String = "typed",
        ) {
            val existing = customerDao.find(customerId) ?: return
            val updated = existing.copy(name = name.trim(), phoneE164 = phoneE164)
            val now = Instant.now(clock)
            ledger.transaction {
                customerDao.upsert(updated)
                enqueue(updated.toUpsertPayload(now))
            }
            if (existing.phoneE164 == null && updated.phoneE164 != null) {
                events.emitBestEffort(
                    "customer_phone_added",
                    mapOf("source" to phoneSource),
                    shopId = existing.shopId,
                )
            }
            // §10's `customer_updated`, added 2026-08-04. Editing a customer used to emit nothing
            // at all unless it happened to be the edit that first added a phone number — so a
            // merchant correcting a misspelt name left no trace in the catalogue.
            //
            // Emitted only where something actually changed: re-saving an untouched form is not an
            // edit, and counting it would put a number on the events table that measures how often
            // merchants open the form rather than how often they correct anything.
            val nameChanged = existing.name != updated.name
            val phoneChanged = existing.phoneE164 != updated.phoneE164
            if (nameChanged || phoneChanged) {
                events.emitBestEffort(
                    "customer_updated",
                    mapOf("name_changed" to nameChanged, "phone_changed" to phoneChanged),
                    shopId = existing.shopId,
                )
            }
        }

        /**
         * Invariant 3 and §7.1: a status change, never a row removal.
         *
         * **The customer's entries are deliberately left `active`.** `customer_delete_confirm` is the
         * promise the app makes — *"The entries stay saved and you can still see them"* — and §3.4's
         * op list has no cascade: `delete_customer` carries an id and a `client_ts` and nothing else,
         * so inventing a cascade here would put the client and the server in different states.
         *
         * The customer does leave the khata screen and his balance leaves the shop totals, because
         * both read `customer.status = 'active'`. That is the merchant's intent — he removed him from
         * his khata — and it is reversible in a way that deleting rows would not be.
         */
        suspend fun delete(customerId: String) {
            val customer = customerDao.find(customerId) ?: return
            val hadBalance = entryDao.observeBalance(customerId).first() != 0L
            val now = Instant.now(clock)
            ledger.transaction {
                customerDao.setStatus(customerId, RecordStatus.DELETED)
                enqueue(DeleteCustomerPayload(id = customerId, clientTs = now.toString()))
            }
            events.emitBestEffort(
                "customer_deleted",
                mapOf("had_balance" to hadBalance),
                shopId = customer.shopId,
            )
        }

        /** §7.5: at most one opening balance per customer, checked before the write rather than after. */
        suspend fun hasOpeningBalance(customerId: String): Boolean = entryDao.countOpeningBalances(customerId) > 0
    }

/**
 * §7.8's answer: an existing active customer this one would collide with.
 *
 * Carries the existing customer's id and name because both are what the dialog needs — the name to
 * say who, and the id to offer "open existing", which is the option that actually helps a merchant
 * who has forgotten he already added someone.
 */
data class DuplicateMatch(
    val field: Field,
    val customerId: String,
    val customerName: String,
    /**
     * The colliding phone number, for [Field.PHONE] only; null for a name match.
     *
     * `customer_duplicate_phone_body` names the number as well as the customer, because a merchant
     * looking at a refusal needs to see *which* number the app is objecting to — he may well have
     * mistyped it. The name match has no equivalent: the name is already in the field in front of
     * him.
     */
    val matchedValue: String? = null,
) {
    /**
     * Which check matched, and therefore whether the merchant may proceed.
     *
     * The asymmetry is §7.8's whole point and lives here rather than at the call site: two people
     * genuinely called Ramesh Kumar walk into the same shop, but one phone number is one person, so
     * a second customer holding it is always the merchant losing track of the first.
     */
    enum class Field(
        val wire: String,
    ) {
        /** Overrulable. The dialog offers "save anyway". */
        NAME("name"),

        /** Not overrulable. The dialog has no save path. */
        PHONE("phone"),
    }
}

/**
 * §7.8's comparison, in Kotlin, matching `CustomerDao.findActiveByNormalisedName`'s SQL exactly.
 *
 * Both sides of a comparison have to be folded the same way or the query matches nothing, so this
 * and `replace(lower(trim(name)), ' ', '')` are one rule written twice and must stay that way.
 * `lowercase()` here is Unicode-aware where SQLite's `lower()` is ASCII-only, which is harmless in
 * the only direction it differs: it can fold a character SQLite would not, and a stored name that
 * SQLite left in upper case simply fails to match, which is a missed warning rather than a wrong
 * one.
 */
internal fun normaliseForMatch(name: String): String = name.trim().lowercase().replace(" ", "")
