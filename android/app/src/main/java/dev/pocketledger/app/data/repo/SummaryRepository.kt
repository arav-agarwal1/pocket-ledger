package dev.pocketledger.app.data.repo

import dev.pocketledger.app.data.local.dao.CustomerDao
import dev.pocketledger.app.data.local.dao.EntryDao
import dev.pocketledger.app.data.local.dao.RepaymentRow
import dev.pocketledger.app.domain.PeriodSummary
import dev.pocketledger.app.domain.RepaymentEntry
import dev.pocketledger.app.domain.ShopTotals
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.averageRepaymentDays
import dev.pocketledger.app.domain.matchRepayments
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `docs/SPEC.md` §7.4's hisaab screen and §7.2's shop totals.
 *
 * Every figure here comes out of local SQLite. Invariant 1 and D1 make that mandatory rather than
 * an optimisation: the summary is one of the two tabs P11 puts in the bottom nav, and it has to
 * render on a phone with no signal.
 */
@Singleton
class SummaryRepository
    @Inject
    constructor(
        private val entryDao: EntryDao,
        private val customerDao: CustomerDao,
        private val clock: Clock,
    ) {
        /**
         * §7.2's two shop-level figures, derived from the same per-customer balances the khata screen
         * lists. **Never netted into one number.**
         */
        fun observeShopTotals(shopId: String): Flow<ShopTotals> =
            customerDao.observeShopTotals(shopId).map { row ->
                ShopTotals(row.receivablePaise, row.payablePaise)
            }

        /**
         * §7.4 for one period.
         *
         * `today` is read when collection starts rather than when the flow is built, so a screen left
         * open across midnight picks the new day up on its next subscription. §7.4's boundaries are
         * calendar boundaries and there is nothing to recompute until one is crossed.
         */
        fun observeSummary(
            shopId: String,
            period: SummaryPeriod,
        ): Flow<PeriodSummary> =
            flow {
                val today = LocalDate.now(clock)
                val from = period.startDate(today)
                val to = period.endDate(today)
                emitAll(
                    combine(
                        entryDao.observePeriodTotals(shopId, from, to),
                        entryDao.observeShopRepaymentRows(shopId),
                    ) { totals, rows ->
                        PeriodSummary(
                            givenPaise = totals.givenPaise,
                            receivedPaise = totals.receivedPaise,
                            averageRepaymentDays = averageRepaymentInPeriod(rows, from, to),
                        )
                    },
                )
            }

        /**
         * §7.3 across a whole shop, scoped to repayments that *landed* in the period.
         *
         * Two things here are interpretations of a spec that gives §7.3 per customer and §7.4 per
         * period, and never says how the two compose. Both are deliberate.
         *
         * 1. **Matching is per customer, then pooled.** FIFO across customers would settle one man's
         *    debt with another man's payment, which is not a repayment cycle — it is an accounting
         *    error that happens to produce a number.
         * 2. **A pair belongs to the period its `received` date falls in.** A debt from June repaid in
         *    July is a July repayment; that is when the money came back, and the whole point of the
         *    figure (S5) is how long the merchant waited for it.
         *
         * The two-settled-cycle floor of §7.3 applies to the pooled result, so a quiet week hides the
         * row rather than reporting a single customer's habit as the shop's.
         */
        private fun averageRepaymentInPeriod(
            rows: List<RepaymentRow>,
            from: LocalDate,
            to: LocalDate,
        ): Int? {
            val pairs =
                rows
                    .groupBy { it.customerId }
                    .flatMap { (_, customerRows) ->
                        matchRepayments(
                            customerRows.map { RepaymentEntry(it.entryDate, it.direction, it.amountPaise) },
                        )
                    }.filter { it.receivedDate >= from && it.receivedDate <= to }
            return averageRepaymentDays(pairs)
        }
    }
