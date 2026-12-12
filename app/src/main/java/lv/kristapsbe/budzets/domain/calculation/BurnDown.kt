package lv.kristapsbe.budzets.domain.calculation

import lv.kristapsbe.budzets.domain.forecast.Estimate
import lv.kristapsbe.budzets.domain.forecast.MonthEnd
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.sumMoney
import lv.kristapsbe.budzets.domain.surplus.Boost
import lv.kristapsbe.budzets.domain.surplus.BoostStatus
import lv.kristapsbe.budzets.domain.surplus.LedgerEntry
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * One day of a [BurnDown].
 *
 * @property available what the month can spend once this day's boosts and pay-offs are in: the
 *   start plus every boost added and all debt paid off up to and including this day.
 * @property boostAdded the boosts added on this day; already part of [available].
 * @property spent what was spent on this day.
 * @property left what is left at the end of the day: [available] less everything spent so far.
 * @property oneOffAdded the one-off boosts added for the month on this day (Q60). They went to the
 *   surplus, not the budget (Q29), so they are in neither [available] nor [left]. One that paid
 *   off debt in Unallocated is in [paidOff] too, for what it paid off.
 * @property paidOff how much the debt fell on this day (Q66), drawn as a boost is; already part of
 *   [available].
 * @property owed the debt still owed at the end of the day: [BurnDown.debt] less everything paid
 *   off so far.
 */
data class BurnDownDay(
    val day: Int,
    val available: Money,
    val boostAdded: Money,
    val spent: Money,
    val left: Money,
    val oneOffAdded: Money = Money.ZERO,
    val paidOff: Money = Money.ZERO,
    val owed: Money = Money.ZERO,
) {
    /** How far the line steps up at the start of the day: its boosts and pay-offs. */
    val rise: Money get() = boostAdded + paidOff
}

/**
 * What is left of a month's budget, day by day (Q50–Q52): it starts at what the month can spend on
 * its first day, falls with each day's spending and rises on the day a boost is added or debt is
 * paid off (Q66).
 *
 * @property start what the month could spend before its first day: the base budget and the boosts
 *   added before the month began, less [debt].
 * @property debt the debt taken out of the month when it started (Q43): what is still owed and
 *   everything paid off since the 1st. Zero except in the open month under way.
 * @property days from day 1 to today in the month under way, or to the month's end in a past month.
 * @property projection in the month under way, what will likely be left at the end of each day
 *   from the last one in [days] to the month's end (Q53); null without a forecast.
 */
data class BurnDown(
    val month: YearMonth,
    val start: Money,
    val debt: Money,
    val days: List<BurnDownDay>,
    val projection: List<Estimate>? = null,
) {
    val daysInMonth: Int get() = month.lengthOfMonth()

    /** What is left after the last day shown; the Overview's "left" in the month under way. */
    val left: Money get() = days.lastOrNull()?.left ?: start

    /** Boosts added during the month, after it started. */
    val boostsAdded: Money get() = days.map { it.boostAdded }.sumMoney()

    /** Debt paid off during the month, after it started (Q66). */
    val paidOff: Money get() = days.map { it.paidOff }.sumMoney()

    /** The debt still owed after the last day shown; what the Overview takes out of the month. */
    val owed: Money get() = days.lastOrNull()?.owed ?: debt

    /** One-off boosts for the month, those added before it started included (on day 1); in the surplus, not the line (Q60). */
    val oneOffsAdded: Money get() = days.map { it.oneOffAdded }.sumMoney()

    /** What the month can spend now: the start and every boost and pay-off since. */
    val available: Money get() = days.lastOrNull()?.available ?: start

    /** Whether every day of the month is shown. */
    val isComplete: Boolean get() = days.size == daysInMonth

    /**
     * The pace guide as an amount left (Q51): what would be left after [elapsed] days spending the
     * budget evenly over the month, from [available] (what the month can spend, debt taken out)
     * while [owed] is still owed.
     *
     * Without debt it spends [available] and reaches zero at the month's end. On today it is then
     * the Overview's pace guide, rounded the same way, so the two agree on whether spending is ahead.
     *
     * With debt (Q57) it spends the budget before debt, [available] + [owed], so it ends the month
     * at the debt still owed: ending above it means the month itself came out ahead. It never goes
     * below that, and it no longer matches the Overview's pace guide, which spends [available]. A
     * pay-off (Q66) leaves the budget before debt as it was, so it raises the guide by all of it.
     */
    fun guide(available: Money, owed: Money, elapsed: Int): Money =
        available - PaceCalculator.expectedSpend(available + owed, elapsed, daysInMonth)

    /** The guide after [elapsed] days from what the month has after the last day shown. */
    fun guide(elapsed: Int): Money = guide(available, owed, elapsed)

    /** The guide at the end of [day], or after [elapsed] days from what the month has then. */
    fun guide(day: BurnDownDay, elapsed: Int = day.day): Money = guide(day.available, day.owed, elapsed)

    /** What will likely be left at the month's end; null without a [projection]. */
    val likelyLeft: Estimate? get() = projection?.lastOrNull()

    /**
     * With [monthEnd]'s spending to come taken off what is [left] now. Spending more leaves less,
     * so each range turns round. Only for the month [monthEnd] is about, from its last day shown.
     */
    fun withProjection(monthEnd: MonthEnd): BurnDown {
        if (monthEnd.month != month || monthEnd.today != days.size) return this
        val spent = monthEnd.spentSoFar
        return copy(projection = monthEnd.path.map { Estimate(left - (it.expected - spent), left - (it.high - spent), left - (it.low - spent)) })
    }
}

