package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.FOOD_POCKET
import lv.kristapsbe.budzets.domain.FUN
import lv.kristapsbe.budzets.domain.FUN_POCKET
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.BoostId
import lv.kristapsbe.budzets.domain.model.LedgerEntryId
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.ym
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** Q66: how much the debt fell on each day of the month under way, for the burn-down's steps. */
class PaidOffTest {

    private val zone = ZoneId.of("Europe/Riga")
    private val october = ym("2026-10")
    private val november = ym("2026-11")
    private val december = ym("2026-12")
    private fun dec(d: Int) = LocalDate.of(2026, 12, d)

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

    private fun closed(type: LedgerEntryType, pocket: SurplusPocket, amount: Money, at: String, month: YearMonth) =
        entry(type, pocket, amount, at, sourceMonth = month)

    private fun transfer(from: SurplusPocket, to: SurplusPocket, amount: Money, at: String) = listOf(
        entry(LedgerEntryType.TRANSFER_OUT, from, amount, at),
        entry(LedgerEntryType.TRANSFER_IN, to, amount, at),
    )

    private fun paidOff(entries: List<LedgerEntry>) = SurplusLedger.paidOff(entries, december, zone)

    @Test
    fun `a pay-off and a move into a pocket in debt count on their day, for what they paid`() {
        val ledger = listOf(
            closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(100), "2026-12-02T09:00", november),
            closed(LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(200), "2026-12-02T09:00", november),
            closed(LedgerEntryType.FINALIZE_CREDIT, FOOD_POCKET, eur(50), "2026-12-02T09:00", november),
        ) +
            transfer(SurplusPocket.Unallocated, FUN_POCKET, eur(60), "2026-12-05T10:00") +
            // Only €40 was still owed, so the other €10 is saved in Fun.
            transfer(FOOD_POCKET, FUN_POCKET, eur(50), "2026-12-08T10:00")

        assertEquals(mapOf(dec(5) to eur(60), dec(8) to eur(40)), paidOff(ledger))
    }

    @Test
    fun `a one-off while Unallocated is in debt and a boost released into a pocket in debt count`() {
        val ledger = listOf(
            closed(LedgerEntryType.FINALIZE_DEBIT, SurplusPocket.Unallocated, eur(80), "2026-11-02T09:00", october),
            closed(LedgerEntryType.FINALIZE_CREDIT, FOOD_POCKET, eur(50), "2026-11-02T09:00", october),
            entry(LedgerEntryType.BOOST_RESERVE, FOOD_POCKET, eur(50), "2026-11-10T10:00", targetMonth = december)
                .copy(boostId = BoostId("b")),
            // November's close leaves Food €30 below zero.
            closed(LedgerEntryType.FINALIZE_DEBIT, FOOD_POCKET, eur(30), "2026-12-02T09:00", november),
            entry(LedgerEntryType.ONE_OFF_CREDIT, SurplusPocket.Unallocated, eur(200), "2026-12-03T10:00", targetMonth = december),
            entry(LedgerEntryType.BOOST_RELEASE, FOOD_POCKET, eur(50), "2026-12-06T10:00", targetMonth = december)
                .copy(boostId = BoostId("b")),
        )

        assertEquals(mapOf(dec(3) to eur(80), dec(6) to eur(30)), paidOff(ledger))
    }

    @Test
    fun `a close recorded during the month is carried in, not a step`() {
        val ledger = listOf(
            closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(50), "2026-11-02T09:00", october),
            closed(LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(100), "2026-11-02T09:00", october),
            // November closed on the 2nd: Fun's savings cover its debt, Food overspent.
            closed(LedgerEntryType.FINALIZE_CREDIT, FUN_POCKET, eur(50), "2026-12-02T09:00", november),
            closed(LedgerEntryType.FINALIZE_DEBIT, FOOD_POCKET, eur(30), "2026-12-02T09:00", november),
        ) + transfer(SurplusPocket.Unallocated, FOOD_POCKET, eur(30), "2026-12-04T10:00")

        assertEquals(mapOf(dec(4) to eur(30)), paidOff(ledger))
    }

    @Test
    fun `a deleted category's debt is paid off through Unallocated, as balances merge it`() {
        val ledger = listOf(
            closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(100), "2026-11-02T09:00", october),
            closed(LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(30), "2026-11-02T09:00", october),
            closed(LedgerEntryType.FINALIZE_CREDIT, FOOD_POCKET, eur(100), "2026-11-02T09:00", october),
        ) + transfer(FOOD_POCKET, SurplusPocket.Unallocated, eur(70), "2026-12-05T10:00")

        // Fun deleted: its -€100 and Unallocated's €30 are one pocket owing €70.
        assertEquals(mapOf(dec(5) to eur(70)), paidOff(SurplusLedger.merged(ledger, setOf(FUN))))
    }

    @Test
    fun `a rise from a close counted before the day it was recorded is no step`() {
        val ledger = listOf(
            closed(LedgerEntryType.FINALIZE_CREDIT, FOOD_POCKET, eur(80), "2026-11-02T09:00", october),
        ) +
            transfer(FOOD_POCKET, SurplusPocket.Unallocated, eur(80), "2026-12-03T10:00") +
            // Closed on the 4th, but counted from the start: Food then goes below zero on the 3rd.
            closed(LedgerEntryType.FINALIZE_DEBIT, FOOD_POCKET, eur(50), "2026-12-04T09:00", november) +
            transfer(SurplusPocket.Unallocated, FOOD_POCKET, eur(50), "2026-12-06T10:00")

        assertEquals(mapOf(dec(6) to eur(50)), paidOff(ledger))
    }

    @Test
    fun `days are the zone's, and a pay-off before the month began is in its start`() {
        val ledger = listOf(
            closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(100), "2026-11-02T09:00", october),
            closed(LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(100), "2026-11-02T09:00", october),
        ) +
            transfer(SurplusPocket.Unallocated, FUN_POCKET, eur(20), "2026-11-30T23:30") +
            // Just after midnight in Riga, still 30 November in UTC.
            transfer(SurplusPocket.Unallocated, FUN_POCKET, eur(30), "2026-12-01T00:10")

        assertEquals(mapOf(dec(1) to eur(30)), paidOff(ledger))
    }

    @Test
    fun `interest charged for an earlier month is carried in like its close, so a pay-off that day counts in full`() {
        val ledger = listOf(
            closed(LedgerEntryType.FINALIZE_DEBIT, FUN_POCKET, eur(100), "2026-12-02T09:00", november),
            closed(LedgerEntryType.FINALIZE_CREDIT, SurplusPocket.Unallocated, eur(200), "2026-12-02T09:00", november),
            // November's interest (Q67), charged on the 2nd with its close.
            closed(LedgerEntryType.INTEREST_CHARGE, FUN_POCKET, eur(1), "2026-12-02T09:00", november),
        ) + transfer(SurplusPocket.Unallocated, FUN_POCKET, eur(101), "2026-12-02T10:00")

        assertEquals(mapOf(dec(2) to eur(101)), paidOff(ledger))
    }
}
