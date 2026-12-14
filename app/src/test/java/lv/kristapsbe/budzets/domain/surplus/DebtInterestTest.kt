package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.FOOD
import lv.kristapsbe.budzets.domain.FOOD_POCKET
import lv.kristapsbe.budzets.domain.FUN_POCKET
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.LedgerEntryId
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.ym
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** Q67: a month's interest on the debt carried through it, per pocket, on the average daily debt. */
class DebtInterestTest {

    private val zone = ZoneId.of("Europe/Riga")
    private val october = ym("2026-10")
    private val november = ym("2026-11")
    private val december = ym("2026-12")
    private val twelve = InterestRate(1200)

    private var next = 0
    private fun entry(
        type: LedgerEntryType,
        pocket: SurplusPocket,
        amount: Money,
        at: String,
        sourceMonth: YearMonth? = null,
    ) = LedgerEntry(LedgerEntryId("e${next++}"), type, pocket, amount, LocalDateTime.parse(at).atZone(zone).toInstant(), sourceMonth = sourceMonth)

    private fun closed(type: LedgerEntryType, pocket: SurplusPocket, amount: Money, at: String, month: YearMonth) =
        entry(type, pocket, amount, at, sourceMonth = month)

    private fun transfer(from: SurplusPocket, to: SurplusPocket, amount: Money, at: String) = listOf(
        entry(LedgerEntryType.TRANSFER_OUT, from, amount, at),
        entry(LedgerEntryType.TRANSFER_IN, to, amount, at),
    )

    /** October closed on 2 November: Food €120 overspent, €200 unassigned. */
    private val octoberClose = listOf(
        closed(LedgerEntryType.FINALIZE_DEBIT, FOOD_POCKET, eur(120), "2026-11-02T09:00", october),
        closed(LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(200), "2026-11-02T09:00", october),
    )

    private fun november(entries: List<LedgerEntry>, rate: InterestRate = twelve, zone: ZoneId = this.zone) =
        DebtInterest.forMonth(entries, november, rate, zone)

    @Test
    fun `a debt kept all month is charged a twelfth of the yearly rate`() {
        val interest = november(octoberClose)
        // €120 at 12% a year: €1.20 for the month.
        assertEquals(mapOf(FOOD_POCKET to eur(1, 20)), interest.perPocket)
        assertEquals(eur(1, 20), interest.total)
        assertEquals(twelve, interest.rate)
    }

    @Test
    fun `paying off part way through the month charges only the days in debt`() {
        // Paid off on the 16th: in debt at the end of the 1st to the 15th, 15 of 30 days.
        val interest = november(octoberClose + transfer(SurplusPocket.Unallocated, FOOD_POCKET, eur(120), "2026-11-16T10:00"))
        assertEquals(mapOf(FOOD_POCKET to eur(0, 60)), interest.perPocket)
    }

    @Test
    fun `a partial pay-off lowers the debt from its day, and the days to come stay at today's`() {
        // €120 on the 1st to the 9th, €60 from the 10th: (9 × 120 + 21 × 60) / 30 = €78 on average.
        val interest = november(octoberClose + transfer(SurplusPocket.Unallocated, FOOD_POCKET, eur(60), "2026-11-10T10:00"))
        assertEquals(mapOf(FOOD_POCKET to eur(0, 78)), interest.perPocket)
    }

    @Test
    fun `each pocket in debt is charged for itself, rounded half up, and pockets with nothing to charge are left out`() {
        val interest = november(
            octoberClose + listOf(
                // €12.50 at 1% a month is €0.125: rounded up to €0.13.
                closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(12, 50), "2026-11-02T09:00", october),
            ),
        )
        assertEquals(mapOf(FOOD_POCKET to eur(1, 20), FUN_POCKET to eur(0, 13)), interest.perPocket)
        assertEquals(eur(1, 33), interest.total)

