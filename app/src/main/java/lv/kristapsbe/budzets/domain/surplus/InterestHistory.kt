package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.sumMoney
import java.time.YearMonth

/**
 * One month in the interest chart (Q70).
 *
 * @property amount the month's interest on debt: what its close charged, or for a month not closed,
 *   what closing it now would charge. Zero when there is none.
 * @property rate the rate behind [amount]: the one the closure locked (null if closed before interest
 *   existed), or today's for a month not closed.
 * @property pastYear [amount] and that of the 11 months before it, added up.
 * @property overall every month's interest up to and including this one.
 */
data class InterestMonth(
    val month: YearMonth,
    val amount: Money,
    val isClosed: Boolean,
    val rate: InterestRate?,
    val pastYear: Money,
    val overall: Money,
)

object InterestHistory {

    /** The window [InterestMonth.pastYear] adds up, the month itself included. */
    const val PAST_YEAR_MONTHS = 12

    /**
     * Each of [months] (oldest first, consecutive) as the interest chart shows it. A month in
     * [closedRates] (closed months, with the rate their closure recorded) takes what [charged] says
     * it was charged; any other month takes its [estimates] entry, at [currentRate]. Charges for
     * months before the first are in the totals from the start.
     */
    fun months(
        months: List<YearMonth>,
        charged: Map<YearMonth, Money>,
        estimates: Map<YearMonth, Money>,
        closedRates: Map<YearMonth, InterestRate?>,
        currentRate: InterestRate,
    ): List<InterestMonth> {
        val first = months.firstOrNull() ?: return emptyList()
        val amounts = charged.filterKeys { it < first }.toMutableMap()
        var overall = amounts.values.sumMoney()
        return months.map { month ->
            val isClosed = month in closedRates
            val amount = (if (isClosed) charged[month] else estimates[month]) ?: Money.ZERO
            amounts[month] = amount
            overall += amount
            val windowStart = month.minusMonths(PAST_YEAR_MONTHS - 1L)
            val pastYear = amounts.filterKeys { it in windowStart..month }.values.sumMoney()
            InterestMonth(month, amount, isClosed, if (isClosed) closedRates[month] else currentRate, pastYear, overall)
        }
    }
}
