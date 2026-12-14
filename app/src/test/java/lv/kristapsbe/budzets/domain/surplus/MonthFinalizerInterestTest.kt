package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.FIXED_NOW
import lv.kristapsbe.budzets.domain.FOOD
import lv.kristapsbe.budzets.domain.FOOD_POCKET
import lv.kristapsbe.budzets.domain.FUN_POCKET
import lv.kristapsbe.budzets.domain.SequentialIds
import lv.kristapsbe.budzets.domain.calculation.CategorySummary
import lv.kristapsbe.budzets.domain.calculation.MonthSummary
import lv.kristapsbe.budzets.domain.err
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.LedgerEntryId
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.ok
import lv.kristapsbe.budzets.domain.ym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Q67–Q68: interest on debt is charged when a month is closed, kept on a re-close, and given back on a reopen. */
class MonthFinalizerInterestTest {

    private val ids = SequentialIds()
    private val finalizer = MonthFinalizer(ids::next) { FIXED_NOW }
    private val february = ym("2026-02")
    private val march = ym("2026-03")
    private val current = ym("2026-04")
    private val twelve = InterestRate(1200)
    private val six = InterestRate(600)

    /** March: Food €500 with €400 spent. */
    private fun march(spent: Money = eur(400)) =
        MonthSummary(march, eur(500), false, mapOf(FOOD to CategorySummary(FOOD, eur(500), Money.ZERO, spent)))

    private fun interest(rate: InterestRate, vararg perPocket: Pair<SurplusPocket, Money>) = MonthInterest(march, rate, perPocket.toMap())

    private fun entriesOf(ledger: List<LedgerEntry>, type: LedgerEntryType) = ledger.filter { it.type == type }

    @Test
    fun `closing charges each pocket its interest for the month, and the closure keeps the rate`() {
        val result = finalizer.close(
            emptyList(), null, march(), current,
            interest(twelve, FOOD_POCKET to eur(1, 20), FUN_POCKET to eur(0, 30)),
        ).ok()

        val charges = entriesOf(result.entries, LedgerEntryType.INTEREST_CHARGE)
        assertEquals(mapOf(FOOD_POCKET to eur(1, 20), FUN_POCKET to eur(0, 30)), charges.associate { it.pocket to it.amount })
        assertTrue(charges.all { it.sourceMonth == march && it.createdAt == FIXED_NOW })
        assertEquals(twelve, result.closure.interestRate)
        // The close itself is as it was: €100 unspent in Food, less its interest.
        assertEquals(mapOf(FOOD_POCKET to eur(100)), SurplusLedger.closureNet(result.entries, march))
        assertEquals(eur(98, 80), SurplusLedger.balance(result.entries, FOOD_POCKET))
    }

    @Test
    fun `with nothing to charge no interest is posted, but the rate is recorded`() {
        val result = finalizer.close(emptyList(), null, march(), current, interest(twelve)).ok()
        assertTrue(entriesOf(result.entries, LedgerEntryType.INTEREST_CHARGE).isEmpty())
        assertEquals(twelve, result.closure.interestRate)

        val off = finalizer.close(emptyList(), null, march(), current, interest(InterestRate.OFF)).ok()
        assertEquals(InterestRate.OFF, off.closure.interestRate)
        // Without interest worked out at all (as before interest existed), no rate either.
        assertEquals(null, finalizer.close(emptyList(), null, march(), current).ok().closure.interestRate)
    }

    @Test
    fun `closing again after changes keeps the interest and its rate`() {
        val first = finalizer.close(emptyList(), null, march(), current, interest(twelve, FOOD_POCKET to eur(1, 20))).ok()
        // An expense was corrected, and the rate has been lowered since.
        val again = finalizer.close(first.entries, first.closure, march(spent = eur(450)), current, interest(six, FOOD_POCKET to eur(0, 60))).ok()

        assertTrue(entriesOf(again.entries, LedgerEntryType.INTEREST_CHARGE).isEmpty())
        assertEquals(twelve, again.closure.interestRate)
        assertEquals(2, again.closure.revision)
        assertEquals(mapOf(FOOD_POCKET to eur(-1, -20)), SurplusLedger.interestNet(first.entries + again.entries, march))
    }

