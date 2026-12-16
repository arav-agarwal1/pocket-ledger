package dev.pocketledger.app.data

import androidx.room.withTransaction
import dev.pocketledger.app.data.local.LedgerDatabase
import dev.pocketledger.app.data.local.entity.AccountEntity
import dev.pocketledger.app.data.local.entity.CustomerEntity
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.domain.model.Direction
import java.time.Instant
import java.time.LocalDate

/** Repeatable large-ledger data: 100 parties and exactly 1,000 retained entry rows. */
internal object LedgerSeedFixture {
    const val ACCOUNT_ID = "00000000-0000-0000-0000-000000000001"
    const val SHOP_ID = "00000000-0000-0000-0000-000000000002"
    const val CUSTOMER_COUNT = 100
    const val ENTRY_COUNT = 1_000
    const val HOT_CUSTOMER_ENTRY_COUNT = 900

    suspend fun seed(database: LedgerDatabase): SeededLedger {
        val customers =
            List(CUSTOMER_COUNT) { index ->
                CustomerEntity(
                    id = customerId(index),
                    shopId = SHOP_ID,
                    name = "Party ${index.toString().padStart(3, '0')}",
                    phoneE164 = "+91900000${index.toString().padStart(4, '0')}",
                    createdAt = BASE_INSTANT.plusSeconds(index.toLong()),
                )
            }
        val entries = buildEntries(customers)
        check(entries.size == ENTRY_COUNT)

        database.withTransaction {
            database.accountDao().upsert(AccountEntity(id = ACCOUNT_ID, referralCode = "K7M2QP"))
            database.shopDao().upsert(
                ShopEntity(
                    id = SHOP_ID,
                    accountId = ACCOUNT_ID,
                    name = "Performance Fixture",
                    createdAt = BASE_INSTANT,
                ),
            )
            database.customerDao().upsertAll(customers)
            database.entryDao().upsertAll(entries)
        }
        return SeededLedger(customers, entries)
    }

    fun customerId(index: Int): String = "10000000-0000-0000-0000-${index.toString().padStart(12, '0')}"

    private fun buildEntries(customers: List<CustomerEntity>): List<EntryEntity> {
        var sequence = 0

        fun entry(
            customer: CustomerEntity,
            direction: Direction,
        ): EntryEntity {
            val index = sequence++
            return EntryEntity(
                id = "20000000-0000-0000-0000-${index.toString().padStart(12, '0')}",
                customerId = customer.id,
                shopId = SHOP_ID,
                direction = direction,
                amountPaise = (index % 97 + 1) * 100L,
                entryDate = BASE_DATE.minusDays((index % 30).toLong()),
                clientCreatedAt = BASE_INSTANT.plusSeconds(index.toLong()),
            )
        }

        return buildList {
            repeat(HOT_CUSTOMER_ENTRY_COUNT) {
                add(entry(customers.first(), Direction.GIVEN))
            }
            for (index in 1 until CUSTOMER_COUNT - 1) {
                add(entry(customers[index], Direction.GIVEN))
            }
            // The last party is settled and therefore exercises the settled-last sort in the
            // large fixture without changing the exact 1,000-row total.
            add(entry(customers.last(), Direction.GIVEN))
            val lent = last()
            add(
                entry(customers.last(), Direction.RECEIVED).copy(
                    amountPaise = lent.amountPaise,
                ),
            )
        }
    }

    data class SeededLedger(
        val customers: List<CustomerEntity>,
        val entries: List<EntryEntity>,
    )

    private val BASE_INSTANT = Instant.parse("2026-07-01T00:00:00Z")
    private val BASE_DATE = LocalDate.of(2026, 7, 1)
}
