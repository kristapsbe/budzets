package lv.kristapsbe.budzets.ui.expenses

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import lv.kristapsbe.budzets.R
import lv.kristapsbe.budzets.domain.model.CategoryId
import lv.kristapsbe.budzets.domain.model.ExpenseId
import lv.kristapsbe.budzets.ui.components.ErrorState
import lv.kristapsbe.budzets.ui.components.LoadingIndicator
import lv.kristapsbe.budzets.ui.components.MonthPager
import lv.kristapsbe.budzets.ui.components.MonthSelector
import lv.kristapsbe.budzets.ui.components.SwipeToDelete
import lv.kristapsbe.budzets.ui.components.categoryName
import lv.kristapsbe.budzets.ui.components.rememberMoneyFormatter
import lv.kristapsbe.budzets.util.MoneyFormatter
import lv.kristapsbe.budzets.util.dayName
import lv.kristapsbe.budzets.util.displayName
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/**
 * @param onBack shown as an up arrow when this is a drill-down rather than the Spending tab.
 * @param onAddSurplus pays off or adds to the selected category's surplus pocket; only in a
 *   drill-down (Q48).
 * @param onBoost raises the selected category's budget for this month with saved surplus; only in
 *   a drill-down (Q58).
 */
@Composable
fun TransactionsScreen(
    onAddExpense: (CategoryId?) -> Unit,
    onOpenExpense: (ExpenseId) -> Unit,
    onBack: (() -> Unit)? = null,
    onAddSurplus: ((CategoryId) -> Unit)? = null,
    onBoost: ((CategoryId) -> Unit)? = null,
    viewModel: TransactionsViewModel = viewModel(factory = TransactionsViewModel.Factory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val month by viewModel.selectedMonth.collectAsStateWithLifecycle()
    val deleteEvent by viewModel.deleteEvent.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    val deletedText = stringResource(R.string.expense_deleted)
    val undoText = stringResource(R.string.undo)
    val restoreFailedText = stringResource(R.string.restore_failed)
    LaunchedEffect(deleteEvent) {
        when (val event = deleteEvent) {
            is DeleteEvent.Deleted -> {
                // With an action the default duration is Indefinite; an undo offer should expire.
                val result = snackbar.showSnackbar(deletedText, actionLabel = undoText, duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete(event) else viewModel.eventHandled(event)
            }
            DeleteEvent.RestoreFailed -> {
                snackbar.showSnackbar(restoreFailedText)
                viewModel.eventHandled(event)
            }
            null -> Unit
        }
    }

    TransactionsContent(
        state = state,
        snackbarHostState = snackbar,
        onBack = onBack,
        month = month,
        pageState = viewModel::stateFor,
        actions = TransactionsActions(
            onPreviousMonth = viewModel::previousMonth,
            onNextMonth = viewModel::nextMonth,
            onCurrentMonth = viewModel::goToCurrentMonth,
            onSelectMonth = viewModel::selectMonth,
            onSelectCategory = viewModel::selectCategory,
            onQueryChange = viewModel::setQuery,
            onRetry = viewModel::retry,
            onAddExpense = onAddExpense,
            onOpenExpense = onOpenExpense,
            onDelete = viewModel::delete,
            onAddSurplus = onAddSurplus,
            onBoost = onBoost,
        ),
    )
}

data class TransactionsActions(
    val onPreviousMonth: () -> Unit = {},
    val onNextMonth: () -> Unit = {},
    val onCurrentMonth: () -> Unit = {},
    val onSelectMonth: (YearMonth) -> Unit = {},
    val onSelectCategory: (CategoryId?) -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onAddExpense: (CategoryId?) -> Unit = {},
    val onOpenExpense: (ExpenseId) -> Unit = {},
    val onDelete: (ExpenseId) -> Unit = {},
    /** Null outside a category drill-down, where the selected category's pocket isn't shown. */
    val onAddSurplus: ((CategoryId) -> Unit)? = null,
    /** Null outside a category drill-down, like [onAddSurplus]. */
    val onBoost: ((CategoryId) -> Unit)? = null,
)

/**
 * @param state the selected month, for what surrounds the pages.
 * @param month the selected month, known before its state is.
 * @param pageState each page's state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionsContent(
    state: TransactionsUiState,
    actions: TransactionsActions,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onBack: (() -> Unit)? = null,
    month: YearMonth = (state as? TransactionsUiState.Ready)?.month ?: YearMonth.now(),
    pageState: (YearMonth) -> StateFlow<TransactionsUiState> = { MutableStateFlow(state) },
) {
    val ready = state as? TransactionsUiState.Ready
    // The field's text is local so typing stays synchronous; the ViewModel only gets the filter.
    var searchOpen by rememberSaveable { mutableStateOf(ready?.query?.isNotEmpty() == true) }
    var query by rememberSaveable { mutableStateOf(ready?.query.orEmpty()) }
    // Focus only when the user opens the field, not each time it scrolls back into view.
    var focusSearch by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_transactions)) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                    }
                },
                actions = {
                    if (searchOpen) {
                        IconButton(onClick = { searchOpen = false; query = ""; actions.onQueryChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close_search))
                        }
                    } else {
                        IconButton(onClick = { searchOpen = true; focusSearch = true }) {
                            Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.search_notes))
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (ready != null && ready.hasCategories) {
                ExtendedFloatingActionButton(onClick = { actions.onAddExpense(ready.selectedCategory) }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.add_expense))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        MonthPager(month, actions.onSelectMonth, pageState, TransactionsUiState.Loading, Modifier.fillMaxSize()) { page ->
            when (page) {
                TransactionsUiState.Loading -> LoadingIndicator(Modifier.padding(padding))
                is TransactionsUiState.Error -> ErrorState(stringResource(R.string.error_loading), Modifier.padding(padding), onRetry = actions.onRetry)
                is TransactionsUiState.Ready -> ReadyList(
                    state = page,
                    actions = actions,
                    padding = padding,
                    search = if (searchOpen) query else null,
                    onSearchChange = { query = it; actions.onQueryChange(it) },
                    focusSearch = focusSearch,
                    onSearchFocused = { focusSearch = false },
                )
            }
        }
    }
}

/** @param search the search field's text, or null when the field is closed. */
@Composable
private fun ReadyList(
    state: TransactionsUiState.Ready,
    actions: TransactionsActions,
    padding: PaddingValues,
    search: String?,
    onSearchChange: (String) -> Unit,
    focusSearch: Boolean,
    onSearchFocused: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val money = rememberMoneyFormatter(state.currency)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = padding.calculateTopPadding() + 4.dp,
            // room for the FAB
            bottom = padding.calculateBottomPadding() + 88.dp,
        ),
    ) {
        item(key = "month") {
            MonthSelector(
                state.month,
                state.isCurrentMonth,
                actions.onPreviousMonth,
                actions.onNextMonth,
                actions.onCurrentMonth,
                Modifier.padding(horizontal = 16.dp),
            )
        }

        if (state.hasCategories) {
            item(key = "filters") {
                LazyRow(
                    modifier = Modifier.nestedScroll(KeepSwipes),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = state.selectedCategory == null,
                            onClick = { actions.onSelectCategory(null) },
                            label = { Text(stringResource(R.string.all_categories)) },
                        )
                    }
                    items(state.chips, key = { it.id.value }) { chip ->
                        FilterChip(
                            selected = chip.id == state.selectedCategory,
                            onClick = { actions.onSelectCategory(chip.id) },
                            label = { Text(chip.name) },
                        )
                    }
                }
            }
        }

        if (search != null) {
            item(key = "search") {
                val focus = remember { FocusRequester() }
                LaunchedEffect(focusSearch) {
                    if (focusSearch) {
                        focus.requestFocus()
                        onSearchFocused()
                    }
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = onSearchChange,
                    label = { Text(stringResource(R.string.search_notes)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(focus),
                )
            }
        }

        val pocket = state.pocket
        val category = state.selectedCategory
        val onAddSurplus = actions.onAddSurplus
        if (pocket != null && category != null && onAddSurplus != null && (!pocket.balance.isZero || pocket.canReceive)) {
            item(key = "pocket") {
                PocketLine(pocket, money, onClick = if (pocket.canReceive) { { onAddSurplus(category) } } else null)
            }
        }
        val onBoost = actions.onBoost
        if (pocket != null && category != null && onBoost != null && pocket.canBoost) {
            item(key = "boost") {
                BoostLine(onClick = { onBoost(category) })
            }
        }

        if (state.count > 0) {
            item(key = "total") {
                Text(
                    stringResource(R.string.spent_amount, money.format(state.total)) + " · " +
                        pluralStringResource(R.plurals.expense_count, state.count, state.count),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            item(key = "empty") {
                Text(
                    emptyText(state, locale),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        state.days.forEach { day ->
            // Content types let rows scrolled out of view be reused for rows of the same kind.
            item(key = "day-${day.date}", contentType = "day") {
                DayHeader(day, state.today, money, locale)
            }
            items(day.rows, key = { it.id.value }, contentType = { "expense" }) { row ->
                SwipeToDeleteRow(row, money, onOpen = { actions.onOpenExpense(row.id) }, onDelete = { actions.onDelete(row.id) })
            }
        }
    }
}

/** The category's saved surplus or debt, with Pay off or Add surplus when there is surplus to move in. */
@Composable
private fun PocketLine(pocket: CategoryPocket, money: MoneyFormatter, onClick: (() -> Unit)?) {
    val inDebt = pocket.balance.isNegative
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (inDebt) stringResource(R.string.category_pocket_debt, money.format(-pocket.balance))
            else stringResource(R.string.category_pocket_saved, money.format(pocket.balance)),
            style = MaterialTheme.typography.bodyMedium,
            // The words say "debt", so colour isn't the only signal.
            color = if (inDebt) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (onClick != null) {
            TextButton(onClick = onClick) { Text(stringResource(if (inDebt) R.string.pay_off else R.string.add_surplus)) }
        }
    }
}

/**
 * Raising this month's budget, apart from the pocket line: Add surplus sets money aside for later,
 * and only a boost changes what this month can spend (Q58). Its own row, so the two buttons don't
 * share one line at large font sizes.
 */
@Composable
private fun BoostLine(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.category_boost_month),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onClick) { Text(stringResource(R.string.boost)) }
    }
}

@Composable
private fun emptyText(state: TransactionsUiState.Ready, locale: Locale): String {
    val month = state.month.displayName(locale)
    return when {
        !state.hasCategories -> stringResource(R.string.empty_spending_no_categories)
        state.query.isNotBlank() -> stringResource(R.string.empty_search, state.query.trim())
        state.selectedCategoryName != null -> stringResource(R.string.empty_category_spending, state.selectedCategoryName!!, month)
        else -> stringResource(R.string.empty_month_spending, month)
    }
}

@Composable
private fun DayHeader(day: DayGroup, today: LocalDate, money: MoneyFormatter, locale: Locale) {
    val label = when (day.date) {
        today -> stringResource(R.string.today)
        today.minusDays(1) -> stringResource(R.string.yesterday)
        else -> day.date.dayName(locale, today.year)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
            .semantics(mergeDescendants = true) { heading() },
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(money.format(day.total), style = MaterialTheme.typography.titleSmall)
    }
}

/**
 * For the filter chips: what's left of a swipe at the end of the row stops here. It would otherwise
 * carry on into the month pager, so flicking through the chips could change month.
 */
private val KeepSwipes = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available
    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
}

/** Swipe toward the start to delete; TalkBack gets the same as a "Delete" custom action. */
@Composable
private fun SwipeToDeleteRow(row: ExpenseRow, money: MoneyFormatter, onOpen: () -> Unit, onDelete: () -> Unit) {
    val currentOnDelete by rememberUpdatedState(onDelete)
    val deleteLabel = stringResource(R.string.delete)

    SwipeToDelete(onDelete = onDelete) {
        ListItem(
            headlineContent = {
                Text(categoryName(row.categoryName, row.isArchivedCategory, row.isDeletedCategory))
            },
            supportingContent = row.note?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            trailingContent = { Text(money.format(row.amount), style = MaterialTheme.typography.bodyLarge) },
            modifier = Modifier
                .clickable(onClick = onOpen)
                .semantics { customActions = listOf(CustomAccessibilityAction(deleteLabel) { currentOnDelete(); true }) },
        )
    }
}
