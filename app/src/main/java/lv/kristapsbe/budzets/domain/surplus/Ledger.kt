package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.model.BoostId
import lv.kristapsbe.budzets.domain.model.CategoryId
import lv.kristapsbe.budzets.domain.model.LedgerEntryId
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.model.sumMoney
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

enum class LedgerEntryType(val sign: Int, val isClosure: Boolean = false, val isInterest: Boolean = false) {
    /** Unspent budget when a month is first closed. */
    FINALIZE_CREDIT(+1, isClosure = true),

    /** A category's overspend when a month is first closed. It may push the balance negative. */
    FINALIZE_DEBIT(-1, isClosure = true),

    /** Delta posted when a month is re-closed after changes, or reversed on reopen. */
    ADJUSTMENT_CREDIT(+1, isClosure = true),
    ADJUSTMENT_DEBIT(-1, isClosure = true),

    TRANSFER_OUT(-1),
    TRANSFER_IN(+1),

    /** Surplus reserved to fund a month-specific category boost. */
    BOOST_RESERVE(-1),

    /** A released boost returns its reservation. */
    BOOST_RELEASE(+1),

    /** Money from outside the budget, added to a month. It starts in the unallocated pocket. */
    ONE_OFF_CREDIT(+1),

    /** A removed one-off boost takes its money back out. */
    ONE_OFF_REVERSAL(-1),

    /**
     * Interest on the debt a pocket carried through a month (Q67), charged when the month is
     * closed. Not a closure entry, so closing again never reconciles it away.
     */
    INTEREST_CHARGE(-1, isInterest = true),

    /** Reopening the month takes its interest back (Q68). */
    INTEREST_REVERSAL(+1, isInterest = true),
    ;

    /** Closes and interest belong to their [LedgerEntry.sourceMonth], whenever they were recorded. */
    val belongsToSourceMonth: Boolean get() = isClosure || isInterest
}

/**
 * Append-only surplus ledger entry. [amount] is always positive; [type] decides the direction.
 * Closure and interest entries carry [sourceMonth]; boost entries carry [targetMonth] and
 * [boostId]; one-off entries carry [targetMonth].
 */
data class LedgerEntry(
    val id: LedgerEntryId,
    val type: LedgerEntryType,
    val pocket: SurplusPocket,
    val amount: Money,
    val createdAt: Instant,
    val sourceMonth: YearMonth? = null,
    val targetMonth: YearMonth? = null,
    val relatedEntryId: LedgerEntryId? = null,
    val boostId: BoostId? = null,
    val note: String? = null,
) {
    init {
        require(amount.isPositive) { "ledger amounts must be positive" }
    }

    val signedAmount: Money get() = if (type.sign > 0) amount else -amount
}

enum class BoostStatus { ACTIVE, RELEASED }

/** Extra spending capacity for one category in one month, funded from [source]. */
data class Boost(
    val id: BoostId,
    val targetMonth: YearMonth,
    val destination: CategoryId,
    val source: SurplusPocket,
    val amount: Money,
    val status: BoostStatus,
    val reserveEntryId: LedgerEntryId,
    val createdAt: Instant,
    val releasedAt: Instant? = null,
)

/**
 * Where a pocket's balance came from, so "available", "moved" and "reserved for a boost" are
 * never confused (spec §7.5). All values are signed; [available] is their sum.
 */
data class PocketBreakdown(
    /** Net of month closes: unspent budget minus overspend, including adjustments and reopens. */
    val fromClosing: Money = Money.ZERO,
    /** Net of transfers in and out. */
    val moved: Money = Money.ZERO,
    /** Net reserved for boosts (reservations minus releases); zero or negative. */
    val boosts: Money = Money.ZERO,
    /** Net of one-off boosts still in place. */
    val oneOff: Money = Money.ZERO,
    /** Net interest charged on debt (Q67); zero or negative. */
    val interest: Money = Money.ZERO,
) {
    val available: Money get() = fromClosing + moved + boosts + oneOff + interest
}

/** Balances are always derived from the entries and never stored separately. */
object SurplusLedger {

    fun breakdown(entries: Iterable<LedgerEntry>): Map<SurplusPocket, PocketBreakdown> =
        entries.groupBy { it.pocket }.mapValues { (_, list) ->
            fun net(filter: (LedgerEntryType) -> Boolean) = list.filter { filter(it.type) }.map { it.signedAmount }.sumMoney()
            PocketBreakdown(
                fromClosing = net { it.isClosure },
                moved = net { it == LedgerEntryType.TRANSFER_IN || it == LedgerEntryType.TRANSFER_OUT },
                boosts = net { it == LedgerEntryType.BOOST_RESERVE || it == LedgerEntryType.BOOST_RELEASE },
                oneOff = net { it == LedgerEntryType.ONE_OFF_CREDIT || it == LedgerEntryType.ONE_OFF_REVERSAL },
                interest = net { it.isInterest },
            )
        }

    fun balances(entries: Iterable<LedgerEntry>): Map<SurplusPocket, Money> =
        entries.groupBy { it.pocket }.mapValues { (_, list) -> list.map { it.signedAmount }.sumMoney() }

    fun balance(entries: Iterable<LedgerEntry>, pocket: SurplusPocket): Money =
        entries.filter { it.pocket == pocket }.map { it.signedAmount }.sumMoney()

    /** What each pocket below zero owes, as a positive amount (Q43). Other pockets are omitted. */
    fun debts(balances: Map<SurplusPocket, Money>): Map<SurplusPocket, Money> =
        balances.filterValues { it.isNegative }.mapValues { (_, balance) -> -balance }

