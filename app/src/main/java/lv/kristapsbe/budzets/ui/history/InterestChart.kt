package lv.kristapsbe.budzets.ui.history

import androidx.compose.foundation.ScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import lv.kristapsbe.budzets.R
import lv.kristapsbe.budzets.domain.surplus.InterestMonth
import lv.kristapsbe.budzets.ui.components.interestAmountText
import lv.kristapsbe.budzets.ui.theme.chartColors
import lv.kristapsbe.budzets.util.MoneyFormatter
import java.time.YearMonth
import java.util.Locale

private val InterestPlotHeight = 140.dp

/** The interest chart's scale: from zero up to the highest overall total, which is never below the past year's. */
internal fun interestScale(months: List<InterestMonth>, unitMinor: Long): ChartScale =
    ChartScale.of(months.maxOfOrNull { it.overall.minor } ?: 0L, unitMinor)

/**
 * Interest on debt month by month (Q70), as two lines: what the past 12 months charged, in
 * [ChartColors.negative] (it is taken from the surplus), and everything charged so far, in the
 * text colour like the surplus total. A month not closed yet counts what closing it now would charge,
 * and its dots are hollow. The lines stop at the month under way; the months after it are laid out
 * empty, so the months line up with the charts above and scroll with them.
 *
 * Until interest is a year old the two lines are the same; the past year's is drawn on top, and the
 * words under the chart say so.
 */
@Composable
internal fun InterestChart(
    state: SpendingHistoryUiState.Ready,
    interest: List<InterestMonth>,
    scale: ChartScale,
    tickLabels: List<String>,
    axisWidth: Dp,
    scroll: ScrollState,
    money: MoneyFormatter,
    locale: Locale,
    onSelectMonth: (YearMonth) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pastYearColor = chartColors.negative
    val overallColor = MaterialTheme.colorScheme.onSurface
    val ringColor = MaterialTheme.colorScheme.surface
    val descriptions = interest.map { interestDescription(it, state.currentMonth, money, locale) } +
        state.aheadMonths.map { month ->
            monthTitle(month, state.currentMonth, locale, planned = state.forecast == null) + ": " + stringResource(R.string.burn_down_not_started)
        }
    MonthChartFrame(
        months = state.chartMonths,
        selectedMonth = state.selectedMonth,
        scale = scale,
        tickLabels = tickLabels,
        axisWidth = axisWidth,
        scroll = scroll,
        plotHeight = InterestPlotHeight,
        descriptions = descriptions,
        onSelectMonth = onSelectMonth,
        locale = locale,
        modifier = modifier,
    ) { g ->
        val pastYear = interest.mapIndexed { i, month -> Offset(g.center(i), g.y(month.pastYear.minor)) }
        val overall = interest.mapIndexed { i, month -> Offset(g.center(i), g.y(month.overall.minor)) }
        val pastYearLine = polyline(pastYear)
        val overallLine = polyline(overall)
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        onDrawBehind {
            if (interest.size > 1) {
                drawPath(overallLine, overallColor, style = stroke)
                drawPath(pastYearLine, pastYearColor, style = stroke)
            }
            interest.forEachIndexed { i, month -> drawRingedDot(overall[i], overallColor, ringColor, hollow = !month.isClosed) }
            interest.forEachIndexed { i, month -> drawRingedDot(pastYear[i], pastYearColor, ringColor, hollow = !month.isClosed) }
        }
    }
}

/** The month's interest in words: charged, or what closing now would charge; "No interest" with none. */
@Composable
internal fun interestSentence(month: InterestMonth, money: MoneyFormatter): String = when {
    !month.amount.isPositive -> stringResource(R.string.interest_month_none)
    month.isClosed -> stringResource(R.string.interest_month_charged, interestAmountText(month.amount, month.rate, money))
    else -> stringResource(R.string.interest_month_would_charge, interestAmountText(month.amount, month.rate, money))
}

/** "Past 12 months: €8.40 · Overall: €21.10" */
@Composable
internal fun interestTotals(month: InterestMonth, money: MoneyFormatter): String =
    stringResource(R.string.interest_totals, money.format(month.pastYear), money.format(month.overall))

/** "November 2026: Interest charged: €1.25 (12% a year). Past 12 months: €8.40 · Overall: €21.10" */
@Composable
internal fun interestDescription(month: InterestMonth, currentMonth: YearMonth, money: MoneyFormatter, locale: Locale): String =
    monthTitle(month.month, currentMonth, locale) + ": " + interestSentence(month, money) + ". " + interestTotals(month, money)
