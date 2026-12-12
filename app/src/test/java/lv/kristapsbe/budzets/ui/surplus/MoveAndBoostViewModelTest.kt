package lv.kristapsbe.budzets.ui.surplus

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import lv.kristapsbe.budzets.domain.calculation.AmountError
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.BudgetScope
import lv.kristapsbe.budzets.domain.model.BudgetTarget
import lv.kristapsbe.budzets.domain.model.Category
import lv.kristapsbe.budzets.domain.model.SurplusPocket
import lv.kristapsbe.budzets.domain.ok
import lv.kristapsbe.budzets.domain.surplus.BoostStatus
import lv.kristapsbe.budzets.domain.ym
import lv.kristapsbe.budzets.ui.ViewModelTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MoveAndBoostViewModelTest : ViewModelTest() {

    private lateinit var food: Category
    private lateinit var fun_: Category
    private val foodPocket get() = SurplusPocket.Category(food.id)
    private val funPocket get() = SurplusPocket.Category(fun_.id)

    /** March closed with Food 100 unspent; Fun has no surplus. */
    private suspend fun setUp() {
        food = categories.create("Food")
        fun_ = categories.create("Fun")
        budgets.setTarget(BudgetScope.Category(food.id), BudgetTarget(monthlyMinor = 10_000), ym("2026-03"))
        surplus.closeMonth(ym("2026-03")).ok()
    }

    private fun move(vararg args: Pair<String, Any?>, handle: SavedStateHandle = SavedStateHandle(mapOf(*args))) =
        MoveSurplusViewModel(handle, surplus, categories, settings, clock, decimalSeparator = '.')

    private fun boost(vararg args: Pair<String, Any?>, handle: SavedStateHandle = SavedStateHandle(mapOf(*args))) =
        BoostViewModel(handle, surplus, budgets, categories, settings, clock, decimalSeparator = '.')

    /** On top of [setUp]: 25 in Unallocated, and Fun given 50 for April with [funSpent] spent. */
    private suspend fun setUpOverspentFun(funSpent: Long = 80) {
        setUp()
        surplus.addOneOff(ym("2026-04"), eur(25)).ok()
        budgets.setTarget(BudgetScope.Category(fun_.id), BudgetTarget(monthlyMinor = 5_000), ym("2026-04"))
        expenses.add(eur(funSpent), fun_.id, LocalDate.of(2026, 4, 2))
    }

    private suspend fun MoveSurplusViewModel.awaitEditing(p: (MoveSurplusState.Editing) -> Boolean = { true }) =
        awaitValue({ state }) { it is MoveSurplusState.Editing && p(it) } as MoveSurplusState.Editing

    private suspend fun BoostViewModel.awaitEditing(p: (BoostState.Editing) -> Boolean = { true }) =
        awaitValue({ state }) { it is BoostState.Editing && p(it) } as BoostState.Editing

    @Test
    fun `move preselects the only pocket with surplus and offers every other destination`() = runTest {
        setUp()
        val state = move().awaitEditing()
        assertEquals(foodPocket, state.form.from)
        assertEquals(listOf(foodPocket), state.sources.map { it.label.pocket })
        assertEquals(listOf(funPocket, SurplusPocket.Unallocated), state.destinations.map { it.label.pocket })
        assertEquals(eur(100), state.available)
    }

    @Test
    fun `move validates, offers all, and records both legs`() = runTest {
        setUp()
        val vm = move()
        vm.awaitEditing()
        vm.save()
        val missing = vm.awaitEditing { it.missingTo }
        assertEquals(AmountError.EMPTY, missing.amountError)

        vm.selectTo(funPocket)
        vm.onAmountChange("100.01")
        assertEquals(eur(100), vm.awaitEditing { it.form.amountText == "100.01" }.exceedsAvailable)
        vm.save()
        assertEquals(eur(100), surplus.balances.first()[foodPocket]) // nothing moved

        vm.useAll()
        assertEquals("100.00", vm.awaitEditing { it.form.amountText == "100.00" }.form.amountText)
        vm.onNoteChange(" for fun ")
        vm.save()
        awaitValue({ vm.state }) { it == MoveSurplusState.Done }
        val balances = surplus.balances.first()
        assertEquals(eur(0), balances[foodPocket])
        assertEquals(eur(100), balances[funPocket])
        assertEquals("for fun", surplus.ledger.first().last().note)
    }

    /** Fun spends [amount] in March with no amount set, and March is closed again: Fun owes it. */
    private suspend fun funOwes(amount: Long) {
        expenses.add(eur(amount), fun_.id, LocalDate.of(2026, 3, 9))
        surplus.closeMonth(ym("2026-03")).ok()
    }

    @Test
    fun `paying off preselects the pocket in debt and fills in what it owes`() = runTest {
        setUp()
        funOwes(30)
        val state = move("to" to funPocket.key()).awaitEditing { it.form.to != null }
        assertEquals(MoveForm(foodPocket, funPocket, "30.00", ""), state.form)
        assertEquals(eur(-30), state.payingOff?.balance)
        assertNull(state.exceedsAvailable)
    }

    @Test
    fun `paying off a debt larger than the source fills in what the source has`() = runTest {
        setUp()
        funOwes(130)
        assertEquals("100.00", move("to" to funPocket.key()).awaitEditing { it.form.to != null }.form.amountText)
    }

    @Test
    fun `adding to a pocket that owes nothing fills in no amount, and an archived one in debt can still be paid off`() = runTest {
        setUp()
        // Q46: Add surplus on a category that isn't in debt.
        val plain = move("to" to funPocket.key()).awaitEditing { it.form.to != null }
        assertEquals(MoveForm(foodPocket, funPocket, "", ""), plain.form)
        assertNull(plain.payingOff)
        assertNull(plain.allSurplus)

        funOwes(30)
        categories.archive(fun_.id, ym("2026-04"))
        val archived = move("to" to funPocket.key()).awaitEditing { it.form.to != null }
        assertEquals(listOf(funPocket, SurplusPocket.Unallocated), archived.destinations.map { it.label.pocket })
        assertEquals("30.00", archived.form.amountText)
    }

    /** Besides Food's €100: [unallocated] as a one-off in April, and Fun owing [funDebt] if set. */
    private suspend fun spreadOut(unallocated: Long = 50, funDebt: Long? = null) {
        setUp()
        funDebt?.let { funOwes(it) }
        surplus.addOneOff(ym("2026-04"), eur(unallocated)).ok()
    }

    @Test
    fun `paying off from several pockets takes from all the saved surplus`() = runTest {
        spreadOut(funDebt = 130)
        val vm = move("to" to funPocket.key())
        val state = vm.awaitEditing { it.form.to != null }
        // Q47: whichever is lower, the debt or everything saved.
        assertEquals(MoveForm(null, funPocket, "130.00", "", fromAll = true), state.form)
        assertEquals(eur(150), state.allSurplus)
        assertEquals(eur(150), state.available)
        assertNull(state.exceedsAvailable)
        assertEquals(
            listOf(SurplusPocket.Unallocated to eur(50), foodPocket to eur(80)),
            state.draw.map { it.label.pocket to it.balance },
        )

        vm.save()
        awaitValue({ vm.state }) { it == MoveSurplusState.Done }
        val balances = surplus.balances.first()
        assertEquals(eur(0), balances[funPocket])
        assertEquals(eur(0), balances[SurplusPocket.Unallocated])
        assertEquals(eur(20), balances[foodPocket])
    }

    @Test
    fun `paying off a debt larger than all the saved surplus fills in everything saved`() = runTest {
        spreadOut(funDebt = 200)
        assertEquals("150.00", move("to" to funPocket.key()).awaitEditing { it.form.to != null }.form.amountText)
    }

    @Test
    fun `adding to a category takes from all the other pockets, with the amount left to the user`() = runTest {
        spreadOut()
        val vm = move("to" to funPocket.key())
        val state = vm.awaitEditing { it.form.to != null }
        assertEquals(MoveForm(null, funPocket, "", "", fromAll = true), state.form)
        assertTrue(state.draw.isEmpty())

        vm.useAll()
        assertEquals("150.00", vm.awaitEditing { it.form.amountText.isNotEmpty() }.form.amountText)
        vm.onAmountChange("150.01")
        assertEquals(eur(150), vm.awaitEditing { it.form.amountText == "150.01" }.exceedsAvailable)
    }

    @Test
    fun `all the saved surplus leaves out the destination's own`() = runTest {
        spreadOut()
        // Adding to Food: only Unallocated has surplus besides it, so that is the source.
        val toFood = move("to" to foodPocket.key()).awaitEditing { it.form.to != null }
        assertEquals(MoveForm(SurplusPocket.Unallocated, foodPocket, "", ""), toFood.form)
        assertEquals(eur(50), toFood.allSurplus) // still offered: two pockets have surplus

        val vm = move()
        vm.awaitEditing()
        vm.selectAll()
        vm.selectTo(SurplusPocket.Unallocated)
        assertEquals(eur(100), vm.awaitEditing { it.form.to != null }.available)
        vm.selectFrom(foodPocket)
        assertFalse(vm.awaitEditing { !it.form.fromAll }.form.fromAll)
    }

    @Test
    fun `all the saved surplus is offered only when more than one pocket has some`() = runTest {
        setUp()
        val vm = move()
        assertNull(vm.awaitEditing().allSurplus)
        vm.selectTo(funPocket)
        vm.onAmountChange("10")
        vm.save()
        awaitValue({ vm.state }) { it == MoveSurplusState.Done }
        assertEquals(eur(10), surplus.balances.first()[funPocket])
    }

    @Test
    fun `taking from all the saved surplus survives process death`() = runTest {
        spreadOut(funDebt = 30)
        val handle = SavedStateHandle(mapOf("to" to funPocket.key()))
        move(handle = handle).awaitEditing { it.form.to != null }
        val restored = move(handle = SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        assertEquals(MoveForm(null, funPocket, "30.00", "", fromAll = true), restored.awaitEditing().form)
    }

    @Test
    fun `move form survives process death`() = runTest {
        setUp()
        val handle = SavedStateHandle()
        val first = move(handle = handle)
        first.awaitEditing()
        first.selectTo(funPocket)
        first.onAmountChange("12")
        val restored = move(handle = SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        assertEquals(MoveForm(foodPocket, funPocket, "12", ""), restored.awaitEditing().form)
    }

    @Test
    fun `boost preselects the category and its own surplus, and previews the new budget`() = runTest {
        setUp()
        budgets.setTarget(BudgetScope.Category(food.id), BudgetTarget(monthlyMinor = 30_000), ym("2026-04"))
        val vm = boost("categoryId" to food.id.value)
        val state = vm.awaitEditing()
        assertEquals(food.id, state.form.destination)
        assertEquals(foodPocket, state.form.source)
        assertEquals(ym("2026-04"), state.month)
        assertEquals(eur(300), state.currentBudget)

        vm.onAmountChange("40")
        assertEquals(eur(40), vm.awaitEditing { it.amount != null }.amount)
        vm.save()
        awaitValue({ vm.state }) { it == BoostState.Done }

        val saved = surplus.boosts.first().single()
        assertEquals(BoostStatus.ACTIVE, saved.status)
        assertEquals(eur(340), budgets.loadMonthSummary(ym("2026-04")).categories.getValue(food.id).effective)
        assertEquals(eur(60), surplus.balances.first()[foodPocket])
    }

    @Test
    fun `boost months start at the current month and skip nothing closed`() = runTest {
        setUp()
        val vm = boost()
        vm.awaitEditing()
        vm.previousMonth()
        assertEquals(ym("2026-04"), vm.awaitEditing().month) // no earlier than now
        vm.nextMonth()
        assertEquals(ym("2026-05"), vm.awaitEditing { it.month == ym("2026-05") }.month)

        // Close the current month early: it can no longer be boosted.
        surplus.closeMonth(ym("2026-04")).ok()
        vm.goToCurrentMonth()
        val closed = vm.awaitEditing { it.month == ym("2026-04") && it.monthClosed }
        assertTrue(closed.monthClosed)
        vm.selectDestination(fun_.id)
        vm.onAmountChange("5")
        vm.save()
        assertTrue(surplus.boosts.first().isEmpty())
    }

    @Test
    fun `boost from a different pocket than the destination`() = runTest {
        setUp()
        val vm = boost("categoryId" to fun_.id.value, "month" to "2026-06")
        val state = vm.awaitEditing()
        assertEquals(ym("2026-06"), state.month)
        assertEquals(fun_.id, state.form.destination)
        assertEquals(foodPocket, state.form.source) // Fun has none; Food is the only pocket with surplus
        assertFalse(state.missingSource)
        assertNull(state.amount)
    }

    @Test
    fun `a deleted category is never a destination, even while the current month is closed`() = runTest {
        setUp()
        expenses.add(eur(1), fun_.id, java.time.LocalDate.of(2026, 4, 2))
        surplus.closeMonth(ym("2026-04")).ok() // from now on Fun stays in April
        surplus.deleteCategory(fun_.id)

        assertFalse(funPocket in move().awaitEditing().destinations.map { it.label.pocket })
        val vm = boost()
        vm.nextMonth()
        assertFalse(funPocket in vm.awaitEditing { it.month == ym("2026-05") }.destinations.map { it.label.pocket })
    }

    @Test
    fun `boosting an overspent category takes from all saved surplus and fills in what it is over by`() = runTest {
        setUpOverspentFun()
        val vm = boost("categoryId" to fun_.id.value)
        val state = vm.awaitEditing()
        assertEquals(BoostForm(fun_.id, null, "30.00", "", fromAll = true), state.form)
        assertEquals(eur(125), state.allSurplus)
        assertEquals(eur(125), state.available)
        assertFalse(state.missingSource)
        // Fun has nothing saved, so Unallocated gives first, then Food.
        assertEquals(
            listOf(SurplusPocket.Unallocated to eur(25), foodPocket to eur(5)),
            state.draw.map { it.label.pocket to it.balance },
        )

        vm.save()
        awaitValue({ vm.state }) { it == BoostState.Done }
        val saved = surplus.boosts.first()
        assertEquals(mapOf(SurplusPocket.Unallocated to eur(25), foodPocket to eur(5)), saved.associate { it.source to it.amount })
        assertEquals(setOf(fun_.id), saved.map { it.destination }.toSet())
        val april = budgets.loadMonthSummary(ym("2026-04")).categories.getValue(fun_.id)
        assertEquals(eur(30), april.boost)
        assertEquals(eur(0), april.left)
    }

    @Test
    fun `the amount filled in is at most what is saved, and nothing when the category isn't over`() = runTest {
        setUpOverspentFun(funSpent = 300)
        assertEquals("125.00", boost("categoryId" to fun_.id.value).awaitEditing().form.amountText)
        // Food is not over: nothing to fill in.
        assertEquals("", boost("categoryId" to food.id.value).awaitEditing().form.amountText)
        // A later month isn't over yet either.
        assertEquals("", boost("categoryId" to fun_.id.value, "month" to "2026-05").awaitEditing().form.amountText)
    }

    @Test
    fun `a boost from all saved surplus takes the category's own first`() = runTest {
        setUpOverspentFun()
        val vm = boost("categoryId" to food.id.value)
        assertTrue(vm.awaitEditing().form.fromAll)
        vm.onAmountChange("110")
        val state = vm.awaitEditing { it.draw.isNotEmpty() }
        assertEquals(listOf(foodPocket to eur(100), SurplusPocket.Unallocated to eur(10)), state.draw.map { it.label.pocket to it.balance })

        vm.onAmountChange("126")
        assertEquals(eur(125), vm.awaitEditing { it.amount == eur(126) }.exceedsAvailable)
    }

    @Test
    fun `all saved surplus is offered for a boost only when more than one pocket has some, and a pocket can still be chosen`() = runTest {
        setUp()
        val single = boost().awaitEditing()
        assertNull(single.allSurplus)
        assertFalse(single.form.fromAll)

        surplus.addOneOff(ym("2026-04"), eur(25)).ok()
        // From the Surplus tab, with no category, "All" is offered but not chosen.
        val vm = boost()
        val general = vm.awaitEditing { it.allSurplus != null }
        assertFalse(general.form.fromAll)
        assertNull(general.form.source)

        vm.selectAll()
        assertTrue(vm.awaitEditing { it.form.fromAll }.form.fromAll)
        vm.selectSource(foodPocket)
        val picked = vm.awaitEditing { !it.form.fromAll }
        assertEquals(foodPocket, picked.form.source)
        assertEquals(eur(100), picked.available)
    }

    @Test
    fun `a boost taking from all saved surplus survives process death`() = runTest {
        setUpOverspentFun()
        val handle = SavedStateHandle(mapOf("categoryId" to fun_.id.value))
        boost(handle = handle).awaitEditing()
        val restored = boost(handle = SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) }))
        assertEquals(BoostForm(fun_.id, null, "30.00", "", fromAll = true), restored.awaitEditing().form)
    }
}
