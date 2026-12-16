package dev.pocketledger.app.data

import androidx.paging.testing.asSnapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.domain.ShopTotals
import dev.pocketledger.app.domain.model.Direction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `docs/SPEC.md` §7.2's balance query, P7's ordering and §7.6's search — all of which are SQL, and
 * none of which a fake DAO would catch a mistake in.
 */
@RunWith(AndroidJUnit4::class)
class CustomerQueryTest : LedgerTestBase() {
    private suspend fun customer(
        shopId: String,
        name: String,
        phone: String? = null,
        balance: Long = 0,
    ): String {
        val id = customers.create(shopId, name, phone)
        if (balance > 0) entries.create(id, Direction.GIVEN, balance, today, null, null)
        if (balance < 0) entries.create(id, Direction.RECEIVED, -balance, today, null, null)
        return id
    }

    private suspend fun names(
        shopId: String,
        query: String = "",
    ): List<String> = customerRows(shopId, query).map { it.name }

    /** A customer with no entries at all must still appear — a merchant who just added one sees him. */
    @Test
    fun aCustomerWithNoEntriesAppearsWithAZeroBalance() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Fresh")

            val row = customerRows(shop).single()
            assertEquals("Fresh", row.name)
            assertEquals(0L, row.balancePaise)
        }

    @Test
    fun theBalanceIsTheSumOfActiveEntriesOnly() =
        runBlocking {
            val shop = seedShop()
            val id = customers.create(shop, "C", null)
            entries.create(id, Direction.GIVEN, rupees(500), today, null, null)
            val removed = entries.create(id, Direction.GIVEN, rupees(999), today, null, null)!!
            entries.delete(removed)

            assertEquals(
                rupees(500),
                customerRows(shop).single().balancePaise,
            )
        }

    /**
     * P7 and §7.2 together: largest receivable first, then smaller ones, then anyone the merchant
     * owes, and settled customers stay visible but sort last.
     */
    @Test
    fun customersSortByOutstandingWithSettledLast() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Settled", balance = 0)
            customer(shop, "Small", balance = rupees(100))
            customer(shop, "Owed", balance = -rupees(500))
            customer(shop, "Large", balance = rupees(900))

            assertEquals(listOf("Large", "Small", "Owed", "Settled"), names(shop))
        }

    @Test
    fun customersOnTheSameAmountSortByNameSoTheListDoesNotReshuffle() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Bhavna", balance = rupees(100))
            customer(shop, "Anand", balance = rupees(100))

            assertEquals(listOf("Anand", "Bhavna"), names(shop))
        }

    @Test
    fun aDeletedCustomerLeavesTheListAndTheTotals() =
        runBlocking {
            val shop = seedShop()
            val id = customer(shop, "Gone", balance = rupees(400))
            customer(shop, "Here", balance = rupees(100))

            customers.delete(id)

            assertEquals(listOf("Here"), names(shop))
            assertEquals(ShopTotals(rupees(100), 0), summaries.observeShopTotals(shop).first())
            assertEquals(
                listOf("Gone"),
                customers.pageDeletedCustomers(shop).asSnapshot().map { it.name },
            )
        }

    @Test
    fun customersOfAnotherShopAreNotListed() =
        runBlocking {
            val shop = seedShop()
            val other = seedShop("other-shop")
            customer(shop, "Mine")
            customer(other, "Theirs")

            assertEquals(listOf("Mine"), names(shop))
        }

    /** §7.2: *"Never net them into one figure."* */
    @Test
    fun shopTotalsKeepReceivableAndPayableApart() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Owes", balance = rupees(1_000))
            customer(shop, "Owed", balance = -rupees(1_000))

            assertEquals(ShopTotals(rupees(1_000), rupees(1_000)), summaries.observeShopTotals(shop).first())
        }

    @Test
    fun searchIsASubstringMatchOnTheName() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh")
            customer(shop, "Suresh")
            customer(shop, "Anita")

            assertEquals(listOf("Ramesh", "Suresh"), names(shop, "esh").sorted())
            assertEquals(listOf("Anita"), names(shop, "nit"))
        }

    /** §7.6 says case-insensitive. SQLite's `LIKE` folds ASCII by default, which covers Latin names. */
    @Test
    fun searchIgnoresCase() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh")

            assertEquals(listOf("Ramesh"), names(shop, "RAM"))
            assertEquals(listOf("Ramesh"), names(shop, "ramesh"))
        }

    /** Devanagari has no case to fold, so a substring match is already the right behaviour there. */
    @Test
    fun searchMatchesDevanagariSubstrings() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "रमेश")
            customer(shop, "सुनीता")

            assertEquals(listOf("रमेश"), names(shop, "मेश"))
        }

    /** The last four digits — what a merchant remembers about a number he does not have in front of him. */
    @Test
    fun searchMatchesTheLastFourDigitsOfAPhone() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh", phone = "+919876544821")
            customer(shop, "Anita", phone = "+919812345678")

            assertEquals(listOf("Ramesh"), names(shop, "4821"))
        }

    /**
     * The number as it is written down: ten digits with no country code, with or without the space
     * every Indian contact card puts in the middle of it.
     */
    @Test
    fun searchMatchesAFullNumberInsideTheStoredE164() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh", phone = "+919876544821")
            customer(shop, "Anita", phone = "+919812345678")

            assertEquals(listOf("Ramesh"), names(shop, "9876544821"))
            assertEquals(listOf("Ramesh"), names(shop, "98765 44821"))
            assertEquals(listOf("Ramesh"), names(shop, "+91 98765 44821"))
        }

    /** A prefix, which is what the field holds halfway through typing a number. */
    @Test
    fun searchMatchesAPartialNumberFromEitherEnd() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh", phone = "+919876544821")
            customer(shop, "Anita", phone = "+919812345678")

            assertEquals(listOf("Ramesh"), names(shop, "98765"))
            assertEquals(listOf("Ramesh"), names(shop, "654482"))
        }

    @Test
    fun aFourDigitQueryStillMatchesNamesToo() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Shop 4821 Wale", phone = null)

            assertEquals(listOf("Shop 4821 Wale"), names(shop, "4821"))
        }

    /** One or two digits is noise: it would match most of the numbers in the shop. */
    @Test
    fun oneOrTwoDigitsDoNotTriggerThePhoneRule() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh", phone = "+919876544821")

            assertTrue("two digits must not match a phone", names(shop, "48").isEmpty())
        }

    /**
     * Without `ESCAPE`, a merchant typing `%` matches every customer in the shop — which reads as a
     * bug on the screen he uses most.
     */
    @Test
    fun wildcardCharactersAreMatchedLiterally() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh")
            customer(shop, "100% Cotton")

            assertEquals(listOf("100% Cotton"), names(shop, "100%"))

            // A bare `%` matches the one name that actually contains a percent sign, and not the
            // whole shop. Unescaped it would be a wildcard and "Ramesh" would come back too.
            assertEquals(listOf("100% Cotton"), names(shop, "%"))
            assertTrue("an underscore must not match a single character", names(shop, "_").isEmpty())
        }

    @Test
    fun searchKeepsTheSameOrderingAsTheFullList() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ram A", balance = rupees(100))
            customer(shop, "Ram B", balance = rupees(900))
            customer(shop, "Ram C", balance = 0)

            assertEquals(listOf("Ram B", "Ram A", "Ram C"), names(shop, "Ram"))
        }

    @Test
    fun aSearchThatMatchesNothingReturnsAnEmptyList() =
        runBlocking {
            val shop = seedShop()
            customer(shop, "Ramesh")

            assertTrue(names(shop, "Zzz").isEmpty())
        }
}
