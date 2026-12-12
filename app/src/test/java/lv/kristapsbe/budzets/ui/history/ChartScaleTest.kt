package lv.kristapsbe.budzets.ui.history

import lv.kristapsbe.budzets.domain.calculation.BurnDown
import lv.kristapsbe.budzets.domain.calculation.BurnDownDay
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.forecast.Estimate
import lv.kristapsbe.budzets.domain.forecast.ForecastBasis
import lv.kristapsbe.budzets.domain.forecast.SurplusProjection
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.surplus.MonthSurplus
import lv.kristapsbe.budzets.domain.ym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartScaleTest {

    private fun eurScale(maxUnits: Double) = ChartScale.of((maxUnits * 100).toLong(), 100)

    @Test
    fun `the top is the lowest round amount that fits`() {
        assertEquals(ChartScale(75_000, 25_000), eurScale(612.0))
        assertEquals(ChartScale(100_000, 25_000), eurScale(1000.0))
        assertEquals(ChartScale(1_000_000, 250_000), eurScale(901.0 * 10))
        assertEquals(ChartScale(200_000, 50_000), eurScale(1_840.0))
    }

    @Test
    fun `ticks are whole currency units`() {
        assertEquals(listOf(0L, 100L, 200L, 300L), eurScale(2.5).ticks)
        assertEquals(listOf(0L, 500L, 1_000L), eurScale(9.99).ticks)
        eurScale(37.0).ticks.forEach { assertEquals(0L, it % 100) }
    }

    @Test
    fun `a tick between zero and the top, where one fits`() {
        // €5 in one step of €5 would leave no tick between; €6 in steps of €2 has two.
        assertEquals(ChartScale(600, 200), ChartScale.of(401, 100))
        assertEquals(ChartScale(100, 100), ChartScale.of(100, 100))
    }

    @Test
    fun `a currency without a minor unit, and nothing spent`() {
        assertEquals(ChartScale(6_000, 2_000), ChartScale.of(5_400, 1))
        assertEquals(ChartScale(100, 100), ChartScale.of(0, 100))
    }

    @Test
    fun `a scale around zero reaches both sides in round steps`() {
        // -€125 to +€160: steps of €100 need 2 + 2; steps of €250 would span more.
        val scale = ChartScale.around(-12_500, 16_000, 100)
        assertEquals(ChartScale(top = 20_000, step = 10_000, bottom = -20_000), scale)
        assertEquals(listOf(-20_000L, -10_000L, 0L, 10_000L, 20_000L), scale.ticks)
        assertEquals(0.5f, scale.fraction(0))
    }

    @Test
    fun `only below zero`() {
        val scale = ChartScale.around(-40_000, 0, 100)
        assertEquals(0L, scale.top)
        assertTrue(scale.bottom <= -40_000 && scale.ticks.size in 3..5)
        assertEquals(1f, scale.fraction(0))
    }

    @Test
    fun `the burn-down's scale reaches down to where the guide ends in debt`() {
        // €700 left after €300 of debt, nothing spent: the guide runs on to -€300 (Q57).
        val days = (1..5).map { BurnDownDay(it, eur(700), Money.ZERO, Money.ZERO, eur(700), owed = eur(300)) }
        val scale = burnDownScale(BurnDown(ym("2026-04"), eur(700), eur(300), days), 100)
        assertTrue("$scale", scale.bottom <= -30_000 && scale.top >= 70_000)
    }

    @Test
    fun `after a pay-off the burn-down's scale reaches down to the debt still owed (Q66)`() {
        // A €1,000 budget all owed, €900 of it paid off on the 3rd: the guide ends at -€100, not -€1,000.
        val days = (1..5).map { day ->
            val paid = day >= 3
            BurnDownDay(
                day, if (paid) eur(900) else Money.ZERO, Money.ZERO, Money.ZERO, if (paid) eur(900) else Money.ZERO,
                paidOff = if (day == 3) eur(900) else Money.ZERO, owed = if (paid) eur(100) else eur(1000),
            )
        }
        val burnDown = BurnDown(ym("2026-04"), Money.ZERO, eur(1000), days)
        assertEquals(eur(-100), burnDown.guide(30))
        val scale = burnDownScale(burnDown, 100)
        assertTrue("$scale", scale.bottom in -50_000..-10_000 && scale.top >= 90_000)
    }

    @Test
    fun `the surplus scale stops at a net bar's result, however its one-offs and boosts split it (Q64)`() {
        // A €500 one-off, €400 of it spent through a boost: +€100 in all, drawn as +€100.
        val month = MonthSurplus(ym("2026-04"), eur(100), isClosed = false, runningTotal = eur(100), boosts = eur(-400), oneOffs = eur(500))
        val scale = surplusScale(listOf(month), 100)
        assertEquals(0L, scale.bottom)
        assertTrue("$scale", scale.top in 10_000..20_000)
    }

    @Test
    fun `a forecast month's scale reaches its range, not its one-offs`() {
        // Likely nothing in all, with a €300 one-off known: no bar, a whisker of ±€20.
        val month = MonthSurplus(ym("2026-04"), eur(50), isClosed = true, runningTotal = eur(50))
        val projection = SurplusProjection(ym("2026-05"), Estimate(Money.ZERO, eur(-20), eur(20)), eur(50), oneOffs = eur(300))
        val forecast = ChartForecast(ForecastBasis.TYPICAL_MONTH, emptyList(), null, listOf(projection), null)
        val scale = surplusScale(listOf(month), 100, forecast)
        assertTrue("$scale", scale.bottom in -5_000..-2_000 && scale.top in 5_000..10_000)
    }

    @Test
    fun `never more than four steps`() {
        for (max in listOf(1L, 7L, 99L, 101L, 333L, 12_345L, 987_654L, 5_000_001L)) {
            val scale = ChartScale.of(max, 1)
            assertTrue("$max → $scale", scale.top >= max && scale.top / scale.step in 1..4)
        }
    }
}
