package lv.kristapsbe.budzets.ui.history

import androidx.compose.foundation.ScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import lv.kristapsbe.budzets.R
import lv.kristapsbe.budzets.domain.forecast.SurplusProjection
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.domain.surplus.MonthSurplus
import lv.kristapsbe.budzets.ui.surplus.signed
import lv.kristapsbe.budzets.ui.theme.chartColors
import lv.kristapsbe.budzets.util.MoneyFormatter
import java.time.YearMonth
import java.util.Locale

private val SurplusPlotHeight = 180.dp
/** A month not closed yet, one-off part included (Q62): a light fill inside an outline of the full colour. */
private const val NOT_CLOSED_ALPHA = 0.35f
/** Between a month's own part and its one-off part, as between the spending chart's segments. */
private val PartGap = 2.dp

/**
 * The surplus chart's scale: around zero, reaching every month's result and running total, forecast
 * ones and their ranges included. A bar never goes past its result (Q64), however it is split.
 */
internal fun surplusScale(months: List<MonthSurplus>, unitMinor: Long, forecast: ChartForecast? = null): ChartScale {
    val values = months.flatMap { listOfNotNull(it.result?.minor, it.runningTotal.minor) } +
        forecast?.surplus.orEmpty().flatMap {
            listOfNotNull(it.result?.low?.minor, it.result?.high?.minor, it.result?.expected?.minor, it.runningTotal.minor)
        } +
        listOfNotNull(forecast?.monthEnd?.result?.low?.minor, forecast?.monthEnd?.result?.high?.minor, forecast?.monthEnd?.runningTotal?.minor)
    return ChartScale.around(minOf(0L, values.minOrNull() ?: 0L), maxOf(0L, values.maxOrNull() ?: 0L), unitMinor)
}

/**
 * How a month's bar for [result] is split (Q64), in minor units: [own], from zero, is what the month
 * itself gave or took (its closing and its boosts) after its one-off boosts covered what they could,
 * and [oneOff] is what is left of the one-offs, on top of it. The two always add up to the result,
 * so the running total moves by exactly the bar. One-offs first cover anything the month took, so a
 * month that took more than its one-offs gave is all [own], below zero, and [oneOff] is zero.
 */
internal data class SurplusBarParts(val own: Long, val oneOff: Long)

internal fun surplusBarParts(result: Long, oneOffs: Long): SurplusBarParts {
    if (result <= 0 || oneOffs <= 0) return SurplusBarParts(own = result, oneOff = 0)
    val oneOff = minOf(oneOffs, result)
    return SurplusBarParts(own = result - oneOff, oneOff = oneOff)
}

/** Whether a month's bar for [result] has a one-off part to draw (Q64). */
internal fun hasOneOffPart(result: Money?, oneOffs: Money): Boolean =
    result != null && surplusBarParts(result.minor, oneOffs.minor).oneOff > 0

/**
 * A month's bar in two parts (Q60, Q64): [own], what the month itself gave or took, and [oneOff],
 * what is left of its one-off boosts. [ownPositive] says which way [own] goes.
 */
private class SurplusBar(val own: Path?, val ownPositive: Boolean, val oneOff: Path?)

/**
 * Month [index]'s bar from zero to [result], split by [surplusBarParts]: the one-off part above
 * the own part, after a gap, or from zero when the own part is nothing. Only the end away from zero
 * is rounded. Null when there is nothing to draw.
 */
private fun PlotGeometry.surplusBar(index: Int, result: Long, oneOffs: Long): SurplusBar? {
    val parts = surplusBarParts(result, oneOffs)
    return when {
        parts.oneOff == 0L -> if (result == 0L) null else SurplusBar(barFromZero(index, result), result > 0, null)
        parts.own == 0L -> SurplusBar(null, ownPositive = true, oneOff = barFromZero(index, parts.oneOff))
        else -> {
            val zero = y(0)
            val half = PartGap.toPx() / 2
            // Each part keeps at least a hairline, however small.
            val split = minOf(y(parts.own), zero - hairline - half)
            val top = minOf(y(result), split - half - hairline)
            SurplusBar(barPath(index, split + half, zero), ownPositive = true, oneOff = barPath(index, top, split - half, roundTop = true))
        }
    }
}

/**
 * Each month's result for the saved surplus as a bar above zero (added) or below it (taken),
 * lighter while the month isn't closed, and the running total as a line (Q39–Q42). The month under
 * way is shown as closing it now would leave it (Q45). The months line up with the spending
 * chart's: same slots, same [scroll].
 *
 * With a forecast, a tick on the month under way marks where it will likely end (Q55), the coming
 * months are hatched with a whisker for their likely range, and the total runs on from the tick as
 * a dotted line. Without one, the coming months up to the last one-off boost follow (Q61), and the
 * total runs on through them.
 *
 * A month's one-off boosts are a segment of their own in [ChartColors.oneOff] (Q60), once they have
 * covered anything the month took (Q64): every bar runs from zero to its month's result. Like the
 * rest of the bar the segment is solid once the month is closed and light with an outline until
 * then (Q62), forecast months included, where it isn't hatched: the amount is known.
 */
