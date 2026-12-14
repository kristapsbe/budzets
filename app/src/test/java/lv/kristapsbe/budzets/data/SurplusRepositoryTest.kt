package lv.kristapsbe.budzets.data

import android.database.sqlite.SQLiteConstraintException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import lv.kristapsbe.budzets.data.repository.SurplusRepository
import lv.kristapsbe.budzets.domain.calculation.CategorySummary
import lv.kristapsbe.budzets.domain.calculation.MonthSummaryCalculator
import lv.kristapsbe.budzets.domain.err
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.BudgetScope
import lv.kristapsbe.budzets.domain.model.BudgetTarget
import lv.kristapsbe.budzets.domain.model.Category
import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.Outcome
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.ok
import lv.kristapsbe.budzets.domain.surplus.BoostStatus
import lv.kristapsbe.budzets.domain.surplus.ClosureError
import lv.kristapsbe.budzets.domain.surplus.InterestFigure
import lv.kristapsbe.budzets.domain.surplus.SurplusError
import lv.kristapsbe.budzets.domain.ym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SurplusRepositoryTest : DbTest() {

    private val march = ym("2026-03")
    private val april = ym("2026-04")

    private lateinit var food: Category
    private lateinit var travel: Category

    /** March (31 days): overall and food both 10.00/day = 310, food spent 210 → food surplus 100, no unallocated. */
    private suspend fun seedMarch() {
        food = categories.create("Food")
        travel = categories.create("Travel")
        budgets.setTarget(BudgetScope.Overall, BudgetTarget(dailyMinor = 1_000), march) // 310
        budgets.setTarget(BudgetScope.Category(food.id), BudgetTarget(dailyMinor = 1_000), march) // 310
        expenses.add(eur(210), food.id, LocalDate.of(2026, 3, 10))
    }

    private suspend fun balance(pocket: SurplusPocket) = surplus.balances.first()[pocket] ?: eur(0)

    @Test
    fun `closing persists credits and a snapshot, and is idempotent`() = runTest {
        seedMarch()
        val closure = surplus.closeMonth(march).ok()
        assertEquals(1, closure.revision)
        assertEquals(eur(100), balance(SurplusPocket.Category(food.id)))

        assertEquals(ClosureError.NothingToChange, surplus.closeMonth(march).err())
        assertEquals(1, surplus.ledger.first().size)
        assertEquals(closure, surplus.latestClosure(march))
        assertEquals(setOf(march), surplus.closedMonths.first())
    }

    @Test
    fun `concurrent closes of the same month credit surplus exactly once`() = runTest {
        seedMarch()
        val results = (1..5).map { async { surplus.closeMonth(march) } }.awaitAll()
        assertEquals(1, results.count { it is Outcome.Ok })
        assertEquals(1, surplus.ledger.first().size)
        assertEquals(eur(100), balance(SurplusPocket.Category(food.id)))
    }

    @Test
    fun `expense change after closing is detected and re-close posts only the delta`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        assertFalse(surplus.hasChangesSinceClosing(march))

        expenses.add(eur(30), food.id, LocalDate.of(2026, 3, 20))
        assertTrue(surplus.hasChangesSinceClosing(march))
        assertTrue(surplus.hasChangesSinceClosing(surplus.ledger.first(), budgets.loadMonthSummary(march)))

        assertEquals(2, surplus.closeMonth(march).ok().revision)
        assertEquals(2, surplus.ledger.first().size)
        assertEquals(eur(70), balance(SurplusPocket.Category(food.id)))
        assertFalse(surplus.hasChangesSinceClosing(march))
    }

    @Test
    fun `transfer persists both legs`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        surplus.transfer(SurplusPocket.Category(food.id), SurplusPocket.Category(travel.id), eur(60), "trip").ok()
        assertEquals(eur(40), balance(SurplusPocket.Category(food.id)))
        assertEquals(eur(60), balance(SurplusPocket.Category(travel.id)))
        assertEquals(
            SurplusError.InsufficientSurplus(eur(40)),
            surplus.transfer(SurplusPocket.Category(food.id), SurplusPocket.Category(travel.id), eur(41)).err(),
        )
    }

    @Test
    fun `a transfer that fails half-way leaves no partial rows`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        // Both legs get the same id, so inserting the second leg violates the primary key.
        val broken = SurplusRepository(db, budgets, clock, newId = { "duplicate-id" })
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { broken.transfer(SurplusPocket.Category(food.id), SurplusPocket.Category(travel.id), eur(10)) }
        }
        assertEquals(1, surplus.ledger.first().size)
        assertEquals(eur(100), balance(SurplusPocket.Category(food.id)))
    }

    @Test
    fun `a transfer from all surplus persists every leg, Unallocated first`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        surplus.addOneOff(april, eur(25)).ok()
        val legs = surplus.transferFromAll(SurplusPocket.Category(travel.id), eur(110), "trip").ok()

        assertEquals(4, legs.size)
        assertEquals(eur(0), balance(SurplusPocket.Unallocated))
        assertEquals(eur(15), balance(SurplusPocket.Category(food.id)))
        assertEquals(eur(110), balance(SurplusPocket.Category(travel.id)))
        assertEquals(6, surplus.ledger.first().size)
        assertEquals(
            SurplusError.InsufficientSurplus(eur(15)),
            surplus.transferFromAll(SurplusPocket.Category(travel.id), eur(16)).err(),
        )
    }

    @Test
    fun `a transfer from all surplus that fails half-way leaves no partial rows`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        surplus.addOneOff(april, eur(25)).ok()
        val broken = SurplusRepository(db, budgets, clock, newId = { "duplicate-id" })
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { broken.transferFromAll(SurplusPocket.Category(travel.id), eur(110)) }
        }
        assertEquals(2, surplus.ledger.first().size)
        assertEquals(eur(25), balance(SurplusPocket.Unallocated))
    }

    @Test
    fun `boost allocation, double allocation refused, release restores`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        val boost = surplus.allocateBoost(SurplusPocket.Category(food.id), travel.id, april, eur(80)).ok()
        assertEquals(eur(20), balance(SurplusPocket.Category(food.id)))
        assertEquals(eur(80), budgets.loadMonthSummary(april).categories.getValue(travel.id).boost)

        assertEquals(
            SurplusError.InsufficientSurplus(eur(20)),
            surplus.allocateBoost(SurplusPocket.Category(food.id), travel.id, april, eur(80)).err(),
        )
        assertEquals(SurplusError.MonthInPast, surplus.allocateBoost(SurplusPocket.Category(food.id), travel.id, march, eur(1)).err())

        val released = surplus.releaseBoost(boost.id).ok()
        assertEquals(BoostStatus.RELEASED, released.status)
        assertEquals(eur(100), balance(SurplusPocket.Category(food.id)))
        assertEquals(eur(0), budgets.loadMonthSummary(april).totalBoosts)
        assertEquals(listOf(BoostStatus.RELEASED), surplus.boosts.first().map { it.status })
        assertEquals(SurplusError.AlreadyReleased, surplus.releaseBoost(boost.id).err())
    }

    /** April's food row as the Overview sees it, debt taken out (Q43). */
    private suspend fun aprilFood(): CategorySummary =
        MonthSummaryCalculator.withDebt(budgets.loadMonthSummary(april), surplus.balances.first(), april, surplus.closedMonths.first())
            .categories.getValue(food.id)

    @Test
    fun `paying off a debt, then boosting from all surplus, covers this month's overspend`() = runTest {
        // March closes with food 40 over its 310, so food owes 40. A one-off puts 100 in Unallocated.
        food = categories.create("Food")
        travel = categories.create("Travel")
        budgets.setTarget(BudgetScope.Overall, BudgetTarget(dailyMinor = 1_000), march)
        budgets.setTarget(BudgetScope.Category(food.id), BudgetTarget(dailyMinor = 1_000), march)
        expenses.add(eur(350), food.id, LocalDate.of(2026, 3, 10))
        surplus.closeMonth(march).ok()
        surplus.addOneOff(april, eur(100)).ok()
        // April: food has 300 and has spent 330.
        expenses.add(eur(330), food.id, LocalDate.of(2026, 4, 10))
        assertEquals(eur(-70), aprilFood().left)

        surplus.transferFromAll(SurplusPocket.Category(food.id), eur(40)).ok()
        assertEquals(eur(-30), aprilFood().left)

        // Add surplus sets money aside for food; this month's figures don't change (Q46).
        surplus.transferFromAll(SurplusPocket.Category(food.id), eur(10)).ok()
        assertEquals(eur(-30), aprilFood().left)

        // A boost does (Q58): food's own 10 first, then 20 from Unallocated (Q59).
        val boosts = surplus.allocateBoostFromAll(food.id, april, eur(30), "over").ok()
        assertEquals(listOf(SurplusPocket.Category(food.id), SurplusPocket.Unallocated), boosts.map { it.source })
        assertEquals(listOf(eur(10), eur(20)), boosts.map { it.amount })
        assertEquals(boosts.toSet(), surplus.boosts.first().toSet())
        val row = aprilFood()
        assertEquals(eur(30), row.boost)
        assertEquals(eur(0), row.left)
        assertFalse(row.isOver)
        assertEquals(eur(0), balance(SurplusPocket.Category(food.id)))
        assertEquals(eur(30), balance(SurplusPocket.Unallocated))

        // Each is an ordinary boost: releasing one returns only its own part.
        surplus.releaseBoost(boosts[1].id).ok()
        assertEquals(eur(50), balance(SurplusPocket.Unallocated))
        assertEquals(eur(10), aprilFood().boost)
    }

    @Test
    fun `a boost from all surplus is refused when there isn't enough, and a failure half-way leaves no rows`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        surplus.addOneOff(april, eur(25)).ok()
        assertEquals(SurplusError.InsufficientSurplus(eur(125)), surplus.allocateBoostFromAll(travel.id, april, eur(126)).err())
        assertEquals(SurplusError.MonthInPast, surplus.allocateBoostFromAll(travel.id, march, eur(1)).err())

        val broken = SurplusRepository(db, budgets, clock, newId = { "duplicate-id" })
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { broken.allocateBoostFromAll(travel.id, april, eur(110)) }
        }
        assertEquals(2, surplus.ledger.first().size)
        assertEquals(emptyList<Any>(), surplus.boosts.first())
        assertEquals(eur(25), balance(SurplusPocket.Unallocated))
    }

    @Test
    fun `reopen reverses, is refused once surplus has been moved`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        val reopened = surplus.reopenMonth(march).ok()
        assertFalse(reopened.isClosed)
        assertEquals(eur(0), balance(SurplusPocket.Category(food.id)))
        assertEquals(emptySet<Any>(), surplus.closedMonths.first())
        assertEquals(ClosureError.NotClosed, surplus.reopenMonth(march).err())

        assertEquals(2, surplus.closeMonth(march).ok().revision)
        surplus.transfer(SurplusPocket.Category(food.id), SurplusPocket.Category(travel.id), eur(100)).ok()
        assertTrue(surplus.reopenMonth(march).err() is ClosureError.WouldGoNegative)
    }

    @Test
    fun `cannot boost a closed month`() = runTest {
        seedMarch()
        surplus.closeMonth(march).ok()
        surplus.closeMonth(april).ok() // current month may be closed early
        assertEquals(SurplusError.MonthClosed, surplus.allocateBoost(SurplusPocket.Category(food.id), travel.id, april, eur(1)).err())
    }

    @Test
    fun `close state follows closing, later changes and reopening`() = runTest {
        val food = categories.create("Food")
        budgets.setTarget(BudgetScope.Category(food.id), BudgetTarget(dailyMinor = 1_000), ym("2026-03")) // 310
        expenses.add(eur(300), food.id, LocalDate.of(2026, 3, 5))
        val pocket = SurplusPocket.Category(food.id)
        val flow = surplus.observeCloseState(ym("2026-03"))

        val open = flow.first()
        assertNull(open.latest)
        assertEquals(mapOf(pocket to eur(10)), open.review.pending)

        surplus.closeMonth(ym("2026-03")).ok()
        val closed = flow.first { it.latest != null }
        assertTrue(closed.latest!!.isClosed)
        assertEquals(1, closed.latest.revision)
        assertTrue(closed.review.pending.isEmpty())
        assertEquals(mapOf(pocket to eur(10)), closed.review.recorded)

        expenses.add(eur(4), food.id, LocalDate.of(2026, 3, 6))
        assertEquals(mapOf(pocket to eur(-4)), flow.first { it.review.pending.isNotEmpty() }.review.pending)

        surplus.reopenMonth(ym("2026-03")).ok()
        val reopened = flow.first { it.latest?.isClosed == false }
        assertTrue(reopened.review.recorded.isEmpty())
        assertEquals(mapOf(pocket to eur(6)), reopened.review.pending)
    }

    @Test
    fun `interest is estimated at today's rate until the month is closed, then locked with its rate until reopened`() = runTest {
        // February leaves Food €120 in debt, and March adds €100 more. (A March close that paid
        // February's debt off couldn't be reopened: that rule is unchanged.)
        val food = categories.create("Food")
        budgets.setTarget(BudgetScope.Overall, BudgetTarget(monthlyMinor = eur(500).minor), ym("2026-02"))
        budgets.setTarget(BudgetScope.Category(food.id), BudgetTarget(monthlyMinor = eur(500).minor), ym("2026-02"))
        expenses.add(eur(620), food.id, LocalDate.of(2026, 2, 3))
        expenses.add(eur(600), food.id, LocalDate.of(2026, 3, 3))
        surplus.closeMonth(ym("2026-02")).ok()
        val pocket = SurplusPocket.Category(food.id)

        val rate = MutableStateFlow(InterestRate(1_200))
        val rated = SurplusRepository(db, budgets, clock, ids::next, interestRate = rate)
        val flow = rated.observeCloseState(march)
        val estimate = flow.first()
        assertEquals(InterestFigure(eur(1, 20), InterestRate(1_200), isCharged = false, mapOf(pocket to eur(1, 20))), estimate.interest)

        rate.value = InterestRate(600)
        assertEquals(eur(0, 60), flow.first { it.interest.rate == InterestRate(600) }.interest.amount)

        val closure = rated.closeMonth(march).ok()
        assertEquals(InterestRate(600), closure.interestRate)
        val charged = flow.first { it.latest?.isClosed == true }.interest
        assertEquals(InterestFigure(eur(0, 60), InterestRate(600), isCharged = true, mapOf(pocket to eur(0, 60))), charged)
        // February's €120, March's €100 and March's interest on the €120.
        assertEquals(eur(-220, -60), rated.balances.first().getValue(pocket))

        // A rate change later doesn't touch the closed month.
        rate.value = InterestRate(2_400)
        assertEquals(charged, flow.first { it.latest?.isClosed == true }.interest)
        // February was closed with interest off.
        assertEquals(mapOf(ym("2026-02") to InterestRate.OFF, march to InterestRate(600)), rated.closedRates.first())

        // Reopening gives the interest back; the month is estimated again, at today's rate.
        rated.reopenMonth(march).ok()
        val reopened = flow.first { it.latest?.isClosed == false }.interest
        assertEquals(InterestFigure(eur(2, 40), InterestRate(2_400), isCharged = false, mapOf(pocket to eur(2, 40))), reopened)
        assertEquals(eur(-120), rated.balances.first().getValue(pocket))

        assertEquals(InterestRate(2_400), rated.closeMonth(march).ok().interestRate)
        assertEquals(eur(-222, -40), rated.balances.first().getValue(pocket))
    }

    @Test
    fun `without a rate nothing is charged, as before`() = runTest {
        val food = categories.create("Food")
        budgets.setTarget(BudgetScope.Category(food.id), BudgetTarget(monthlyMinor = eur(500).minor), ym("2026-02"))
        expenses.add(eur(620), food.id, LocalDate.of(2026, 2, 3))
        surplus.closeMonth(ym("2026-02")).ok()

        assertEquals(InterestFigure(eur(0), InterestRate.OFF, isCharged = false), surplus.observeCloseState(march).first().interest)
        assertEquals(InterestRate.OFF, surplus.closeMonth(march).ok().interestRate)
        assertTrue(surplus.ledger.first().none { it.type.isInterest })
    }
}
