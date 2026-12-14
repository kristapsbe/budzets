package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.model.sumMoney
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * A month's interest on debt (Q67), at [rate].
 *
 * @property perPocket what each pocket in debt is charged (Q69), as positive amounts. A pocket
 *   whose interest rounds to nothing is left out.
 */
data class MonthInterest(
    val month: YearMonth,
    val rate: InterestRate,
    val perPocket: Map<SurplusPocket, Money>,
) {
    val total: Money get() = perPocket.values.sumMoney()
}

/**
 * A month's interest as the screens show it: what its close charged, at the rate locked then, or
 * for a month that isn't closed, what closing it now would charge at today's rate (Q67–Q68).
 *
 * @property rate null for a month closed before interest existed.
 * @property perPocket as in [MonthInterest]: positive amounts, pockets with none left out.
 */
data class InterestFigure(
    val amount: Money,
    val rate: InterestRate?,
    val isCharged: Boolean,
    val perPocket: Map<SurplusPocket, Money> = emptyMap(),
) {
    companion object {
        /** What a closed month's close charged; [rate] is the one its closure recorded. */
        fun charged(ledger: List<LedgerEntry>, month: YearMonth, rate: InterestRate?): InterestFigure {
            val perPocket = SurplusLedger.interestNet(ledger, month).mapValues { (_, net) -> -net }.filterValues { it.isPositive }
            return InterestFigure(perPocket.values.sumMoney(), rate, isCharged = true, perPocket)
        }

        /** What closing the month now would charge. */
        fun estimate(interest: MonthInterest): InterestFigure =
            InterestFigure(interest.total, interest.rate, isCharged = false, interest.perPocket)
    }
}

/** Interest on debt (Q67): what a month costs while a pocket stays below zero. */
object DebtInterest {

    /**
     * [month]'s interest at [rate]: per pocket, its debt at the end of each day of the month in
     * [zone], added up, times the yearly rate ÷ (12 × the month's days), rounded half up to the
     * minor unit. A debt that stays the same all month is charged exactly rate ÷ 12, and paying it
     * off part way through the month cuts the charge.
     *
     * [entries] are as balances see them ([SurplusLedger.merged]), so a deleted category's debt is
     * Unallocated's and charged there (Q69). The month starts from every close and interest charge
     * of an earlier month, whenever recorded, as the burn-down's start does ([SurplusLedger.paidOff]),
     * plus everything else recorded before its first day. Each day then takes the other entries
     * recorded on it. The month's own close and interest, and those of later months, never count:
     * the month's overspending is debt only from the next month on.
     *
     * Nothing has been recorded after today, so the days still to come stay at today's debt: for
     * the month under way this is an estimate, and closing it early charges that estimate.
     */
    fun forMonth(entries: List<LedgerEntry>, month: YearMonth, rate: InterestRate, zone: ZoneId): MonthInterest {
        if (rate.isOff) return MonthInterest(month, rate, emptyMap())
        val first = month.atDay(1).atStartOfDay(zone).toInstant()
        val counted = entries.filter { !it.type.belongsToSourceMonth || (it.sourceMonth != null && it.sourceMonth < month) }
        val (carried, later) = counted.partition { it.type.belongsToSourceMonth || it.createdAt < first }
        val balances = SurplusLedger.balances(carried).toMutableMap()
        val byDay: Map<LocalDate, List<LedgerEntry>> = later.groupBy { it.createdAt.atZone(zone).toLocalDate() }

        val days = month.lengthOfMonth()
        val owedDays = mutableMapOf<SurplusPocket, Long>()
        for (day in 1..days) {
            byDay[month.atDay(day)]?.forEach { entry ->
                balances[entry.pocket] = (balances[entry.pocket] ?: Money.ZERO) + entry.signedAmount
            }
            balances.forEach { (pocket, balance) ->
                if (balance.isNegative) owedDays[pocket] = Math.addExact(owedDays[pocket] ?: 0L, -balance.minor)
            }
        }

        val divisor = 12L * 10_000L * days
        val perPocket = owedDays.mapValues { (_, sum) ->
            val numerator = Math.multiplyExact(sum, rate.basisPoints.toLong())
            Money(Math.addExact(numerator, divisor / 2) / divisor)
        }.filterValues { it.isPositive }
        return MonthInterest(month, rate, perPocket)
    }
}