    /** The pockets above zero, added up. Debt isn't netted against it: one pocket's savings don't pay another's debt. */
    fun saved(balances: Map<SurplusPocket, Money>): Money = balances.values.filter { it.isPositive }.sumMoney()

    /** Everything owed: [debts], added up. */
    fun owed(balances: Map<SurplusPocket, Money>): Money = debts(balances).values.sumMoney()

    /** Net effect, per pocket, of every closure entry for [month]. Zero pockets are omitted. */
    fun closureNet(entries: Iterable<LedgerEntry>, month: YearMonth): Map<SurplusPocket, Money> =
        balances(entries.filter { it.type.isClosure && it.sourceMonth == month }).filterValues { !it.isZero }

    /**
     * Net interest charged for [month] (Q67), per pocket, as signed amounts: below zero while it
     * stands, and omitted once a reopen has taken it back (Q68).
     */
    fun interestNet(entries: Iterable<LedgerEntry>, month: YearMonth): Map<SurplusPocket, Money> =
        balances(entries.filter { it.type.isInterest && it.sourceMonth == month }).filterValues { !it.isZero }

    /** The interest charged for each month that has some, as positive amounts. */
    fun interestByMonth(entries: Iterable<LedgerEntry>): Map<YearMonth, Money> =
        entries.filter { it.type.isInterest && it.sourceMonth != null }
            .groupBy { it.sourceMonth!! }
            .mapValues { (_, list) -> -list.map { it.signedAmount }.sumMoney() }
            .filterValues { !it.isZero }

    /** Where [pocket]'s money counts: a deleted category's pocket has merged into Unallocated. */
    fun effectivePocket(pocket: SurplusPocket, deleted: Set<CategoryId>): SurplusPocket =
        if (pocket is SurplusPocket.Category && pocket.id in deleted) SurplusPocket.Unallocated else pocket

    /**
     * [entries] as balances see them, per [effectivePocket]. Entries stay on their own pocket in
     * the ledger, so what a month's closes recorded doesn't change when a category is deleted.
     * Closing and reviewing therefore use the raw entries; only balances use this view.
     */
    fun merged(entries: List<LedgerEntry>, deleted: Set<CategoryId>): List<LedgerEntry> =
        if (deleted.isEmpty()) entries else entries.map { it.copy(pocket = effectivePocket(it.pocket, deleted)) }

    /**
     * The entries that make up the pockets at the end of [month] (Q63), for a closed month's figures.
     *
     * An entry counts if it belongs to [month] or an earlier one, whenever it was recorded: a close
     * or interest by its [LedgerEntry.sourceMonth], a boost or one-off boost by its
     * [LedgerEntry.targetMonth], as [SurplusHistory] counts them. So does any other entry recorded
     * by the month's last day in [zone]: transfers, and boosts and one-offs for later months. A
     * close or interest of a later month never counts. A pay-off made after the month ended is the
     * next month's, even before the month was closed, and money that came in later to cover the
     * month shows as debt at its end.
     */
    fun atEndOf(entries: List<LedgerEntry>, month: YearMonth, zone: ZoneId): List<LedgerEntry> {
        val end = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant()
        return entries.filter { entry ->
            val belongsTo = if (entry.type.belongsToSourceMonth) entry.sourceMonth else entry.targetMonth
            when {
                belongsTo != null && belongsTo <= month -> true
                entry.type.belongsToSourceMonth -> false
                else -> entry.createdAt < end
            }
        }
    }

    /**
     * How much the debt ([owed]) fell on each day of [month] in [zone] (Q66), for the burn-down to
     * step up on, as it does for a boost. [entries] are as balances see them ([merged]).
     *
     * Closes, and the interest charged with them (Q67), are carried in whenever they were recorded:
     * the debt an earlier month left is in the month's start, not a step. So is everything else recorded before the month's first day. Each
     * later day's other entries then apply in turn: pay-offs and other moves into a pocket in debt,
     * a one-off boost while Unallocated is in debt, a released boost going back to a pocket in debt.
     *
     * Only days on which the debt fell are listed. It can rise only because a close recorded later
     * is counted first (a pocket emptied by a move, then pushed below zero by the close). Such a
     * rise is left in the start, so the start less the steps still ends at today's debt.
     */
    fun paidOff(entries: List<LedgerEntry>, month: YearMonth, zone: ZoneId): Map<LocalDate, Money> {
        val first = month.atDay(1).atStartOfDay(zone).toInstant()
        val (carried, later) = entries.partition { it.type.belongsToSourceMonth || it.createdAt < first }
        val balances = balances(carried).toMutableMap()
        val falls = mutableMapOf<LocalDate, Money>()
        for ((date, day) in later.groupBy { it.createdAt.atZone(zone).toLocalDate() }.toSortedMap()) {
            val before = owed(balances)
            for (entry in day) balances[entry.pocket] = (balances[entry.pocket] ?: Money.ZERO) + entry.signedAmount
            val fall = before - owed(balances)
            if (fall.isPositive) falls[date] = fall
        }
        return falls
    }

    /** One-off boosts that haven't been removed, oldest first. */
    fun activeOneOffs(entries: Iterable<LedgerEntry>): List<LedgerEntry> {
        val list = entries.toList()
        val removed = list.filter { it.type == LedgerEntryType.ONE_OFF_REVERSAL }.mapNotNull { it.relatedEntryId }.toSet()
        return list.filter { it.type == LedgerEntryType.ONE_OFF_CREDIT && it.id !in removed }
    }
}