object BurnDownCalculator {

    /**
     * [summary]'s month as a [BurnDown], or null when it has no budget (as the pace guide has
     * none). [summary] is the month as the Overview sees it, debt already taken out where Q43 says
     * so (`MonthSummaryCalculator.withDebt`), so the last day ends at its `overallLeft`.
     *
     * A boost counts from the day it was added in [zone]. One added before the month is in the
     * start; one dated after the last day shown (only after a clock change) counts on that day.
     * Released boosts are left out, as the summary leaves them out.
     *
     * [oneOffs] are the month's one-off boosts still in place (`SurplusLedger.activeOneOffs`). They
     * change no budget figure (Q29), so they don't move the line; each is only marked on the day it
     * was added (Q60), one added before the month on day 1 and one dated after the last day shown on
     * that day. Entries for other months are skipped.
     *
     * [paidOff] is how much the debt fell on each day (`SurplusLedger.paidOff`), only for a month
     * that carries debt (`MonthSummaryCalculator.carriesDebt`); empty for any other. Each fall
     * steps the line up on its day, as a boost does (Q66), and is put on a day the same way. So
     * [BurnDown.debt] is what [summary] still owes plus what was paid off: the debt the month
     * started with.
     *
     * [dailySpending] may hold other months' days; only [summary]'s are read. Spending dated after
     * today counts on today, as the daily amount counts it as already spent (Q34). A month after
     * today's has no days yet.
     */
    fun of(
        summary: MonthSummary,
        boosts: Iterable<Boost>,
        dailySpending: Map<LocalDate, Money>,
        today: LocalDate,
        zone: ZoneId,
        oneOffs: Iterable<LedgerEntry> = emptyList(),
        paidOff: Map<LocalDate, Money> = emptyMap(),
    ): BurnDown? {
        if (!summary.overallEffective.isPositive) return null
        val month = summary.month
        val lastDay = PaceCalculator.daysElapsed(month, today)
        val first = month.atDay(1)

        // Indexed by day of the month; index 0 is unused.
        val added = MutableList(lastDay + 1) { Money.ZERO }
        val spent = MutableList(lastDay + 1) { Money.ZERO }
        val oneOffAdded = MutableList(lastDay + 1) { Money.ZERO }
        val paid = MutableList(lastDay + 1) { Money.ZERO }
        if (lastDay > 0) {
            /** The day [date] counts on; null before the month began, when it is in the start. */
            fun dayOf(date: LocalDate): Int? = when {
                date < first -> null
                YearMonth.from(date) == month -> minOf(date.dayOfMonth, lastDay)
                else -> lastDay
            }
            for (boost in boosts) {
                if (boost.targetMonth != month || boost.status != BoostStatus.ACTIVE) continue
                val day = dayOf(boost.createdAt.atZone(zone).toLocalDate()) ?: continue
                added[day] += boost.amount
            }
            for ((date, amount) in paidOff) {
                val day = dayOf(date) ?: continue
                paid[day] += amount
            }
            for (oneOff in oneOffs) {
                if (oneOff.targetMonth != month) continue
                val day = dayOf(oneOff.createdAt.atZone(zone).toLocalDate()) ?: 1
                oneOffAdded[day] += oneOff.amount
            }
            for ((date, amount) in dailySpending) {
                if (YearMonth.from(date) != month) continue
                val day = minOf(date.dayOfMonth, lastDay)
                spent[day] += amount
            }
        }

        // What the month can spend now, less what was added and paid off during it, is what it
        // started with; and what it still owes, with what was paid off, is the debt it started with.
        val paidTotal = paid.sumMoney()
        val start = summary.overallAvailable - added.sumMoney() - paidTotal
        val debt = summary.debt + paidTotal
        var available = start
        var left = start
        var owed = debt
        val days = (1..lastDay).map { day ->
            available += added[day] + paid[day]
            left += added[day] + paid[day] - spent[day]
            owed -= paid[day]
            BurnDownDay(day, available, added[day], spent[day], left, oneOffAdded[day], paid[day], owed)
        }
        return BurnDown(month, start, debt, days)
    }
}
