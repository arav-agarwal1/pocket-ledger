package dev.pocketledger.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TierAverageBackground

/**
 * §7.5's `entry_clock_warning`, shown at most once per 24 hours.
 *
 * **A banner, not a dialog.** The merchant's phone clock being wrong does not make his khata
 * unusable and must not stop him using it (invariant 1); it makes his `entry_date`s land on the
 * wrong day, which is worth telling him once and never worth blocking him over. The once-per-24h
 * gate lives in `ClockWarning`, against `app_state.clock_warning_shown_at`.
 *
 * Only the server can raise this. The device cannot notice its own clock is wrong, so `clock_skew`
 * on the push response is the only signal there is (§7.5, and the field on
 * §3.4's response).
 */
@Composable
fun ClockWarningBanner(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(TierAverageBackground, RoundedCornerShape(CORNER_RADIUS_DP.dp))
                .padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.entry_clock_warning),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.common_close))
        }
    }
}

private const val CORNER_RADIUS_DP = 8

@Preview(showBackground = true)
@Composable
private fun ClockWarningBannerPreview() {
    LedgerTheme { ClockWarningBanner(onDismiss = {}) }
}