    @Test
    fun `a re-close of a month closed before interest existed charges none`() {
        val first = finalizer.close(emptyList(), null, march(), current).ok()
        val again = finalizer.close(first.entries, first.closure, march(spent = eur(450)), current, interest(twelve, FOOD_POCKET to eur(1, 20))).ok()
        assertTrue(entriesOf(again.entries, LedgerEntryType.INTEREST_CHARGE).isEmpty())
        assertEquals(null, again.closure.interestRate)
    }

    @Test
    fun `reopening gives the interest back, and closing again charges it at the rate then`() {
        val first = finalizer.close(emptyList(), null, march(), current, interest(twelve, FOOD_POCKET to eur(1, 20))).ok()
        val reopened = finalizer.reopen(first.entries, first.closure).ok()

        val back = entriesOf(reopened.entries, LedgerEntryType.INTEREST_REVERSAL).single()
        assertEquals(FOOD_POCKET, back.pocket)
        assertEquals(eur(1, 20), back.amount)
        assertEquals(march, back.sourceMonth)
        assertEquals(MonthFinalizer.REOPEN_NOTE, back.note)
        val ledger = first.entries + reopened.entries
        assertTrue(SurplusLedger.interestNet(ledger, march).isEmpty())
        assertEquals(Money.ZERO, SurplusLedger.balance(ledger, FOOD_POCKET))

        val again = finalizer.close(ledger, reopened.closure, march(), current, interest(six, FOOD_POCKET to eur(0, 60))).ok()
        assertEquals(eur(0, 60), entriesOf(again.entries, LedgerEntryType.INTEREST_CHARGE).single().amount)
        assertEquals(six, again.closure.interestRate)
    }

    @Test
    fun `the reopen check leaves out the interest the reopen gives back`() {
        // Food owed €20 from February, paid off in March: March charged it €0.10 of interest and
        // its close credited €100. Reversing both leaves Food at exactly zero, so it's allowed.
        val ledger = listOf(
            LedgerEntry(LedgerEntryId("feb"), LedgerEntryType.FINALIZE_DEBIT, FOOD_POCKET, eur(20), FIXED_NOW, sourceMonth = february),
            LedgerEntry(LedgerEntryId("feb-u"), LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(50), FIXED_NOW, sourceMonth = february),
            LedgerEntry(LedgerEntryId("out"), LedgerEntryType.TRANSFER_OUT, SurplusPocket.Unallocated, eur(20), FIXED_NOW),
            LedgerEntry(LedgerEntryId("in"), LedgerEntryType.TRANSFER_IN, FOOD_POCKET, eur(20), FIXED_NOW),
        )
        val closed = finalizer.close(ledger, null, march(), current, interest(twelve, FOOD_POCKET to eur(0, 10))).ok()
        val all = ledger + closed.entries
        assertEquals(eur(99, 90), SurplusLedger.balance(all, FOOD_POCKET))

        val reopened = finalizer.reopen(all, closed.closure).ok()
        assertEquals(Money.ZERO, SurplusLedger.balance(all + reopened.entries, FOOD_POCKET))
    }

    @Test
    fun `the reopen check is otherwise unchanged`() {
        val closed = finalizer.close(emptyList(), null, march(), current, interest(twelve, FOOD_POCKET to eur(1, 20))).ok()
        val moved = closed.entries + listOf(
            LedgerEntry(LedgerEntryId("out"), LedgerEntryType.TRANSFER_OUT, FOOD_POCKET, eur(60), FIXED_NOW),
            LedgerEntry(LedgerEntryId("in"), LedgerEntryType.TRANSFER_IN, FUN_POCKET, eur(60), FIXED_NOW),
        )
        // €100 credited, €60 moved away: the reversal would leave Food €60 below zero, interest or not.
        assertEquals(ClosureError.WouldGoNegative(mapOf(FOOD_POCKET to eur(-60))), finalizer.reopen(moved, closed.closure).err())
    }
}
