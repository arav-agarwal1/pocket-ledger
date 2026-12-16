package dev.pocketledger.app.ui.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * A date field for `entry_date` and `customer_opening_balance_date`.
 *
 * Not in `ui/components/` deliberately — §17 reserves that package for the shared component set
 * (`LedgerHeader`, `AmountText`, `AvatarCircle`, `EmptyState`, `NudgeCard`, `SyncChip`), which is
 * phase 7's work. This is a form control two phase-3 screens happen to share, and phase 7 is free to
 * delete it.
 *
 * **The picker cannot select a future date.** §7.5 blocks future-dating and D8 allows backdating, so
 * the constraint belongs on the control rather than only in validation: an error message the
 * merchant can avoid triggering is better than one he has to read. Validation still runs, because a
 * date can also arrive from a stale form state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateField(
    label: String,
    date: LocalDate?,
    today: LocalDate,
    onDateChange: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPicker by remember { mutableStateOf(false) }
    val shown = date ?: today

    // A row rather than a centred button: P6 puts the label on the left and the date on the right,
    // which is also what stops the two reading as one sentence. They are two Text nodes and never a
    // concatenated string — Hindi word order differs, and `docs/CONVENTIONS.md` forbids composing a
    // sentence in Kotlin.
    TextButton(
        onClick = { showPicker = true },
        shape = RoundedCornerShape(14.dp),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = TextMuted)
            Text(
                text =
                    dev.pocketledger.app.ui.format
                        .dateText(shown, today),
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
            )
        }
    }

    if (showPicker) {
        val state =
            rememberDatePickerState(
                // Material3's picker works in UTC-based millis for what are calendar dates, so the
                // conversion is pinned to UTC at both ends. Using the device zone here is the classic
                // way to land a day early or late (§14: `entry_date` carries no timezone at all).
                initialSelectedDateMillis = shown.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                selectableDates =
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long): Boolean = !utcMillisToLocalDate(utcTimeMillis).isAfter(today)

                        override fun isSelectableYear(year: Int): Boolean = year <= today.year
                    },
            )
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onDateChange(utcMillisToLocalDate(it)) }
                    showPicker = false
                }) { Text(stringResource(R.string.common_done)) }
            },
            dismissButton = {
                TextButton(onClick = { showPicker = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        ) {
            DatePicker(state = state)
        }
    }
}

private fun utcMillisToLocalDate(millis: Long): LocalDate =
    java.time.Instant
        .ofEpochMilli(millis)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
