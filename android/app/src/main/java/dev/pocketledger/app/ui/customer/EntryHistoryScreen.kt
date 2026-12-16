package dev.pocketledger.app.ui.customer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.ui.components.AmountText
import dev.pocketledger.app.ui.components.AmountTone
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.format.dateText
import dev.pocketledger.app.ui.theme.SurfaceSettled
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/** Old values are displayed as records, not summed; only the current active row affects balance. */
@Composable
fun EntryHistoryScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EntryHistoryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    EntryHistoryContent(state, onBack, modifier)
}

@Composable
internal fun EntryHistoryContent(
    state: EntryHistoryState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = stringResource(R.string.entry_history_title), onBack = onBack)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loading -> Unit
                state.entries.size < 2 -> Unit
                else ->
                    LazyColumn {
                        itemsIndexed(state.entries, key = { _, entry -> entry.id }) { index, entry ->
                            EntryHistoryRow(
                                entry = entry,
                                today = state.today,
                                current = index == 0,
                            )
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                    }
            }
        }
    }
}

@Composable
private fun EntryHistoryRow(
    entry: EntryEntity,
    today: java.time.LocalDate,
    current: Boolean,
) {
    val given = entry.direction == Direction.GIVEN
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Surface(shape = RoundedCornerShape(6.dp), color = SurfaceSettled) {
            Text(
                text =
                    stringResource(
                        if (current) {
                            R.string.entry_history_current
                        } else {
                            R.string.entry_history_previous
                        },
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.size(8.dp))
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(if (given) R.string.entry_gave else R.string.entry_got),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                )
                Text(
                    text = dateText(entry.entryDate, today),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
                entry.note?.takeIf { it.isNotBlank() }?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            AmountText(
                paise = entry.amountPaise,
                tone = AmountTone.ofEntry(given),
            )
        }
    }
}
