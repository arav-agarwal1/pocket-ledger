package dev.pocketledger.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.repo.DuplicateMatch
import dev.pocketledger.app.domain.CustomerSort
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * `docs/SPEC.md` §7.7's five orderings and §7.8's two duplicate checks.
 *
 * On a device rather than the JVM for the same reason the rest of this suite is: both are SQL. The
 * orderings are five different `ORDER BY` clauses with null handling that differs between them, and
 * §7.8's name match is `replace(lower(trim(name)), ' ', '')` — a fake DAO would let every one of
 * these pass while the real query was wrong.
 */
@RunWith(AndroidJUnit4::class)
class CustomerSortAndDuplicateTest : LedgerTestBase() {
    /**
     * Writes a customer straight to the DAO so `created_at` can be set.
     *
     * `CustomerRepository.create` leaves it null — invariant 8 makes it the server's — and §7.7's
     * `newest` ordering and the activity fallback are both about that column. Seeding it here is
     * how a synced customer is represented; the unsynced case gets its own test below.
     */
    private suspend fun seedCustomer(
        shopId: String,
        name: String,
        phone: String? = null,
        createdAt: Instant? = null,
        status: RecordStatus = RecordStatus.ACTIVE,
    ): String {
        val id =
            java.util.UUID
                .randomUUID()
                .toString()
        database.customerDao().upsert(
            CustomerEntity(
                id = id,
                shopId = shopId,
                name = name,
                phoneE164 = phone,
                status = status,
                createdAt = createdAt,
            ),
        )
        return id
    }

    private suspend fun names(
        shopId: String,
        sort: CustomerSort,
    ): List<String> = customerRows(shopId, sort = sort).map { it.name }

    // --- §7.7 orderings -------------------------------------------------------------------------

