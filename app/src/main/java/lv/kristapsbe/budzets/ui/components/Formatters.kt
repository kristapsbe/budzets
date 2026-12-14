package lv.kristapsbe.budzets.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import lv.kristapsbe.budzets.R
import lv.kristapsbe.budzets.domain.model.CurrencySpec
import lv.kristapsbe.budzets.domain.model.InterestRate
import lv.kristapsbe.budzets.domain.model.Money
import lv.kristapsbe.budzets.util.MoneyFormatter
import java.text.NumberFormat
import java.util.Locale

/** A formatter for [currency] in the app's language, made again only when either changes. */
@Composable
fun rememberMoneyFormatter(currency: CurrencySpec): MoneyFormatter {
    val locale = LocalConfiguration.current.locales[0]
    return remember(currency, locale) { MoneyFormatter(currency, locale) }
}

/** [rate]'s percentage in [locale]'s digits, without grouping or trailing zeros: "12,5" in Latvian. */
fun interestPercent(rate: InterestRate, locale: Locale): String =
    NumberFormat.getNumberInstance(locale).apply {
        isGroupingUsed = false
        minimumFractionDigits = 0
        maximumFractionDigits = 2
    }.format(rate.percent)

/** "12.5% a year" (Q67), or "Off" when no interest is charged. */
@Composable
fun interestRateText(rate: InterestRate): String {
    if (rate.isOff) return stringResource(R.string.interest_rate_off)
    val locale = LocalConfiguration.current.locales[0]
    return stringResource(R.string.interest_rate_value, interestPercent(rate, locale))
}

/** "€1.25 (12% a year)": an amount of interest and the rate it was or would be charged at, when known. */
@Composable
fun interestAmountText(amount: Money, rate: InterestRate?, money: MoneyFormatter): String =
    rate?.let { stringResource(R.string.amount_with_rate, money.format(amount), interestRateText(it)) } ?: money.format(amount)
