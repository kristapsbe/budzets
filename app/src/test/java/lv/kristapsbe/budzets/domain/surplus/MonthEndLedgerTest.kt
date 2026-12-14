package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.FOOD_POCKET
import lv.kristapsbe.budzets.domain.FUN_POCKET
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.BoostId
import lv.kristapsbe.budzets.domain.model.LedgerEntryId
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.ym
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** Q63: the pockets as they stood at the end of a closed month. */
class MonthEndLedgerTest {

    private val zone = ZoneId.of("Europe/Riga")
    private val november = ym("2026-11")
    private val december = ym("2026-12")

    private var next = 0
    private fun entry(
        type: LedgerEntryType,
        pocket: SurplusPocket,
        amount: Money,
        at: String,
        sourceMonth: YearMonth? = null,
        targetMonth: YearMonth? = null,
    ) = LedgerEntry(
        LedgerEntryId("e${next++}"), type, pocket, amount, LocalDateTime.parse(at).atZone(zone).toInstant(),
        sourceMonth = sourceMonth, targetMonth = targetMonth,
    )

    private fun endOfNovember(vararg entries: LedgerEntry) =
        SurplusLedger.balances(SurplusLedger.atEndOf(entries.toList(), november, zone))

    @Test
    fun `a close posted after the month ended counts for it, a later month's early close doesn't`() {
        val balances = endOfNovember(
            entry(LedgerEntryType.FINALIZE_CREDIT, FOOD_POCKET, eur(50), "2026-12-02T10:00", sourceMonth = november),
            entry(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(40), "2026-12-02T10:00", sourceMonth = november),
            // Re-closed in January after an edit: still November's.
            entry(LedgerEntryType.ADJUSTMENT_DEBIT, FOOD_POCKET, eur(5), "2027-01-03T10:00", sourceMonth = november),
            // December closed early, on the 20th.
            entry(LedgerEntryType.FINALIZE_CREDIT, FUN_POCKET, eur(100), "2026-12-20T10:00", sourceMonth = december),
        )
        assertEquals(mapOf(FOOD_POCKET to eur(45), FUN_POCKET to eur(-40)), balances)
    }

    @Test
    fun `a pay-off within the month counts, one on the next month's first day doesn't, even before closing`() {
        val october = ym("2026-10")
        val ledger = arrayOf(
            entry(LedgerEntryType.FINALIZE_CREDIT, FOOD_POCKET, eur(100), "2026-11-01T09:00", sourceMonth = october),
            entry(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(60), "2026-11-01T09:00", sourceMonth = october),
            // €20 paid late on the 30th.
            entry(LedgerEntryType.TRANSFER_OUT, FOOD_POCKET, eur(20), "2026-11-30T23:30"),
            entry(LedgerEntryType.TRANSFER_IN, FUN_POCKET, eur(20), "2026-11-30T23:30"),
            // The rest just after midnight on 1 December in Riga (still 30 November in UTC), before
            // November was closed on the 2nd.
            entry(LedgerEntryType.TRANSFER_OUT, FOOD_POCKET, eur(40), "2026-12-01T00:10"),
            entry(LedgerEntryType.TRANSFER_IN, FUN_POCKET, eur(40), "2026-12-01T00:10"),
        )
        assertEquals(mapOf(FOOD_POCKET to eur(80), FUN_POCKET to eur(-40)), endOfNovember(*ledger))
        // The month after sees it paid.
        assertEquals(
            mapOf(FOOD_POCKET to eur(40), FUN_POCKET to Money.ZERO),
            SurplusLedger.balances(SurplusLedger.atEndOf(ledger.toList(), december, zone)),
        )
    }

    @Test
    fun `a boost for the month added after it ended counts, as the close it made smaller does`() {
        val balances = endOfNovember(
            entry(LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(300), "2026-10-02T09:00", sourceMonth = ym("2026-09")),
            entry(LedgerEntryType.BOOST_RESERVE, SurplusPocket.Unallocated, eur(100), "2026-12-01T12:00", targetMonth = november)
                .copy(boostId = BoostId("b")),
        )
        assertEquals(mapOf(SurplusPocket.Unallocated to eur(200)), balances)
    }

    @Test
    fun `a one-off for a later month counts once it was added, and its removal only once removed`() {
        val credit = entry(LedgerEntryType.ONE_OFF_CREDIT, SurplusPocket.Unallocated, eur(500), "2026-11-10T12:00", targetMonth = ym("2027-02"))
        val reversal = entry(LedgerEntryType.ONE_OFF_REVERSAL, SurplusPocket.Unallocated, eur(500), "2026-12-05T12:00", targetMonth = ym("2027-02"))
            .copy(relatedEntryId = credit.id)
        // A one-off added in December for November, which wasn't closed yet, is November's.
        val late = entry(LedgerEntryType.ONE_OFF_CREDIT, SurplusPocket.Unallocated, eur(30), "2026-12-01T08:00", targetMonth = november)
        // One for December added on the 3rd isn't.
        val forDecember = entry(LedgerEntryType.ONE_OFF_CREDIT, SurplusPocket.Unallocated, eur(70), "2026-12-03T08:00", targetMonth = december)
        assertEquals(mapOf(SurplusPocket.Unallocated to eur(530)), endOfNovember(credit, reversal, late, forDecember))
    }

    @Test
    fun `a month's interest counts at its end whenever it was charged, a later month's never`() {
        val balances = endOfNovember(
            entry(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(40), "2026-11-02T10:00", sourceMonth = ym("2026-10")),
            // November's interest (Q67), charged when it was closed in December.
            entry(LedgerEntryType.INTEREST_CHARGE, FUN_POCKET, eur(1), "2026-12-02T10:00", sourceMonth = november),
            // December closed early, with its interest.
            entry(LedgerEntryType.INTEREST_CHARGE, FUN_POCKET, eur(2), "2026-12-20T10:00", sourceMonth = december),
        )
        assertEquals(mapOf(FUN_POCKET to eur(-41)), balances)
    }
}