    @Test
    fun nameSortsAlphabeticallyAndIgnoresCase() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "charu")
            seedCustomer(shop, "Anil")
            seedCustomer(shop, "bhola")

            assertEquals(listOf("Anil", "bhola", "charu"), names(shop, CustomerSort.NAME))
        }

    /**
     * §7.7: settled-last belongs to `outstanding` alone.
     *
     * Under A–Z a settled customer sorts where his name puts him. A merchant who asked for
     * alphabetical and got "alphabetical, except the settled ones are at the bottom" has been given
     * the answer to a question he did not ask.
     */
    @Test
    fun nameSortDoesNotPushSettledCustomersLast() =
        runBlocking {
            val shop = seedShop()
            val anil = seedCustomer(shop, "Anil")
            seedCustomer(shop, "Bhola")
            entries.create(anil, Direction.GIVEN, rupees(100), today, null, null)
            entries.create(anil, Direction.RECEIVED, rupees(100), today, null, null)

            // Anil is settled and still sorts first.
            assertEquals(listOf("Anil", "Bhola"), names(shop, CustomerSort.NAME))
            assertEquals(0L, customerRows(shop, sort = CustomerSort.NAME).first().balancePaise)
        }

    @Test
    fun activitySortsByTheDateTheRowActuallyShows() =
        runBlocking {
            val shop = seedShop()
            val old = seedCustomer(shop, "Old")
            val recent = seedCustomer(shop, "Recent")
            entries.create(old, Direction.GIVEN, rupees(10), today.minusDays(30), null, null)
            entries.create(recent, Direction.GIVEN, rupees(10), today.minusDays(1), null, null)

            assertEquals(listOf("Recent", "Old"), names(shop, CustomerSort.RECENT_ACTIVITY))
            assertEquals(listOf("Old", "Recent"), names(shop, CustomerSort.OLDEST_ACTIVITY))
        }

    /**
     * A customer with no entries dates from `created_at` — the same fallback the khata row prints.
     *
     * The ordering and the visible date have to agree, or the list looks sorted wrongly to the one
     * person who can see both.
     */
    @Test
    fun activityFallsBackToCreatedAtForACustomerWithNoEntries() =
        runBlocking {
            val shop = seedShop()
            val withEntry = seedCustomer(shop, "HasEntry", createdAt = Instant.parse("2026-01-01T06:00:00Z"))
            seedCustomer(shop, "JustAdded", createdAt = Instant.parse("2026-07-20T06:00:00Z"))
            entries.create(withEntry, Direction.GIVEN, rupees(10), today.minusDays(90), null, null)

            assertEquals(listOf("JustAdded", "HasEntry"), names(shop, CustomerSort.RECENT_ACTIVITY))
        }

    /**
     * §7.7: a row with neither an entry nor a `created_at` sorts **last** under both activity
     * orderings. A null is "nothing to say", not "very old", and putting it at the top of
     * "oldest first" would answer the question wrongly in the loudest position on the screen.
     */
    @Test
    fun aRowWithNoDateAtAllSortsLastUnderBothActivityOrderings() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Dated", createdAt = Instant.parse("2026-05-01T06:00:00Z"))
            seedCustomer(shop, "Undated", createdAt = null)

            assertEquals(listOf("Dated", "Undated"), names(shop, CustomerSort.RECENT_ACTIVITY))
            assertEquals(listOf("Dated", "Undated"), names(shop, CustomerSort.OLDEST_ACTIVITY))
        }

    @Test
    fun newestSortsByCreatedAtDescending() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "First", createdAt = Instant.parse("2026-01-01T06:00:00Z"))
            seedCustomer(shop, "Second", createdAt = Instant.parse("2026-04-01T06:00:00Z"))
            seedCustomer(shop, "Third", createdAt = Instant.parse("2026-07-01T06:00:00Z"))

            assertEquals(listOf("Third", "Second", "First"), names(shop, CustomerSort.NEWEST))
        }

    /**
     * The one ordering where a null `created_at` sorts **first**.
     *
     * Invariant 8 makes the column server-assigned, so a customer added offline has none — and he
     * is by definition the newest customer in the shop. Sorting him last would hide the row the
     * merchant just created at the bottom of the list he sorted to find it.
     */
    @Test
    fun anUnsyncedCustomerIsTheNewestOne() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Synced", createdAt = Instant.parse("2026-07-01T06:00:00Z"))
            // What `CustomerRepository.create` actually writes: no `created_at` yet.
            customers.create(shop, "JustAddedOffline", null)

            assertEquals(listOf("JustAddedOffline", "Synced"), names(shop, CustomerSort.NEWEST))
        }

    @Test
    fun everyOrderingExcludesRemovedCustomers() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Kept", createdAt = Instant.parse("2026-07-01T06:00:00Z"))
            seedCustomer(shop, "Gone", createdAt = Instant.parse("2026-07-02T06:00:00Z"), status = RecordStatus.DELETED)

            CustomerSort.entries.forEach { sort ->
                assertEquals("$sort leaked a removed customer", listOf("Kept"), names(shop, sort))
            }
        }

    /**
     * §7.7: search results keep P7's ordering whatever the merchant's sort is.
     *
     * He has already named what he is looking for, and re-ordering the handful of rows that match
     * answers a question he did not ask. Asked for A–Z, the search still returns amount-first.
     */
    @Test
    fun searchIgnoresTheChosenOrdering() =
        runBlocking {
            val shop = seedShop()
            val small = seedCustomer(shop, "Ram A")
            val large = seedCustomer(shop, "Ram B")
            entries.create(small, Direction.GIVEN, rupees(100), today, null, null)
            entries.create(large, Direction.GIVEN, rupees(900), today, null, null)

            val rows = customerRows(shop, query = "Ram", sort = CustomerSort.NAME)
            assertEquals(listOf("Ram B", "Ram A"), rows.map { it.name })
        }

    // --- §7.8 duplicates ------------------------------------------------------------------------

    @Test
    fun anIdenticalNameIsAWarning() =
        runBlocking {
            val shop = seedShop()
            val existing = seedCustomer(shop, "Ramesh Kumar")

            val match = customers.findDuplicate(shop, "Ramesh Kumar", null)

            assertEquals(DuplicateMatch.Field.NAME, match?.field)
            assertEquals(existing, match?.customerId)
        }

    /** §7.8's comparison ignores case and **all** spacing — `Ram Kumar` and `RamKumar` are one name. */
    @Test
    fun nameMatchingIgnoresCaseAndSpacing() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Ram Kumar")

            listOf("ram kumar", "RAM KUMAR", "Ram  Kumar", "RamKumar", "  Ram Kumar  ").forEach { typed ->
                assertEquals(
                    "'$typed' should have matched 'Ram Kumar'",
                    DuplicateMatch.Field.NAME,
                    customers.findDuplicate(shop, typed, null)?.field,
                )
            }
        }

    @Test
    fun adifferentNameIsNotAMatch() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Ramesh Kumar")

            assertNull(customers.findDuplicate(shop, "Suresh Kumar", null))
        }

    /**
     * The clause the whole check turns on. Invariant 3 keeps a removed customer forever, so
     * matching one would leave a merchant who removed Ramesh in March unable to add Ramesh in
     * August — blocked by a row he cannot see and cannot reach.
     */
    @Test
    fun aRemovedCustomerNeverBlocksANewOne() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Ramesh", phone = "+919876543210", status = RecordStatus.DELETED)

            assertNull(customers.findDuplicate(shop, "Ramesh", "+919876543210"))
        }

    @Test
    fun aDuplicateNumberIsARefusalAndCarriesTheNumber() =
        runBlocking {
            val shop = seedShop()
            val existing = seedCustomer(shop, "Ramesh", phone = "+919876543210")

            val match = customers.findDuplicate(shop, "Someone Else", "+919876543210")

            assertEquals(DuplicateMatch.Field.PHONE, match?.field)
            assertEquals(existing, match?.customerId)
            assertEquals("+919876543210", match?.matchedValue)
        }

    /**
     * Where both collide, the refusal is the answer that matters.
     *
     * Reporting the name would put a "save anyway" in front of a merchant whose save is going to be
     * refused by the number anyway — one dialog too many, and the wrong one first.
     */
    @Test
    fun aPhoneClashWinsOverANameClash() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Ramesh", phone = "+919876543210")

            assertEquals(
                DuplicateMatch.Field.PHONE,
                customers.findDuplicate(shop, "Ramesh", "+919876543210")?.field,
            )
        }

    /** The scope is one shop. The same customer in two shops is two ledgers. */
    @Test
    fun aCustomerInAnotherShopIsNotADuplicate() =
        runBlocking {
            val first = seedShop()
            val second = seedShop("2b3c4d5e-6f70-4819-a2b3-c4d5e6f70819")
            seedCustomer(first, "Ramesh", phone = "+919876543210")

            assertNull(customers.findDuplicate(second, "Ramesh", "+919876543210"))
        }

    /** Re-saving an unchanged edit form must not collide with the row being edited. */
    @Test
    fun theCustomerBeingEditedIsExcludedFromBothChecks() =
        runBlocking {
            val shop = seedShop()
            val id = seedCustomer(shop, "Ramesh", phone = "+919876543210")

            assertNull(customers.findDuplicate(shop, "Ramesh", "+919876543210", excludeCustomerId = id))
        }

    /** An empty name matches nothing rather than every row whose name normalises to empty. */
    @Test
    fun ablankNameIsNotADuplicateOfAnything() =
        runBlocking {
            val shop = seedShop()
            seedCustomer(shop, "Ramesh")

            assertNull(customers.findDuplicate(shop, "   ", null))
        }
}