@Composable
internal fun SurplusChart(
    state: SpendingHistoryUiState.Ready,
    scale: ChartScale,
    tickLabels: List<String>,
    axisWidth: Dp,
    scroll: ScrollState,
    money: MoneyFormatter,
    locale: Locale,
    onSelectMonth: (YearMonth) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = chartColors
    val lineColor = MaterialTheme.colorScheme.onSurface
    val ringColor = MaterialTheme.colorScheme.surface
    val forecast = state.forecast
    val descriptions = state.surplus.map { surplusDescription(it, state, money, locale) } +
        forecast?.surplus.orEmpty().map { projectionDescription(it, state.currentMonth, money, locale) } +
        state.later.map { laterDescription(it, state.currentMonth, money, locale) }
    MonthChartFrame(
        months = state.chartMonths,
        selectedMonth = state.selectedMonth,
        scale = scale,
        tickLabels = tickLabels,
        axisWidth = axisWidth,
        scroll = scroll,
        plotHeight = SurplusPlotHeight,
        descriptions = descriptions,
        onSelectMonth = onSelectMonth,
        locale = locale,
        modifier = modifier,
    ) { g ->
        // The real months, then the later ones (Q61); with a forecast there are no later ones.
        val shown = state.surplus + state.later
        class Bar(val parts: SurplusBar, val closed: Boolean)
        val bars = shown.mapIndexedNotNull { i, month ->
            val result = month.result ?: return@mapIndexedNotNull null
            g.surplusBar(i, result.minor, month.oneOffs.minor)?.let { Bar(it, month.isClosed) }
        }
        val points = shown.mapIndexed { i, month -> Offset(g.center(i), g.y(month.runningTotal.minor)) }
        val line = polyline(points)
        val outline = Stroke(width = g.hairline)
        val lineStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

        // The forecast: hatched bars after the real months, the tick on the month under way, and a
        // dotted total from the tick on.
        class Projected(val parts: SurplusBar, val x: Float, val low: Float, val high: Float)
        val offset = state.surplus.size
        val projected = forecast?.surplus.orEmpty().mapIndexedNotNull { j, month ->
            val result = month.result ?: return@mapIndexedNotNull null
            val i = offset + j
            val parts = g.surplusBar(i, result.expected.minor, month.oneOffs.minor) ?: return@mapIndexedNotNull null
            Projected(parts, g.center(i), g.y(result.low.minor), g.y(result.high.minor))
        }
        val currentIndex = state.surplus.indexOfFirst { it.month == state.currentMonth }
        val monthEnd = forecast?.monthEnd?.takeIf { currentIndex >= 0 }
        val dottedStart = when {
            monthEnd != null -> Offset(g.center(currentIndex), g.y(monthEnd.runningTotal.minor))
            currentIndex >= 0 -> points.getOrNull(currentIndex)
            else -> null
        }
        val dottedPoints = forecast?.surplus.orEmpty().mapIndexed { j, month -> Offset(g.center(offset + j), g.y(month.runningTotal.minor)) }
        val dotted = polyline(listOfNotNull(dottedStart) + dottedPoints)
        val dottedStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, pathEffect = forecastDots())
        val tickHalf = g.bar / 2 + 4.dp.toPx()
        val tick = 3.dp.toPx()

        // Solid once the month is closed; until then a light fill inside an outline (Q62).
        fun DrawScope.drawPart(path: Path, color: Color, closed: Boolean) {
            if (closed) {
                drawPath(path, color)
            } else {
                drawPath(path, color, alpha = NOT_CLOSED_ALPHA)
                drawPath(path, color, style = outline)
            }
        }

        onDrawBehind {
            bars.forEach { bar ->
                bar.parts.own?.let { drawPart(it, if (bar.parts.ownPositive) colors.positive else colors.negative, bar.closed) }
                bar.parts.oneOff?.let { drawPart(it, colors.oneOff, bar.closed) }
            }
            projected.forEach { bar ->
                bar.parts.own?.let { drawHatched(it, if (bar.parts.ownPositive) colors.positive else colors.negative) }
                // Known, not forecast, so not hatched; but the month isn't closed.
                bar.parts.oneOff?.let { drawPart(it, colors.oneOff, closed = false) }
                drawWhisker(bar.x, bar.low, bar.high, lineColor)
            }
            monthEnd?.let { end ->
                val x = g.center(currentIndex)
                val y = g.y(end.result.expected.minor)
                drawWhisker(x, g.y(end.result.low.minor), g.y(end.result.high.minor), lineColor)
                // In a ring of the surface, like the dots.
                drawLine(ringColor, Offset(x - tickHalf, y), Offset(x + tickHalf, y), strokeWidth = tick + 4.dp.toPx(), cap = StrokeCap.Round)
                drawLine(lineColor, Offset(x - tickHalf, y), Offset(x + tickHalf, y), strokeWidth = tick, cap = StrokeCap.Round)
            }
            if (dottedPoints.isNotEmpty()) drawPath(dotted, lineColor, style = dottedStroke)
            if (points.size > 1) drawPath(line, lineColor, style = lineStroke)
            points.forEach { drawRingedDot(it, lineColor, ringColor) }
            (listOfNotNull(dottedStart.takeIf { monthEnd != null }) + dottedPoints).forEach { drawRingedDot(it, lineColor, ringColor, hollow = true) }
        }
    }
}

