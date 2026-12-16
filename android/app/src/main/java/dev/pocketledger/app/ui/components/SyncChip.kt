package dev.pocketledger.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.data.sync.SyncStatus
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.Neutral100
import dev.pocketledger.app.ui.theme.StatusSuccess
import dev.pocketledger.app.ui.theme.TextSecondary

/**
 * §6: *"Never surface a sync failure as a blocking dialog; the header chip is the only indicator."*
 *
 * This is that chip, and the whole of what the merchant is ever told about sync. Three states,
 * three shipped strings, no fourth case: `backup_synced` / `backup_pending` / `backup_offline`.
 *
 * **Deliberately quiet.** P5 keeps amber for actions, so nothing here competes with the one CTA on
 * the screen (P4) — and a merchant whose entries are all saved should not have his eye pulled by a
 * label telling him so. `backup_offline` is not an error either: `error_no_internet` promises his
 * entries are safe on the phone, and this says the same in three words.
 *
 * Phase 7 restyles it against the spec screens; the states and the strings are already final.
 */
@Composable
fun SyncChip(
    status: SyncStatus,
    modifier: Modifier = Modifier,
) {
    val label =
        when (status) {
            SyncStatus.SYNCED -> R.string.backup_synced
            SyncStatus.PENDING -> R.string.backup_pending
            SyncStatus.OFFLINE -> R.string.backup_offline
        }
    val colour = if (status == SyncStatus.SYNCED) StatusSuccess else TextSecondary
    val description = stringResource(R.string.cd_sync_status)

    Text(
        text = stringResource(label),
        style = MaterialTheme.typography.labelMedium,
        color = colour,
        // The chip shares the header row with the shop's name and is the quieter of the two, so
        // when the row runs short this is what gives way. One line, ellipsized rather than clipped
        // or wrapped: a status chip that grew to two lines would change the height of a header P7
        // requires to be fixed.
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            modifier
                .semantics { contentDescription = description }
                .background(Neutral100, RoundedCornerShape(CORNER_RADIUS_DP.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

private const val CORNER_RADIUS_DP = 12

@Preview(showBackground = true)
@Composable
private fun SyncChipSyncedPreview() {
    LedgerTheme { SyncChip(SyncStatus.SYNCED) }
}

@Preview(showBackground = true)
@Composable
private fun SyncChipPendingPreview() {
    LedgerTheme { SyncChip(SyncStatus.PENDING) }
}

@Preview(showBackground = true)
@Composable
private fun SyncChipOfflinePreview() {
    LedgerTheme { SyncChip(SyncStatus.OFFLINE, Modifier.padding(4.dp)) }
}
