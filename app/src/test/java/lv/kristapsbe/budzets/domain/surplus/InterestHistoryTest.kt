package lv.kristapsbe.budzets.domain.surplus

import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.ym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

/** Q70: each month's interest, the past 12 months' and everything so far, for the interest chart. */
class InterestHistoryTest {

    private val twelve = InterestRate(1200)
    private val ten = InterestRate(1000)

    private fun months(from: String, to: String): List<YearMonth> =
        generateSequence(ym(from)) { it.plusMonths(1) }.takeWhile { it <= ym(to) }.toList()

    @Test
    fun `the past year adds up the month and the 11 before it, overall everything so far`() {
        val all = months("2026-01", "2027-02")
        // €1 for each month of 2026, €2 for January and February 2027.
        val charged = all.associateWith { if (it.year == 2026) eur(1) else eur(2) }
        val history = InterestHistory.months(all, charged, emptyMap(), all.associateWith { twelve }, twelve)

        val byMonth = history.associateBy { it.month }
        assertEquals(eur(1), byMonth.getValue(ym("2026-01")).pastYear)
        assertEquals(eur(12), byMonth.getValue(ym("2026-12")).pastYear)
        assertEquals(eur(12), byMonth.getValue(ym("2026-12")).overall)
        // January 2026 drops out of the window as January 2027 comes in.
        assertEquals(eur(13), byMonth.getValue(ym("2027-01")).pastYear)
        assertEquals(eur(14), byMonth.getValue(ym("2027-01")).overall)
        assertEquals(eur(14), byMonth.getValue(ym("2027-02")).pastYear)
        assertEquals(eur(16), byMonth.getValue(ym("2027-02")).overall)
    }

    @Test
    fun `interest charged before the first month shown is in both totals from the start`() {
        val shown = months("2026-03", "2026-04")
        val charged = mapOf(ym("2025-03") to eur(4), ym("2026-02") to eur(5), ym("2026-03") to eur(1))
        val history = InterestHistory.months(shown, charged, emptyMap(), shown.associateWith { twelve }, twelve)

        // March 2025 is outside March 2026's window (April 2025 to March 2026).
        assertEquals(eur(6), history[0].pastYear)
        assertEquals(eur(10), history[0].overall)
        assertEquals(Money.ZERO, history[1].amount)
        assertEquals(eur(10), history[1].overall)
    }

    @Test
    fun `a closed month takes what it was charged at its locked rate, an open one the estimate at today's`() {
        val shown = months("2026-10", "2026-12")
        val history = InterestHistory.months(
            shown,
            charged = mapOf(ym("2026-10") to eur(1, 20)),
            // November wasn't closed; December is under way.
            estimates = mapOf(ym("2026-10") to eur(99), ym("2026-11") to eur(1, 10), ym("2026-12") to eur(0, 90)),
            closedRates = mapOf(ym("2026-10") to ten),
            currentRate = twelve,
        )
        assertEquals(listOf(eur(1, 20), eur(1, 10), eur(0, 90)), history.map { it.amount })
        assertEquals(listOf(true, false, false), history.map { it.isClosed })
        assertEquals(listOf(ten, twelve, twelve), history.map { it.rate })
        assertEquals(eur(3, 20), history.last().overall)
    }

    @Test
    fun `a month closed before interest existed has no rate and charged nothing`() {
        val shown = months("2026-10", "2026-10")
        val month = InterestHistory.months(shown, emptyMap(), emptyMap(), mapOf(ym("2026-10") to null), twelve).single()
        assertEquals(Money.ZERO, month.amount)
        assertEquals(null, month.rate)
        assertTrue(month.isClosed)
    }

    @Test
    fun `no months, no history`() {
        assertTrue(InterestHistory.months(emptyList(), mapOf(ym("2026-01") to eur(1)), emptyMap(), emptyMap(), twelve).isEmpty())
        assertFalse(InterestHistory.months(months("2026-01", "2026-01"), emptyMap(), emptyMap(), emptyMap(), twelve).single().isClosed)
    }
}
