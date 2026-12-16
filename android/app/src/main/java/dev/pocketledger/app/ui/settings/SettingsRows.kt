package dev.pocketledger.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.data.sync.SyncStatus
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral200
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/*
 * The row vocabulary the two settings screens share.
 *
 * P15 was one screen; it is now two — the shop's settings on a tab, the merchant's own behind his
 * face in the header — and the rows are identical on both. They live here so the split cannot drift
 * into two slightly different lists.
 */

@Composable
internal fun SectionHeader(labelRes: Int) {
    Spacer(Modifier.height(24.dp))
    Text(
        text = stringResource(labelRes),
        style = MaterialTheme.typography.bodyMedium,
        color = TextMuted,
    )
    Spacer(Modifier.height(4.dp))
}

@Composable
internal fun SettingsGroup(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, Neutral200),
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column { content() }
    }
}

/**
 * One row. A null [onClick] means the row states something rather than leading anywhere — the
 * version, the sync status — and it is not dimmed, because it is not waiting on anything.
 */
@Composable
internal fun SettingsRow(
    label: String,
    value: String? = null,
    labelColor: Color = TextPrimary,
    valueColor: Color = TextMuted,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .heightIn(min = LedgerVisualTokens.MinTouchTarget)
                .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = labelColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        value?.let {
            Spacer(Modifier.width(12.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Weighted, so the value cannot take more than half the row. Unweighted it
                // measured first at whatever width its text wanted, and the label — which is what
                // the row *is* — took what was left: under `en-XA` `settings_data_backup` came out
                // as "Ðåţå åñð ɓåçķûþ one tw…" beside a sync label at full width.
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * §6's three states, in words.
 *
 * Not private: the settings row and `BackupScreen` say the same thing about the same fact, and two
 * copies of this `when` would be two places for a fourth state to be forgotten.
 */
internal fun SyncStatus.labelRes(): Int =
    when (this) {
        SyncStatus.SYNCED -> R.string.backup_synced
        SyncStatus.PENDING -> R.string.backup_pending
        SyncStatus.OFFLINE -> R.string.backup_offline
    }
