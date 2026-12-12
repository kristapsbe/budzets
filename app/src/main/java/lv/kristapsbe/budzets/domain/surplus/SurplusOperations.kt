package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.model.BoostId
import lv.kristapsbe.budzets.domain.model.CategoryId
import lv.kristapsbe.budzets.domain.model.LedgerEntryId
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.Outcome
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import java.time.Instant
import java.time.YearMonth

sealed interface SurplusError {
    data object NotPositive : SurplusError
    data object SamePocket : SurplusError
    data class InsufficientSurplus(val available: Money) : SurplusError
    data object MonthInPast : SurplusError
    data object MonthClosed : SurplusError
    data object AlreadyReleased : SurplusError
    data object AlreadyRemoved : SurplusError
}

data class BoostAllocation(val boost: Boost, val entry: LedgerEntry)
data class BoostRelease(val boost: Boost, val entry: LedgerEntry)

/**
 * Pure planning of surplus movements. Each successful result is a set of records that the
 * persistence layer must commit in a single transaction. Nothing is written here.
 */
class SurplusOperations(
    private val newId: () -> String,
    private val now: () -> Instant,
) {

    /** Moves surplus between pockets. Returns the two linked legs (out, in). */
    fun transfer(
        ledger: List<LedgerEntry>,
        from: SurplusPocket,
        to: SurplusPocket,
        amount: Money,
        note: String? = null,
    ): Outcome<List<LedgerEntry>, SurplusError> {
        if (!amount.isPositive) return Outcome.Err(SurplusError.NotPositive)
        if (from == to) return Outcome.Err(SurplusError.SamePocket)
        checkAvailable(ledger, from, amount)?.let { return Outcome.Err(it) }

        return Outcome.Ok(legs(from, to, amount, now(), note))
    }

    /**
     * Moves [amount] into [to] from the saved surplus as a whole (Q47), per [SurplusDraw.plan]:
     * Unallocated first, then the fullest pockets. Returns two linked legs per pocket that gives,
     * all at the same time and with the same note.
     */
    fun transferFromAll(
        ledger: List<LedgerEntry>,
        to: SurplusPocket,
        amount: Money,
        note: String? = null,
    ): Outcome<List<LedgerEntry>, SurplusError> {
        if (!amount.isPositive) return Outcome.Err(SurplusError.NotPositive)
        val balances = SurplusLedger.balances(ledger)
        val plan = SurplusDraw.plan(balances, to, amount)
            ?: return Outcome.Err(SurplusError.InsufficientSurplus(SurplusDraw.available(balances, to)))
        val at = now()
        return Outcome.Ok(plan.flatMap { (from, part) -> legs(from, to, part, at, note) })
    }

    /** One transfer's two linked legs (out, in). */
    private fun legs(from: SurplusPocket, to: SurplusPocket, amount: Money, at: Instant, note: String?): List<LedgerEntry> {
        val outId = LedgerEntryId(newId())
        val inId = LedgerEntryId(newId())
        return listOf(
            LedgerEntry(outId, LedgerEntryType.TRANSFER_OUT, from, amount, at, relatedEntryId = inId, note = note),
            LedgerEntry(inId, LedgerEntryType.TRANSFER_IN, to, amount, at, relatedEntryId = outId, note = note),
        )
    }

    /**
     * Reserves surplus from [source] to raise [destination]'s budget for [month]. Allowed for the
     * current month and future months that are not closed. The reservation lowers the source
     * balance, so the same surplus can't be allocated twice.
     */
    fun allocateBoost(
        ledger: List<LedgerEntry>,
        source: SurplusPocket,
        destination: CategoryId,
        month: YearMonth,
        amount: Money,
        currentMonth: YearMonth,
        closedMonths: Set<YearMonth>,
        note: String? = null,
    ): Outcome<BoostAllocation, SurplusError> {
        boostRefusal(amount, month, currentMonth, closedMonths)?.let { return Outcome.Err(it) }
        checkAvailable(ledger, source, amount)?.let { return Outcome.Err(it) }
        return Outcome.Ok(boostAllocation(source, destination, month, amount, now(), note))
    }

    /**
     * Boosts [destination] for [month] with [amount] from the saved surplus as a whole (Q59), per
     * [SurplusDraw.plan] with the category's own pocket giving first. One ordinary boost per pocket
     * that gives, all at the same time and with the same note, so each is released on its own.
     */
    fun allocateBoostFromAll(
        ledger: List<LedgerEntry>,
        destination: CategoryId,
        month: YearMonth,
        amount: Money,
        currentMonth: YearMonth,
        closedMonths: Set<YearMonth>,
        note: String? = null,
    ): Outcome<List<BoostAllocation>, SurplusError> {
        boostRefusal(amount, month, currentMonth, closedMonths)?.let { return Outcome.Err(it) }
        val balances = SurplusLedger.balances(ledger)
        val plan = SurplusDraw.plan(balances, to = null, amount, first = SurplusPocket.Category(destination))
            ?: return Outcome.Err(SurplusError.InsufficientSurplus(SurplusDraw.available(balances, to = null)))
        val at = now()
        return Outcome.Ok(plan.map { (source, part) -> boostAllocation(source, destination, month, part, at, note) })
    }

    private fun boostRefusal(amount: Money, month: YearMonth, currentMonth: YearMonth, closedMonths: Set<YearMonth>): SurplusError? = when {
        !amount.isPositive -> SurplusError.NotPositive
        month < currentMonth -> SurplusError.MonthInPast
        month in closedMonths -> SurplusError.MonthClosed
        else -> null
    }

    private fun boostAllocation(
        source: SurplusPocket,
        destination: CategoryId,
        month: YearMonth,
        amount: Money,
        at: Instant,
        note: String?,
    ): BoostAllocation {
        val boostId = BoostId(newId())
        val entryId = LedgerEntryId(newId())
        val entry = LedgerEntry(
            entryId, LedgerEntryType.BOOST_RESERVE, source, amount, at,
            targetMonth = month, boostId = boostId, note = note,
        )
        val boost = Boost(boostId, month, destination, source, amount, BoostStatus.ACTIVE, entryId, at)
        return BoostAllocation(boost, entry)
    }

    /** Cancels a boost whose month is not closed and returns the reservation to its source pocket. */
    fun releaseBoost(boost: Boost, closedMonths: Set<YearMonth>): Outcome<BoostRelease, SurplusError> {
        if (boost.status == BoostStatus.RELEASED) return Outcome.Err(SurplusError.AlreadyReleased)
        if (boost.targetMonth in closedMonths) return Outcome.Err(SurplusError.MonthClosed)

        val at = now()
        val entry = LedgerEntry(
            LedgerEntryId(newId()), LedgerEntryType.BOOST_RELEASE, boost.source, boost.amount, at,
            targetMonth = boost.targetMonth, relatedEntryId = boost.reserveEntryId, boostId = boost.id,
        )
        return Outcome.Ok(BoostRelease(boost.copy(status = BoostStatus.RELEASED, releasedAt = at), entry))
    }

    /**
     * Adds money from outside the budget to [month]. It goes straight into the unallocated pocket,
     * so it can be moved or used for a boost at once, and changes no budget until it is. Any month
     * that isn't closed can take one.
     */
    fun addOneOff(
        month: YearMonth,
        amount: Money,
        closedMonths: Set<YearMonth>,
        note: String? = null,
    ): Outcome<LedgerEntry, SurplusError> {
        if (!amount.isPositive) return Outcome.Err(SurplusError.NotPositive)
        if (month in closedMonths) return Outcome.Err(SurplusError.MonthClosed)
        val entry = LedgerEntry(
            LedgerEntryId(newId()), LedgerEntryType.ONE_OFF_CREDIT, SurplusPocket.Unallocated, amount, now(),
            targetMonth = month, note = note,
        )
        return Outcome.Ok(entry)
    }

    /** Takes a one-off boost back out, while its month is open and its money hasn't been used. */
    fun removeOneOff(ledger: List<LedgerEntry>, credit: LedgerEntry, closedMonths: Set<YearMonth>): Outcome<LedgerEntry, SurplusError> {
        if (ledger.any { it.type == LedgerEntryType.ONE_OFF_REVERSAL && it.relatedEntryId == credit.id }) {
            return Outcome.Err(SurplusError.AlreadyRemoved)
        }
        if (credit.targetMonth in closedMonths) return Outcome.Err(SurplusError.MonthClosed)
        checkAvailable(ledger, credit.pocket, credit.amount)?.let { return Outcome.Err(it) }

        val entry = LedgerEntry(
            LedgerEntryId(newId()), LedgerEntryType.ONE_OFF_REVERSAL, credit.pocket, credit.amount, now(),
            targetMonth = credit.targetMonth, relatedEntryId = credit.id,
        )
        return Outcome.Ok(entry)
    }

    private fun checkAvailable(ledger: List<LedgerEntry>, pocket: SurplusPocket, amount: Money): SurplusError? {
        val available = SurplusLedger.balance(ledger, pocket)
        return if (available < amount) SurplusError.InsufficientSurplus(available) else null
    }
}
