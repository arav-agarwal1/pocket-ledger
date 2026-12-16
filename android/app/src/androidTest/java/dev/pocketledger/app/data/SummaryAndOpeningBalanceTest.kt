package dev.pocketledger.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `docs/SPEC.md` §7.4's periods, §7.5's opening-balance rule, and §14's Indian grouping — the last of
 * which is only correct on a device, because it needs ICU.
 */
@RunWith(AndroidJUnit4::class)
class SummaryAndOpeningBalanceTest : LedgerTestBase() {
    // `today` is Monday 27 July 2026, so the week began today and the month on the 1st.
    private val lastWeek = today.minusDays(9)
    private val earlierThisWeek = today
    private val earlierThisMonth = today.minusDays(12)

    @Test
    fun todaySumsOnlyTodaysEntries() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null)
            entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)
            entries.create(customer, Direction.RECEIVED, rupees(200), today, null, null)
            entries.create(customer, Direction.GIVEN, rupees(999), lastWeek, null, null)

            val summary = summaries.observeSummary(shop, SummaryPeriod.TODAY).first()

            assertEquals(rupees(500), summary.givenPaise)
            assertEquals(rupees(200), summary.receivedPaise)
            assertEquals(rupees(300), summary.outstandingChangePaise)
        }

    @Test
    fun theMonthReachesBackToTheFirstButNotBeyondIt() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null)
            entries.create(customer, Direction.GIVEN, rupees(100), earlierThisMonth, null, null)
            entries.create(customer, Direction.GIVEN, rupees(50), earlierThisWeek, null, null)
            entries.create(customer, Direction.GIVEN, rupees(999), today.minusMonths(2), null, null)

            assertEquals(rupees(150), summaries.observeSummary(shop, SummaryPeriod.MONTH).first().givenPaise)
        }

    /** §7.4's outstanding change is signed: collecting more than was lent moves it below zero. */
    @Test
    fun outstandingChangeGoesNegativeWhenMoreCameInThanWentOut() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null)
            entries.create(customer, Direction.GIVEN, rupees(100), today, null, null)
            entries.create(customer, Direction.RECEIVED, rupees(400), today, null, null)

            assertEquals(-rupees(300), summaries.observeSummary(shop, SummaryPeriod.TODAY).first().outstandingChangePaise)
        }

    @Test
    fun entriesOfADeletedCustomerDoNotEnterActivePeriodTotals() =
        runBlocking {
            val shop = seedShop()
            val active = customers.create(shop, "Active", null)
            val deleted = customers.create(shop, "Removed", null)
            entries.create(active, Direction.GIVEN, rupees(100), today, null, null)
            entries.create(deleted, Direction.GIVEN, rupees(900), today, null, null)

            customers.delete(deleted)

            val summary = summaries.observeSummary(shop, SummaryPeriod.TODAY).first()
            assertEquals(rupees(100), summary.givenPaise)
            assertEquals(0, summary.receivedPaise)
        }

    @Test
    fun aPeriodWithNoEntriesReportsEmptyRatherThanZeroes() =
        runBlocking {
            val shop = seedShop()
            customers.create(shop, "C", null)

            assertTrue(summaries.observeSummary(shop, SummaryPeriod.TODAY).first().isEmpty)
        }

    /** §7.3's floor applies to the pooled shop figure too: one cycle hides the row. */
    @Test
    fun theSummaryHidesAverageRepaymentBelowTwoSettledCycles() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null)
            entries.create(customer, Direction.GIVEN, rupees(500), today.minusDays(10), null, null)
            entries.create(customer, Direction.RECEIVED, rupees(500), today, null, null)

            assertNull(summaries.observeSummary(shop, SummaryPeriod.MONTH).first().averageRepaymentDays)
        }

    /**
     * Matching is per customer and then pooled. FIFO across two customers would settle one man's
     * debt with another man's payment, which is not a repayment cycle.
     */
    @Test
    fun theSummaryPoolsCyclesAcrossCustomersWithoutMatchingAcrossThem() =
        runBlocking {
            val shop = seedShop()
            val first = customers.create(shop, "First", null)
            val second = customers.create(shop, "Second", null)

            entries.create(first, Direction.GIVEN, rupees(100), today.minusDays(10), null, null)
            entries.create(first, Direction.RECEIVED, rupees(100), today, null, null)
            entries.create(second, Direction.GIVEN, rupees(100), today.minusDays(20), null, null)
            entries.create(second, Direction.RECEIVED, rupees(100), today, null, null)

            assertEquals(15, summaries.observeSummary(shop, SummaryPeriod.MONTH).first().averageRepaymentDays)
        }

    @Test
    fun aCycleBelongsToThePeriodItsRepaymentLandedIn() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null)
            // Two debts from earlier in the month, both repaid today.
            entries.create(customer, Direction.GIVEN, rupees(100), today.minusDays(10), null, null)
            entries.create(customer, Direction.RECEIVED, rupees(100), today, null, null)
            entries.create(customer, Direction.GIVEN, rupees(100), today.minusDays(20), null, null)
            entries.create(customer, Direction.RECEIVED, rupees(100), today, null, null)

            assertEquals(
                "both repayments landed today, so today's summary carries them",
                15,
                summaries.observeSummary(shop, SummaryPeriod.TODAY).first().averageRepaymentDays,
            )
        }

    @Test
    fun anOpeningBalanceIsGivenAndCountsTowardsTheBalance() =
        runBlocking {
            val shop = seedShop()
            val customer =
                customers.create(shop, "C", null, openingBalancePaise = rupees(400), openingBalanceDate = today.minusDays(3))

            val opening = entryRows(customer, false).single()
            assertEquals(EntryKind.OPENING_BALANCE, opening.kind)
            assertEquals(Direction.GIVEN, opening.direction)
            assertEquals(today.minusDays(3), opening.entryDate)
            assertEquals(rupees(400), entries.observeBalance(customer).first())
        }

    @Test
    fun aCustomerWithNoOpeningBalanceGetsNoEntry() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null)

            assertTrue(entryRows(customer, true).isEmpty())
            assertFalse(customers.hasOpeningBalance(customer))
        }

    @Test
    fun aZeroOpeningBalanceIsNotWritten() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null, openingBalancePaise = 0, openingBalanceDate = today)

            assertTrue(entryRows(customer, true).isEmpty())
        }

    /** §7.5: *"at most one per customer"*. */
    @Test
    fun onlyOneOpeningBalanceExistsPerCustomer() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null, openingBalancePaise = rupees(400), openingBalanceDate = today)

            assertTrue(customers.hasOpeningBalance(customer))
            assertEquals(
                1,
                entryRows(customer, true).count { it.kind == EntryKind.OPENING_BALANCE },
            )
        }

    /** §6: the entry's shop is taken from the customer, never from the caller. */
    @Test
    fun anEntryInheritsItsShopFromTheCustomer() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null)
            val entry = entries.create(customer, Direction.GIVEN, rupees(100), today, null, null)!!

            assertEquals(shop, database.entryDao().find(entry)!!.shopId)
        }

    /**
     * §14's grouping, asserted where a real ICU is running. `java.text.DecimalFormat` on a desktop
     * JDK cannot express Indian grouping at all, so this is the only place the rule can be checked.
     */
    @Test
    fun moneyUsesIndianLakhAndCroreGrouping() {
        fun digits(formatted: String) = formatted.filter { it.isDigit() || it == ',' || it == '.' }

        assertEquals("1,23,456", digits(Money.format(12_345_600)))
        assertEquals("1,23,45,678", digits(Money.format(1_234_567_800)))
        assertEquals("1,000", digits(Money.format(100_000)))
        assertEquals("999", digits(Money.format(99_900)))
        assertEquals("1,23,456.50", digits(Money.format(12_345_650)))
    }

    /** §14: Western Arabic digits in every locale, which the fixed `en-IN` formatter guarantees. */
    @Test
    fun moneyUsesWesternArabicDigits() {
        assertTrue(Money.format(12_345_600).any { it in '0'..'9' })
        assertFalse(Money.format(12_345_600).any { it in '०'..'९' })
    }
}