        // €0.04 owed is charged €0.0004, which rounds to nothing.
        val tiny = november(listOf(closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(0, 4), "2026-11-02T09:00", october)))
        assertEquals(emptyMap<SurplusPocket, Money>(), tiny.perPocket)
    }

    @Test
    fun `a deleted category's debt is Unallocated's, and only what Unallocated owes in all is charged`() {
        val deletedFood = SurplusLedger.merged(octoberClose, setOf(FOOD))
        // Unallocated holds €200, so the €120 Food owed is covered.
        assertEquals(emptyMap<SurplusPocket, Money>(), november(deletedFood).perPocket)

        val onlyDebt = SurplusLedger.merged(octoberClose.take(1), setOf(FOOD))
        assertEquals(mapOf(SurplusPocket.Unallocated to eur(1, 20)), november(onlyDebt).perPocket)
    }

    @Test
    fun `an earlier month closed mid-month counts from the first, the month's own close and later ones never`() {
        val ledger = listOf(
            // October closed late, on the 20th: its debt still counts from the 1st.
            closed(LedgerEntryType.FINALIZE_DEBIT, FOOD_POCKET, eur(120), "2026-11-20T09:00", october),
            // November's own overspending is debt only from December.
            closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(300), "2026-12-02T09:00", november),
            // December closed early: not November's either.
            closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(50), "2026-12-20T09:00", december),
        )
        assertEquals(mapOf(FOOD_POCKET to eur(1, 20)), november(ledger).perPocket)
    }

    @Test
    fun `charged interest is debt the next month, so it compounds`() {
        val ledger = octoberClose + listOf(
            closed(LedgerEntryType.INTEREST_CHARGE, FOOD_POCKET, eur(1, 20), "2026-12-02T09:00", november),
        )
        // November itself doesn't count its own interest.
        assertEquals(mapOf(FOOD_POCKET to eur(1, 20)), november(ledger).perPocket)
        // December owes €121.20: €1.2120, rounded to €1.21.
        assertEquals(mapOf(FOOD_POCKET to eur(1, 21)), DebtInterest.forMonth(ledger, december, twelve, zone).perPocket)
    }

    @Test
    fun `a reopened month's interest, given back, is no longer debt`() {
        val ledger = octoberClose + listOf(
            closed(LedgerEntryType.INTEREST_CHARGE, FOOD_POCKET, eur(50), "2026-12-02T09:00", november),
            closed(LedgerEntryType.INTEREST_REVERSAL, FOOD_POCKET, eur(50), "2026-12-03T09:00", november),
        )
        assertEquals(mapOf(FOOD_POCKET to eur(1, 20)), DebtInterest.forMonth(ledger, december, twelve, zone).perPocket)
    }

    @Test
    fun `days are the zone's`() {
        // 00:30 on the 16th in Riga is still the 15th in UTC.
        val ledger = octoberClose + transfer(SurplusPocket.Unallocated, FOOD_POCKET, eur(120), "2026-11-16T00:30")
        assertEquals(mapOf(FOOD_POCKET to eur(0, 60)), november(ledger).perPocket)
        assertEquals(mapOf(FOOD_POCKET to eur(0, 56)), november(ledger, zone = ZoneId.of("UTC")).perPocket)
    }

    @Test
    fun `with interest off nothing is charged`() {
        val interest = november(octoberClose, rate = InterestRate.OFF)
        assertEquals(emptyMap<SurplusPocket, Money>(), interest.perPocket)
        assertEquals(Money.ZERO, interest.total)
    }

    @Test
    fun `a charged month's figure is the net of its interest, per pocket`() {
        val ledger = listOf(
            closed(LedgerEntryType.INTEREST_CHARGE, FOOD_POCKET, eur(1, 20), "2026-12-02T09:00", november),
            closed(LedgerEntryType.INTEREST_CHARGE, FUN_POCKET, eur(0, 30), "2026-12-02T09:00", november),
            closed(LedgerEntryType.INTEREST_CHARGE, FUN_POCKET, eur(5), "2026-12-02T09:00", october),
        )
        val figure = InterestFigure.charged(ledger, november, twelve)
        assertEquals(eur(1, 50), figure.amount)
        assertEquals(mapOf(FOOD_POCKET to eur(1, 20), FUN_POCKET to eur(0, 30)), figure.perPocket)
        assertEquals(true, figure.isCharged)
        assertEquals(mapOf(october to eur(5), november to eur(1, 50)), SurplusLedger.interestByMonth(ledger))
    }
}
