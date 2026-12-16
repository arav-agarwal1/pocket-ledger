package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.dao.ShopDao
import dev.pocketledger.app.domain.CustomerStatement
import dev.pocketledger.app.domain.ShopStatement
import dev.pocketledger.app.domain.ShopStatementLine
import dev.pocketledger.app.domain.ShopTotals
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.buildCustomerStatement
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Assembles `docs/SPEC.md` §8.1's two statements out of local SQLite.
 *
 * Entirely local, and P13 says why: *"Statement PDF generated on the device — no server cost, works
 * offline, no ledger data leaves the phone to be formatted."* Invariant 1 adds the harder
 * constraint: a merchant standing in his shop with no signal must still be able to hand a customer
 * a hisaab, because that is the moment the money comes back (§4's product loop).
 */
@Singleton
class StatementRepository
    @Inject
    constructor(
        private val shopDao: ShopDao,
        private val customerDao: CustomerDao,
        private val entryDao: EntryDao,
        private val summaryRepository: SummaryRepository,
        private val shopRepository: ShopRepository,
        private val clock: Clock,
    ) {
        /** §8.1's customer statement, or null if the customer is gone. */
        suspend fun customerStatement(customerId: String): CustomerStatement? {
            val customer = customerDao.find(customerId) ?: return null
            return buildCustomerStatement(
                shop = shopDao.find(customer.shopId),
                customer = customer,
                // Every status: §8.1's exclusion rule is applied by the builder, where it is tested.
                entries = entryDao.allForCustomer(customerId),
                generatedOn = LocalDate.now(clock),
            )
        }

        /** §8.1's shop summary for one of §7.4's periods, or null with no active shop. */
        suspend fun shopStatement(period: SummaryPeriod): ShopStatement? {
            val shopId = shopRepository.activeShopId() ?: return null
            val shop = shopDao.find(shopId) ?: return null
            val balances = customerDao.balancesOnce(shopId)

            return ShopStatement(
                shopName = shop.name,
                shopCity = shop.city,
                period = period,
                summary = summaryRepository.observeSummary(shopId, period).first(),
                // §7.2: two figures, never netted. The same pair the khata header carries.
                totals = ShopTotals.of(balances.map { it.balancePaise }),
                customers =
                    balances.map { ShopStatementLine(customerName = it.name, balancePaise = it.balancePaise) },
                generatedOn = LocalDate.now(clock),
            )
        }
    }
