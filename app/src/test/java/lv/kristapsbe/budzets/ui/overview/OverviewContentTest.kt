package lv.kristapsbe.budzets.ui.overview

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import lv.kristapsbe.budzets.domain.calculation.CategorySummary
import lv.kristapsbe.budzets.domain.calculation.DailyAllowance
import lv.kristapsbe.budzets.domain.calculation.MonthSummary
import lv.kristapsbe.budzets.domain.calculation.PaceCalculator
import lv.kristapsbe.budzets.domain.eur
import lv.kristapsbe.budzets.domain.model.CategoryId
import lv.kristapsbe.budzets.domain.model.CurrencySpec
import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.surplus.InterestFigure
import lv.kristapsbe.budzets.domain.ym
import lv.kristapsbe.budzets.ui.components.awaitEquals
import lv.kristapsbe.budzets.ui.theme.BudzetsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverviewContentTest {

    @get:Rule
    val compose = createComposeRule()

    /** The list inside a month page: the pager around it can scroll to an index too. */
    private val verticalList = hasScrollToIndexAction() and keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

    private val food = CategoryId("food")
    private val fun_ = CategoryId("fun")
    private val april = ym("2026-04")

    private fun ready(
        summary: MonthSummary,
        rows: List<CategoryRow>,
        hasCategories: Boolean = true,
        closeStatus: CloseStatus = CloseStatus.OPEN,
        backupReminder: BackupReminder? = null,
        daily: DailyAllowance? = null,
        debt: Money = Money.ZERO,
        surplusAtEndOf: YearMonth? = null,
    ) = OverviewUiState.Ready(
        month = april,
        isCurrentMonth = true,
        currency = CurrencySpec.DEFAULT,
        summary = summary,
        pace = PaceCalculator.pace(summary, LocalDate.of(2026, 4, 15)),
        rows = rows,
        closeStatus = closeStatus,
        savedSurplus = eur(42),
        hasCategories = hasCategories,
        backupReminder = backupReminder,
        daily = daily,
        debt = debt,
        surplusAtEndOf = surplusAtEndOf,
    )

    private fun show(state: OverviewUiState, actions: OverviewActions = OverviewActions()) {
        compose.setContent { BudzetsTheme { OverviewContent(state, actions) } }
    }

    @Test
    fun `first launch explains the next step and offers starter categories`() {
        var clicked = false
        val empty = MonthSummary(april, null, false, emptyMap())
        show(ready(empty, emptyList(), hasCategories = false), OverviewActions(onAddStarterCategories = { clicked = true }))

        compose.onNodeWithText("No categories yet").assertIsDisplayed()
        compose.onNodeWithText("Add expense").assertDoesNotExist()
        compose.onNodeWithText("Add starter categories").performClick()
        assertEquals(true, clicked)
    }

    @Test
    fun `no budget shows setup prompt, add expense is available`() {
        val summary = MonthSummary(april, null, false, emptyMap())
        val rows = listOf(CategoryRow(food, "Food", false, CategorySummary(food, null, Money.ZERO, Money.ZERO)))
        show(ready(summary, rows))

        compose.onNodeWithText("No budget for this month").assertIsDisplayed()
        compose.onNodeWithText("Set up budgets").assertIsDisplayed()
        compose.onNodeWithText("Add expense").assertIsDisplayed()
    }

    @Test
    fun `budget card separates base and boosts, over-budget is stated in text`() {
        val foodSummary = CategorySummary(food, eur(300), eur(50), eur(355)) // over by 5
        val funSummary = CategorySummary(fun_, eur(100), Money.ZERO, eur(40))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to foodSummary, fun_ to funSummary))
        show(ready(summary, listOf(CategoryRow(food, "Food", false, foodSummary), CategoryRow(fun_, "Fun", false, funSummary))))

        compose.onNodeWithText("€255.00 left").assertIsDisplayed() // 650 - 395
        compose.onNodeWithText("€395.00 of €650.00 spent").assertIsDisplayed()
        compose.onNodeWithText("Base budget").assertIsDisplayed()
        compose.onNodeWithText("+€50.00").assertIsDisplayed()
        compose.onNodeWithText("Saved surplus").assertIsDisplayed()

        // Category rows are below the fold on a small screen: scroll like a user would.
        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("Over by €5.00"))
        compose.onNodeWithText("Over by €5.00").assertIsDisplayed()
        compose.onNodeWithText("+€50.00 boost").assertIsDisplayed()
        list.performScrollToNode(hasText("€60.00 left"))
        compose.onNodeWithText("€60.00 left").assertIsDisplayed()
    }

    @Test
    fun `debt comes out of the month's figures, and is named on the card, the row and the surplus card`() {
        val foodSummary = CategorySummary(food, eur(300), Money.ZERO, eur(100))
        val funSummary = CategorySummary(fun_, eur(100), Money.ZERO, eur(40), debt = eur(40))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to foodSummary, fun_ to funSummary))
        show(ready(summary, listOf(CategoryRow(food, "Food", false, foodSummary), CategoryRow(fun_, "Fun", false, funSummary)), debt = eur(40)))

        compose.onNodeWithText("At the end of", substring = true).assertDoesNotExist() // open: today's figures
        compose.onNodeWithText("€420.00 left").assertIsDisplayed() // 600 − 40 − 140
        compose.onNodeWithText("€140.00 of €560.00 spent").assertIsDisplayed()
        compose.onNodeWithText("Debt to repay").assertIsDisplayed()
        compose.onNodeWithText("−€40.00").assertIsDisplayed()

        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("Debt"))
        compose.onNodeWithText("€40.00").assertIsDisplayed() // on the surplus card, beside what's saved
        compose.onNodeWithText("€42.00").assertIsDisplayed()
        list.performScrollToNode(hasText("−€40.00 debt"))
        compose.onNodeWithText("€20.00 left").assertIsDisplayed() // 100 − 40 − 40
        compose.onNodeWithText("€40.00 of €60.00").assertIsDisplayed()
    }

    @Test
    fun `a closed month's surplus card says its figures are as at the month's end (Q63)`() {
        val foodSummary = CategorySummary(food, eur(300), Money.ZERO, eur(100))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to foodSummary))
        show(ready(summary, listOf(CategoryRow(food, "Food", false, foodSummary)), closeStatus = CloseStatus.CLOSED, debt = eur(40), surplusAtEndOf = april))

        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("At the end of April 2026"))
        compose.onNodeWithText("At the end of April 2026").assertIsDisplayed()
        compose.onNodeWithText("Debt").assertIsDisplayed()
        compose.onNodeWithText("€42.00").assertIsDisplayed()
    }

    @Test
    fun `the month's interest on debt is named under the debt, estimated while open and as charged once closed (Q67)`() {
        val foodSummary = CategorySummary(food, eur(300), Money.ZERO, eur(100))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to foodSummary))
        val rows = listOf(CategoryRow(food, "Food", false, foodSummary))
        val estimate = InterestFigure(eur(0, 40), InterestRate(1_200), isCharged = false)
        show(ready(summary, rows, debt = eur(40)).copy(interest = estimate))
        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("Interest for this month: about €0.40 (12% a year)"))
        compose.onNodeWithText("Interest for this month: about €0.40 (12% a year)").assertIsDisplayed()
    }

    @Test
    fun `a closed month names the interest it charged, at the rate it was closed at`() {
        val foodSummary = CategorySummary(food, eur(300), Money.ZERO, eur(100))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to foodSummary))
        val rows = listOf(CategoryRow(food, "Food", false, foodSummary))
        show(
            ready(summary, rows, closeStatus = CloseStatus.CLOSED, debt = eur(40), surplusAtEndOf = april)
                .copy(interest = InterestFigure(eur(0, 40), InterestRate(1_250), isCharged = true)),
        )
        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("Interest charged for this month: €0.40 (12.5% a year)"))
        compose.onNodeWithText("Interest charged for this month: €0.40 (12.5% a year)").assertIsDisplayed()
    }

    @Test
    fun `with no interest to charge nothing is said about it`() {
        val foodSummary = CategorySummary(food, eur(300), Money.ZERO, eur(100))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to foodSummary))
        show(
            ready(summary, listOf(CategoryRow(food, "Food", false, foodSummary)), debt = eur(40))
                .copy(interest = InterestFigure(Money.ZERO, InterestRate(1_250), isCharged = false)),
        )
        compose.onNode(verticalList).performScrollToNode(hasText("Debt"))
        compose.onNodeWithText("Interest", substring = true).assertDoesNotExist()
    }

    @Test
    fun `debt larger than a category's budget reads as over, against zero`() {
        val funSummary = CategorySummary(fun_, eur(100), Money.ZERO, Money.ZERO, debt = eur(130))
        val summary = MonthSummary(april, eur(600), false, mapOf(fun_ to funSummary))
        show(ready(summary, listOf(CategoryRow(fun_, "Fun", false, funSummary)), debt = eur(130)))
        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("Over by €30.00"))
        list.performScrollToNode(hasText("€0.00 of €0.00"))
        list.performScrollToNode(hasText("−€130.00 debt"))
    }

    @Test
    fun `in a month with a budget, a category with no amount set counts as zero`() {
        val foodSummary = CategorySummary(food, eur(300), Money.ZERO, eur(100))
        val funSummary = CategorySummary(fun_, null, Money.ZERO, eur(25))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to foodSummary, fun_ to funSummary))
        show(ready(summary, listOf(CategoryRow(food, "Food", false, foodSummary), CategoryRow(fun_, "Fun", false, funSummary))))

        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("Over by €25.00"))
        list.performScrollToNode(hasText("€25.00 of €0.00"))
        compose.onNodeWithText("No budget", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Debt").assertDoesNotExist() // nothing owed, so the surplus card has no debt row
    }

    @Test
    fun `in a month with no budget at all, rows only report spending`() {
        val funSummary = CategorySummary(fun_, null, Money.ZERO, eur(25))
        val summary = MonthSummary(april, null, false, mapOf(fun_ to funSummary))
        show(ready(summary, listOf(CategoryRow(fun_, "Fun", false, funSummary))))

        val list = compose.onNode(verticalList)
        list.performScrollToNode(hasText("No budget · €25.00 spent"))
        compose.onNodeWithText("Over by", substring = true).assertDoesNotExist()
    }

    private val budgeted = CategorySummary(food, eur(600), Money.ZERO, eur(130))
    private fun budgetedMonth(daily: DailyAllowance?) =
        ready(MonthSummary(april, eur(600), false, mapOf(food to budgeted)), listOf(CategoryRow(food, "Food", false, budgeted)), daily = daily)

    @Test
    fun `daily amount sits under the status with what's left today`() {
        show(budgetedMonth(DailyAllowance(eur(31, 25), eur(30))))
        compose.onNodeWithText("€31.25 a day · €1.25 left today").assertIsDisplayed()
        compose.onNodeWithText("Pace guide", substring = true).assertIsDisplayed()
    }

    @Test
    fun `today over its daily amount is said in words`() {
        show(budgetedMonth(DailyAllowance(eur(10), eur(13))))
        compose.onNodeWithText("€10.00 a day · €3.00 over today").assertIsDisplayed()
    }

    @Test
    fun `no daily amount line without one`() {
        show(budgetedMonth(daily = null))
        compose.onNodeWithText("Pace guide", substring = true).assertIsDisplayed()
        compose.onNodeWithText("a day", substring = true).assertDoesNotExist()
    }

    @Test
    fun `swiping changes month, category rows included`() {
        val food = CategoryId("food")
        val row = CategorySummary(food, eur(100), Money.ZERO, eur(40))
        val summary = MonthSummary(april, eur(600), false, mapOf(food to row))
        val months = mutableListOf<YearMonth>()
        show(ready(summary, listOf(CategoryRow(food, "Food", false, row))), OverviewActions(onSelectMonth = { months += it }))

        compose.onNodeWithText("April 2026").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.awaitEquals(listOf(ym("2026-05"))) { months.toList() }

        compose.onNode(verticalList).performScrollToNode(hasText("€60.00 left"))
        compose.onNodeWithText("€60.00 left").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.awaitEquals(listOf(ym("2026-05"), ym("2026-04"))) { months.toList() }
    }

    @Test
    fun `month controls and changed-since-closing banner`() {
        var prev = 0
        val summary = MonthSummary(april, eur(100), false, emptyMap())
        show(
            ready(summary, emptyList(), closeStatus = CloseStatus.CHANGED_SINCE_CLOSING),
            OverviewActions(onPreviousMonth = { prev++ }),
        )
        compose.onNodeWithText("April 2026").assertIsDisplayed()
        compose.onNodeWithText("Changed since this month was closed. Close it again to update surplus.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous month").performClick()
        assertEquals(1, prev)
    }

    @Test
    fun `error state offers retry`() {
        var retried = false
        show(OverviewUiState.Error("boom"), OverviewActions(onRetry = { retried = true }))
        compose.onNodeWithText("Couldn’t load this month.").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(true, retried)
    }

    @Test
    fun `backup reminder opens Settings`() {
        var opened = false
        val summary = MonthSummary(april, null, false, emptyMap())
        show(ready(summary, emptyList(), backupReminder = BackupReminder(34)), OverviewActions(onOpenSettings = { opened = true }))
        compose.onNodeWithText("Your last backup was 34 days ago.").assertIsDisplayed()
        compose.onNodeWithText("Back up").performClick()
        assertEquals(true, opened)
    }

    @Test
    fun `the chart icon opens spending by month`() {
        var opened = false
        show(ready(MonthSummary(april, null, false, emptyMap()), emptyList()), OverviewActions(onOpenHistory = { opened = true }))
        compose.onNodeWithContentDescription("Spending by month").performClick()
        assertEquals(true, opened)
    }

    @Test
    fun `backup reminder when there is no backup at all`() {
        show(ready(MonthSummary(april, null, false, emptyMap()), emptyList(), backupReminder = BackupReminder(null)))
        compose.onNodeWithText("No backup yet", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a one-off boost is mentioned on its month, and a deleted category is marked`() {
        val summary = MonthSummary(april, eur(100), false, emptyMap())
        val deleted = CategoryRow(CategoryId("old"), "Old", true, CategorySummary(CategoryId("old"), null, Money.ZERO, eur(3)), isDeleted = true)
        show(ready(summary, listOf(deleted)).copy(oneOffTotal = eur(200)))

        compose.onNodeWithText("One-off boost this month: +€200.00, added to Unallocated surplus.").assertIsDisplayed()
        compose.onNode(verticalList).performScrollToNode(hasText("Old (deleted)"))
        compose.onNodeWithText("Old (deleted)").assertIsDisplayed()
    }
}
