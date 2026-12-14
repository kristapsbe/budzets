package lv.kristapsbe.budzets.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Q67: the yearly interest rate as typed in Settings. */
class InterestRateTest {

    @Test
    fun `whole and decimal percentages, with a point or a comma`() {
        assertEquals(InterestRate(1200), InterestRate.parse("12"))
        assertEquals(InterestRate(1250), InterestRate.parse("12.5"))
        assertEquals(InterestRate(1250), InterestRate.parse("12,5"))
        assertEquals(InterestRate(725), InterestRate.parse(" 7.25 % "))
        assertEquals(InterestRate(10_000), InterestRate.parse("100"))
        assertEquals(InterestRate(1200), InterestRate.parse("12."))
    }

    @Test
    fun `blank and zero turn interest off`() {
        assertTrue(InterestRate.parse("")!!.isOff)
        assertTrue(InterestRate.parse("  ")!!.isOff)
        assertTrue(InterestRate.parse("0")!!.isOff)
        assertTrue(InterestRate.parse("0,00")!!.isOff)
    }

    @Test
    fun `more than two decimals, over 100, negatives and words are refused`() {
        assertNull(InterestRate.parse("12.345"))
        assertNull(InterestRate.parse("100.01"))
        assertNull(InterestRate.parse("101"))
        assertNull(InterestRate.parse("-5"))
        assertNull(InterestRate.parse("twelve"))
        assertNull(InterestRate.parse("1 000"))
        assertNull(InterestRate.parse(".5"))
    }

    @Test
    fun `the percentage drops trailing zeros, and the range is enforced`() {
        assertEquals("12.5", InterestRate(1250).percent.toPlainString())
        assertEquals("12", InterestRate(1200).percent.toPlainString())
        assertEquals("100", InterestRate(10_000).percent.toPlainString())
        assertThrows(IllegalArgumentException::class.java) { InterestRate(10_001) }
        assertThrows(IllegalArgumentException::class.java) { InterestRate(-1) }
    }
}
