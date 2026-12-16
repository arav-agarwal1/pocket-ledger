package dev.pocketledger.app.ui.summary

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.ui.components.AmountSize
import dev.pocketledger.app.ui.components.AmountText
import dev.pocketledger.app.ui.components.AmountTone
import dev.pocketledger.app.ui.components.EmptyState
import dev.pocketledger.app.ui.components.LedgerHeader
import dev.pocketledger.app.ui.components.SecondaryCta
import dev.pocketledger.app.ui.components.ShareNotice
import dev.pocketledger.app.ui.share.PreviewTarget
import dev.pocketledger.app.ui.share.ShareUiState
import dev.pocketledger.app.ui.theme.Amber200
import dev.pocketledger.app.ui.theme.Amber800
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral300
import dev.pocketledger.app.ui.theme.SurfacePayable
import dev.pocketledger.app.ui.theme.SurfaceReceivable
import dev.pocketledger.app.ui.theme.SurfaceSettled
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * P10 — the hisaab tab, and *"the retention screen"*.
 *
 * `docs/SPEC.md` §7.4's four figures over the period the merchant picks: given, received, outstanding
 * change, and average repayment days. All on `entry_date`, never `created_at` — D7 separates when
 * the money moved from when it was recorded, and a merchant catching up on Sunday for the whole week
 * must see those entries land on the days they happened.
 *
 * §7.3's rule holds here as it does on the customer screen: fewer than two settled cycles hides the
 * average entirely rather than showing a misleading zero. `null` is the whole mechanism.
 */
@Composable
fun SummaryScreen(
    onPreview: (PreviewTarget) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SummaryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()

    LaunchedEffect(shareState.preview) {
        shareState.preview?.let {
            onPreview(it)
            viewModel.previewOpened()
        }
    }

    SummaryContent(
        state = state,
        shareState = shareState,
        onPeriodChange = viewModel::onPeriodChange,
        onSend = viewModel::sendSummary,
        onDismissNotice = viewModel::dismissShareNotice,
        modifier = modifier,
    )
}

@Composable
internal fun SummaryContent(
    state: SummaryState,
    shareState: ShareUiState,
    onPeriodChange: (SummaryPeriod) -> Unit,
    onSend: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        LedgerHeader(title = stringResource(R.string.summary_title))

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(16.dp))
            // Scrolls rather than wraps. Under `en-XA` the three labels are ~40% wider than their
            // English selves and "This month" wrapped to five lines inside its own chip; Hindi runs
            // 15-25% longer than English, so a row that only fits at English width does not fit.
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // §7.4's order: today, this week, this month. The spec mockup shows the reverse and
                // the spec is the execution contract.
                SummaryPeriod.entries.forEach { period ->
                    PeriodChip(
                        labelRes = period.labelRes(),
                        selected = state.period == period,
                        onClick = { onPeriodChange(period) },
                    )
                }
            }
            Spacer(Modifier.height(20.dp))

            if (state.summary.isEmpty) {
                Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                    EmptyState(
                        title = stringResource(R.string.summary_empty_title),
                        body = stringResource(R.string.summary_empty_body),
                    )
                }
                return@Column
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // P6's rule, applied exactly as every entry row applies it: these two cards total
                // the same transactions the ledger lists, so they take the same colours — money out
                // of the shop red, money in green — and a merchant reads the direction off the
                // colour without reading the label.
                StatCard(
                    labelRes = R.string.summary_given,
                    paise = state.summary.givenPaise,
                    tone = AmountTone.ofEntry(given = true),
                    modifier = Modifier.weight(1f),
                )
                StatCard(
                    labelRes = R.string.summary_received,
                    paise = state.summary.receivedPaise,
                    tone = AmountTone.ofEntry(given = false),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
            StatCard(
                labelRes = R.string.summary_outstanding,
                paise = state.summary.outstandingChangePaise,
                // Signed in the data, magnitude on screen: the direction is the colour (P6), and a
                // sign would be a second, weaker encoding of the same thing.
                tone =
                    if (state.summary.outstandingChangePaise >= 0) {
                        AmountTone.RECEIVABLE
                    } else {
                        AmountTone.PAYABLE
                    },
                background = SurfaceSettled,
            )

            state.summary.averageRepaymentDays?.let { days ->
                Spacer(Modifier.height(12.dp))
                DaysCard(days = days)
            }

            Spacer(Modifier.height(20.dp))
            ShareNotice(outcome = shareState.outcome, onDismiss = onDismissNotice)
            SecondaryCta(
                text =
                    stringResource(
                        // §8.1's PDF is drawn on the device and takes a moment on a long ledger.
                        if (shareState.preparing) R.string.statement_preparing else R.string.summary_send,
                    ),
                onClick = onSend,
                enabled = !shareState.preparing,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun PeriodChip(
    labelRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        // Amber marks the chip the merchant can tap into — an action, not a figure (P5).
        color = if (selected) Amber200 else MaterialTheme.colorScheme.background,
        border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, Neutral300),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Amber800 else TextBody,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/** One of §7.4's figures. The label is small and muted; the amount is the thing being read. */
@Composable
private fun StatCard(
    labelRes: Int,
    paise: Long,
    tone: AmountTone,
    modifier: Modifier = Modifier,
    background: Color = tone.surface,
) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = background,
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium, color = TextMuted)
            Spacer(Modifier.height(4.dp))
            AmountText(paise = paise, tone = tone, size = AmountSize.LARGE)
        }
    }
}

@Composable
private fun DaysCard(days: Int) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = SurfaceSettled,
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.summary_avg_days), style = MaterialTheme.typography.bodyMedium, color = TextMuted)
            Spacer(Modifier.height(4.dp))
            Text(
                text = pluralStringResource(R.plurals.plural_days, days, days),
                style = MaterialTheme.typography.headlineSmall.copy(fontFamily = dev.pocketledger.app.ui.theme.BodyFamily),
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
        }
    }
}

private fun SummaryPeriod.labelRes(): Int =
    when (this) {
        SummaryPeriod.TODAY -> R.string.summary_today
        SummaryPeriod.WEEK -> R.string.summary_week
        SummaryPeriod.MONTH -> R.string.summary_month
    }

@Preview(showBackground = true)
@Composable
private fun SummaryEmptyPreview() {
    LedgerTheme {
        SummaryContent(
            state = SummaryState(loading = false),
            shareState = ShareUiState(),
            onPeriodChange = {},
            onSend = {},
            onDismissNotice = {},
        )
    }
}