/** The month's result in words: added, taken, would add or take, or nothing. */
@Composable
internal fun surplusSentence(month: MonthSurplus, money: MoneyFormatter): String {
    val result = month.result
    return when {
        result == null -> stringResource(R.string.history_surplus_nothing)
        !month.isClosed && result.isNegative -> stringResource(R.string.history_surplus_would_take, money.format(-result))
        !month.isClosed -> stringResource(R.string.history_surplus_would_add, money.format(result))
        result.isZero -> stringResource(R.string.history_surplus_zero)
        result.isNegative -> stringResource(R.string.history_surplus_taken, money.format(-result))
        else -> stringResource(R.string.history_surplus_added, money.format(result))
    }
}

/**
 * "September 2026: took €125.00 from the surplus. Surplus after this month: €310.00". The month
 * under way adds where it will likely end, when there is a forecast.
 */
@Composable
internal fun surplusDescription(month: MonthSurplus, state: SpendingHistoryUiState.Ready, money: MoneyFormatter, locale: Locale): String {
    val title = monthTitle(month.month, state.currentMonth, locale)
    val sentence = surplusSentence(month, money)
    val after = stringResource(R.string.history_surplus_after, money.format(month.runningTotal))
    val end = state.forecast?.monthEnd?.takeIf { month.month == state.currentMonth }?.let { ". " + monthEndSentence(it.result.expected, money) }
    return "$title: $sentence. $after" + end.orEmpty()
}

/** "At the month's end it would likely add €120.00", or take. */
@Composable
internal fun monthEndSentence(result: Money, money: MoneyFormatter): String =
    if (result.isNegative) stringResource(R.string.forecast_month_end_take, money.format(-result))
    else stringResource(R.string.forecast_month_end_add, money.format(result))

/** A forecast month's likely result in words, or the no-budget sentence. */
@Composable
internal fun projectionSentence(month: SurplusProjection, money: MoneyFormatter): String {
    val result = month.result?.expected
    return when {
        result == null -> stringResource(R.string.history_surplus_nothing)
        result.isNegative -> stringResource(R.string.forecast_surplus_would_take, money.format(-result))
        else -> stringResource(R.string.forecast_surplus_would_add, money.format(result))
    }
}

/**
 * A later month without a forecast (Q61) in words: "One-off boosts: +€200.00", and "Boosts from the
 * surplus: −€50.00" when it has some; "Nothing added or taken" with neither.
 */
@Composable
internal fun laterParts(month: MonthSurplus, money: MoneyFormatter): List<String> {
    val parts = listOfNotNull(
        if (!month.oneOffs.isZero) stringResource(R.string.history_surplus_part_one_offs, signed(month.oneOffs, money)) else null,
        if (!month.boosts.isZero) stringResource(R.string.history_surplus_part_boosts, signed(month.boosts, money)) else null,
    )
    return parts.ifEmpty { listOf(stringResource(R.string.history_surplus_zero)) }
}

/** "February 2027 (planned): Hasn't started yet. One-off boosts: +€200.00. Surplus after this month: €900.00" */
@Composable
internal fun laterDescription(month: MonthSurplus, currentMonth: YearMonth, money: MoneyFormatter, locale: Locale): String =
    (listOf(stringResource(R.string.burn_down_not_started)) + laterParts(month, money) + stringResource(R.string.history_surplus_after, money.format(month.runningTotal)))
        .joinToString(". ", prefix = monthTitle(month.month, currentMonth, locale, planned = true) + ": ")

/** "December 2026 (forecast): Would likely add €50.00 to the surplus. Likely surplus after this month: €400.00" */
@Composable
internal fun projectionDescription(month: SurplusProjection, currentMonth: YearMonth, money: MoneyFormatter, locale: Locale): String =
    monthTitle(month.month, currentMonth, locale) + ": " + projectionSentence(month, money) + ". " +
        stringResource(R.string.forecast_surplus_after, money.format(month.runningTotal))

/** Minor units in one whole unit of a currency with [fractionDigits] (100 for EUR). */
internal fun unitMinor(fractionDigits: Int): Long = (1..fractionDigits).fold(1L) { acc, _ -> acc * 10 }
