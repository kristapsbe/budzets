package lv.kristapsbe.budzets.ui.history

import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Q64: a surplus bar runs from zero to its month's result; one-offs first cover what the month took. */
class SurplusBarTest {

    @Test
    fun `a month that gave something has its one-offs stacked on top`() {
        // Closing gave €400 and a €200 one-off came in: +€600.
        assertEquals(SurplusBarParts(own = 40_000, oneOff = 20_000), surplusBarParts(60_000, 20_000))
    }

    @Test
    fun `a month that took more than its one-offs gave is all red, down to its result`() {
        // Closing took €300 and a €200 one-off came in: −€100, all of the one-off used up.
        assertEquals(SurplusBarParts(own = -10_000, oneOff = 0), surplusBarParts(-10_000, 20_000))
        assertFalse(hasOneOffPart(eur(-100), eur(200)))
    }

    @Test
    fun `a month whose one-offs covered what it took shows only what is left of them`() {
        // A €500 one-off, €300 of it taken by a boost and closing: +€200, all of it one-off.
        assertEquals(SurplusBarParts(own = 0, oneOff = 20_000), surplusBarParts(20_000, 50_000))
        assertTrue(hasOneOffPart(eur(200), eur(500)))
    }

    @Test
    fun `without one-offs the bar is the month's own`() {
        assertEquals(SurplusBarParts(own = 12_000, oneOff = 0), surplusBarParts(12_000, 0))
        assertEquals(SurplusBarParts(own = -5_000, oneOff = 0), surplusBarParts(-5_000, 0))
        assertFalse(hasOneOffPart(eur(120), Money.ZERO))
    }

    @Test
    fun `a month that nets nothing has nothing to draw`() {
        // A €200 one-off, all of it boosted and spent.
        assertEquals(SurplusBarParts(own = 0, oneOff = 0), surplusBarParts(0, 20_000))
        assertFalse(hasOneOffPart(Money.ZERO, eur(200)))
        assertFalse(hasOneOffPart(null, eur(200)))
    }
}
