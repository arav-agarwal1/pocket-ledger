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
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.platform.share.ShareOutcome
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TierAverageBackground

/**
 * What §8.2 asks a screen to say after a share, and nothing more.
 *
 * > If WhatsApp is absent, fall back to the system chooser and show `statement_no_whatsapp`.
 *
 * A banner rather than a dialog, matching [ClockWarningBanner]: the share already happened, the
 * chooser is already open or has already closed, and there is nothing for the merchant to decide.
 * A successful share says nothing at all — he watched it happen.
 */
@Composable
fun ShareNotice(
    outcome: ShareOutcome?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val message =
        when (outcome) {
            ShareOutcome.SHARED_WITHOUT_WHATSAPP -> R.string.statement_no_whatsapp
            // A handset with nothing that can receive a PDF at all. `error_generic` is the honest
            // answer: there is no shipped string for "this phone cannot share anything", and this
            // one at least does not name a cause that is not the cause.
            ShareOutcome.NOTHING_HANDLES_IT -> R.string.error_generic
            ShareOutcome.SHARED, null -> return
        }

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
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
    }
}

private const val CORNER_RADIUS_DP = 8
