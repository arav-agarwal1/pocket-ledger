package dev.pocketledger.app.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `docs/SPEC.md` §7.1's four mutations and §7.2's balance, and §19's *"Balance maths across edit,
 * delete and reverse chains."*
 *
 * The chain is where the bugs are. Each mutation is simple on its own; what breaks is an edit of a
 * reversed entry, or a delete of a superseded one, and the symptom is a wrong number at the top of
 * the merchant's screen with no error anywhere.
 */
@RunWith(AndroidJUnit4::class)
class LedgerMutationTest : LedgerTestBase() {
    private suspend fun newCustomer(): String = customers.create(seedShop(), "C", phoneE164 = null)

    private suspend fun balanceOf(customerId: String): Long = entries.observeBalance(customerId).first()

    @Test
    fun givenAndReceivedNetIntoTheBalance() =
        runBlocking {
            val customer = newCustomer()
            entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)
            entries.create(customer, Direction.RECEIVED, rupees(200), today, null, null)

            assertEquals(rupees(300), balanceOf(customer))
        }

    /** §7.2: positive is receivable, negative is payable. The merchant can be the one who owes. */
    @Test
    fun receivingMoreThanWasGivenMakesTheBalanceNegative() =
        runBlocking {
            val customer = newCustomer()
            entries.create(customer, Direction.GIVEN, rupees(100), today, null, null)
            entries.create(customer, Direction.RECEIVED, rupees(400), today, null, null)

            assertEquals(-rupees(300), balanceOf(customer))
        }

    /**
     * §7.1's `edit`: the old row is superseded and a **new** row replaces it. The balance must count
     * the replacement once and the superseded original not at all — counting both is how an edit
     * silently doubles an entry.
     */
    @Test
    fun editingAnEntryCountsTheReplacementOnlyOnce() =
        runBlocking {
            val customer = newCustomer()
            val original = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            assertEquals(rupees(500), balanceOf(customer))

            val replacement = entries.edit(original, Direction.GIVEN, rupees(700), today, null, null)!!

            assertEquals(rupees(700), balanceOf(customer))
            assertEquals(RecordStatus.SUPERSEDED, database.entryDao().find(original)!!.status)
            assertEquals(RecordStatus.ACTIVE, database.entryDao().find(replacement)!!.status)
            assertEquals(original, database.entryDao().find(replacement)!!.supersedesId)
        }

    /** Invariant 3: the superseded row is retained and reachable through its immutable chain. */
    @Test
    fun anEditedEntryIsRetainedOutsideTheLedgerAndReachableInHistory() =
        runBlocking {
            val customer = newCustomer()
            val original = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            val replacement = entries.edit(original, Direction.GIVEN, rupees(700), today, null, null)!!

            assertNotNull("the superseded row must stay on disk", database.entryDao().find(original))

            // Not mixed into the ordinary ledger, which would look like two money movements.
            listOf(false, true).forEach { includeRemoved ->
                val listed = entryRows(customer, includeRemoved)
                assertFalse(listed.any { it.id == original })
            }
            assertEquals(
                listOf(replacement, original),
                entries.observeEditHistory(replacement).first().map { it.id },
            )
        }

    @Test
    fun editingAnEntryTwiceLeavesOneActiveRowAndTwoSuperseded() =
        runBlocking {
            val customer = newCustomer()
            val first = entries.create(customer, Direction.GIVEN, rupees(100), today, null, null)!!
            val second = entries.edit(first, Direction.GIVEN, rupees(200), today, null, null)!!
            val third = entries.edit(second, Direction.GIVEN, rupees(300), today, null, null)!!

            assertEquals(rupees(300), balanceOf(customer))
            assertEquals(RecordStatus.SUPERSEDED, database.entryDao().find(first)!!.status)
            assertEquals(RecordStatus.SUPERSEDED, database.entryDao().find(second)!!.status)
            assertEquals(RecordStatus.ACTIVE, database.entryDao().find(third)!!.status)
            assertEquals(1, entryRows(customer, includeRemoved = true).size)
            assertEquals(
                "newest, previous, original",
                listOf(third, second, first),
                entries.observeEditHistory(third).first().map { it.id },
            )
        }

    /** §7.1's `delete`: status only, row retained. `entry_delete_confirm` promises exactly this. */
    @Test
    fun deletingAnEntryLeavesTheBalanceWithoutIt() =
        runBlocking {
            val customer = newCustomer()
            val entry = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!

            entries.delete(entry)

            assertEquals(0, balanceOf(customer))
            assertEquals(RecordStatus.DELETED, database.entryDao().find(entry)!!.status)
        }

    @Test
    fun aDeletedEntryIsVisibleByDefaultButCanBeHidden() =
        runBlocking {
            val customer = newCustomer()
            val entry = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            entries.delete(entry)

            assertTrue(entryRows(customer, includeRemoved = false).isEmpty())
            assertEquals(listOf(entry), entryRows(customer).map { it.id })
        }

    /**
     * §7.1's `reverse`: an opposite-direction row of the same amount, **both** left active. It is a
     * second real movement of money, not a correction of the first, so the khata shows two rows and
     * a zero balance.
     */
    @Test
    fun reversingAnEntryCancelsItAndLeavesBothRowsActive() =
        runBlocking {
            val customer = newCustomer()
            val original = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!

            val reversal = entries.reverse(original)!!

            assertEquals(0, balanceOf(customer))
            assertEquals(RecordStatus.ACTIVE, database.entryDao().find(original)!!.status)
            assertEquals(RecordStatus.ACTIVE, database.entryDao().find(reversal)!!.status)
            assertEquals(Direction.RECEIVED, database.entryDao().find(reversal)!!.direction)
            assertEquals(2, entryRows(customer, includeRemoved = false).size)
        }

    /** A reversal is its own entry, not an edit — nothing in the chain points back. */
    @Test
    fun aReversalDoesNotSupersedeWhatItCancels() =
        runBlocking {
            val customer = newCustomer()
            val original = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            val reversal = entries.reverse(original)!!

            assertNull(database.entryDao().find(reversal)!!.supersedesId)
        }

    /** Reversing an opening balance produces an ordinary entry — §7.5 allows only one per customer. */
    @Test
    fun reversingAnOpeningBalanceProducesANormalEntry() =
        runBlocking {
            val shop = seedShop()
            val customer = customers.create(shop, "C", null, openingBalancePaise = rupees(400), openingBalanceDate = today)
            val opening = entryRows(customer, false).single()

            val reversal = entries.reverse(opening.id)!!

            assertEquals(EntryKind.NORMAL, database.entryDao().find(reversal)!!.kind)
            assertEquals(0, balanceOf(customer))
        }

    @Test
    fun theWholeChainOfEditDeleteAndReverseLandsOnOneNumber() =
        runBlocking {
            val customer = newCustomer()

            // ₹500 out, corrected to ₹700.
            val lent = entries.create(customer, Direction.GIVEN, rupees(500), today, null, null)!!
            val corrected = entries.edit(lent, Direction.GIVEN, rupees(700), today, null, null)!!
            // ₹200 back.
            val repaid = entries.create(customer, Direction.RECEIVED, rupees(200), today, null, null)!!
            // That repayment was entered against the wrong customer: reverse it.
            entries.reverse(repaid)
            // And a stray ₹50 entry that should never have existed.
            val stray = entries.create(customer, Direction.GIVEN, rupees(50), today, null, null)!!
            entries.delete(stray)

            assertEquals("only the corrected ₹700 stands", rupees(700), balanceOf(customer))
            assertEquals(RecordStatus.ACTIVE, database.entryDao().find(corrected)!!.status)
        }

    @Test
    fun mutatingAnEntryThatDoesNotExistIsANoOpRatherThanACrash() =
        runBlocking {
            seedShop()
            assertNull(entries.edit("missing", Direction.GIVEN, rupees(1), today, null, null))
            assertNull(entries.reverse("missing"))
            assertNull(entries.create("no-such-customer", Direction.GIVEN, rupees(1), today, null, null))
        }
}
