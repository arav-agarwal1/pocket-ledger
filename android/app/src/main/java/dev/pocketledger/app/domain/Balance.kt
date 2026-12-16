package dev.pocketledger.app.domain

/*
 * `docs/SPEC.md` §7.2.
 *
 * ```sql
 * SELECT SUM(CASE WHEN direction='given' THEN amount_paise ELSE -amount_paise END)
 * FROM entry WHERE customer_id = ? AND status = 'active';
 * ```
 *
 * That query lives in `EntryDao`, because summing thousands of rows is SQLite's job. What lives
 * here is everything §7.2 says about the result, which SQL does not express: the sign convention,
 * the settled case, and the rule that a shop's two totals are never netted.
 *
 * Every figure is integer paise (invariant 10).
 */

/** §7.2: positive is receivable, negative is payable, zero is settled. */
fun isSettled(balancePaise: Long): Boolean = balancePaise == 0L

/**
 * §7.2 and P7. Sort key for the customer list: settled customers stay visible and go last, and
 * everyone else sorts by what they owe, descending.
 *
 * A customer the merchant owes money to (a negative balance) sorts below every customer who owes
 * him and above the settled ones. P7's question is "who owes me most", so the top of the list is
 * the largest receivable; a settled row carries no answer to that question at all, which is why
 * zero sorts last rather than in its natural numeric place.
 */
fun customerSortKey(balancePaise: Long): Pair<Int, Long> = (if (isSettled(balancePaise)) 1 else 0) to -balancePaise

/**
 * §7.2's shop totals. **Never netted into one figure** — a merchant with ₹10,000 out and ₹10,000
 * in is not a merchant with nothing happening, and one number would say he is.
 *
 * [receivablePaise] is the sum of the positive balances, [payablePaise] the absolute sum of the
 * negative ones. Both are non-negative; the labels `home_receivable` and `home_payable` carry the
 * direction.
 */
data class ShopTotals(
    val receivablePaise: Long,
    val payablePaise: Long,
) {
    companion object {
        val EMPTY = ShopTotals(0, 0)

        fun of(customerBalancesPaise: Iterable<Long>): ShopTotals {
            var receivable = 0L
            var payable = 0L
            for (balance in customerBalancesPaise) {
                if (balance > 0) receivable += balance else payable -= balance
            }
            return ShopTotals(receivablePaise = receivable, payablePaise = payable)
        }
    }
}
