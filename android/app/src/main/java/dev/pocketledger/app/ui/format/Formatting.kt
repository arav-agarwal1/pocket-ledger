package dev.pocketledger.app.ui.format

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.DateLabel
import dev.pocketledger.app.domain.dateLabel
import dev.pocketledger.app.ui.theme.TextDisabled
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss
import java.time.LocalDate
import java.time.ZoneId

/*
 * The bridge between `domain/`'s decisions and `strings.xml`'s words.
 *
 * `docs/SPEC.md` §14 and invariant 11 pull in opposite directions unless something sits between
 * them: the *choice* of wording is logic and belongs in a testable pure function, while the wording
 * itself may not exist in Kotlin at all. So `domain/` returns a [DateLabel] and this file turns it
 * into text — every branch through a `strings.xml` key, and not one literal.
 */

/**
 * §14's date rendering.
 *
 * [DateLabel.Absolute] goes through the platform's own formatter rather than a `d MMM` pattern
 * written here. That is invariant 11 again — a format pattern produces user-visible text and would
 * be a string in Kotlin — and it is also what makes the month name localise itself when `values-hi/`
 * lands at phase 7. `FORMAT_ABBREV_MONTH` is `22 Jul`; the year is added only when §14 asks for it.
 */
@Composable
fun dateText(label: DateLabel): String =
    when (label) {
        is DateLabel.Today -> stringResource(R.string.common_today)
        is DateLabel.Yesterday -> stringResource(R.string.common_yesterday)
        is DateLabel.DaysAgo ->
            pluralStringResource(R.plurals.date_days_ago, label.days, label.days)
        is DateLabel.WeeksAgo ->
            pluralStringResource(R.plurals.date_weeks_ago, label.weeks, label.weeks)
        is DateLabel.Absolute -> {
            val context = LocalContext.current
            val millis =
                label.date
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            val yearFlag = if (label.includeYear) DateUtils.FORMAT_SHOW_YEAR else DateUtils.FORMAT_NO_YEAR
            DateUtils.formatDateTime(
                context,
                millis,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or yearFlag,
            )
        }
    }

@Composable
fun dateText(
    date: LocalDate,
    today: LocalDate,
): String = dateText(dateLabel(date, today))

/**
 * P6: *"Green receivable, red payable, everywhere. The merchant should never read a label to know
 * the direction."*
 *
 * A settled balance is neither, and takes the muted colour §7.2's *"dimmed, sorted last"* asks for.
 * P5 is why amber never appears here — it is an action colour and never a data colour.
 */
fun balanceColor(balancePaise: Long): Color =
    when {
        balancePaise > 0 -> ValueIncome
        balancePaise < 0 -> ValueLoss
        else -> TextDisabled
    }
