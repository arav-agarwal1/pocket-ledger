package dev.pocketledger.app.ui.settings

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.ExportFormat
import dev.pocketledger.app.data.sync.SyncStatus
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.components.ShareNotice
import dev.pocketledger.app.ui.share.PreviewTarget
import dev.pocketledger.app.ui.share.ShareUiState
import dev.pocketledger.app.ui.sync.SyncViewModel
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.SurfaceSettled
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * P15's `settings_data_backup`, opened out — `docs/SPEC.md` §8.3 and §6's three states.
 *
 * P14 puts the export here and not on the khata screen: *"on the main screen it reads as anxiety; in
 * settings it reads as confidence."* The same reasoning shapes the screen — the sync state comes
 * first as a statement of fact, `backup_how_stored_*` explains where the khata lives, and the export
 * is offered underneath as something the merchant may want rather than something he needs.
 */
@Composable
fun BackupScreen(
    onBack: () -> Unit,
    onPreview: (PreviewTarget) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BackupViewModel = hiltViewModel(),
    syncViewModel: SyncViewModel = hiltViewModel(),
) {
    val syncStatus by syncViewModel.status.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()

    // The PDF has something to look at, so it opens in the viewer as soon as it is drawn. Consumed
    // immediately, or coming back from the preview would open it again.
    LaunchedEffect(shareState.preview) {
        shareState.preview?.let {
            onPreview(it)
            viewModel.previewOpened()
        }
    }

    BackupContent(
        syncStatus = syncStatus,
        shareState = shareState,
        onExport = viewModel::exportKhata,
        onDismissNotice = viewModel::dismissShareNotice,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
private fun BackupContent(
    syncStatus: SyncStatus,
    shareState: ShareUiState,
    onExport: (ExportFormat) -> Unit,
    onDismissNotice: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = stringResource(R.string.backup_title), onBack = onBack)

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(16.dp))

            // §6's three chip states, said in words on the screen that is about them.
            Text(
                text = stringResource(syncStatus.labelRes()),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
            )

            Spacer(Modifier.height(20.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SurfaceSettled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.backup_how_stored_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary,
                    )
                    Spacer(Modifier.height(4.dp))
                    // S2 and S3, said plainly: we never sell it and we never show ads in it.
                    Text(
                        text = stringResource(R.string.backup_how_stored_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextBody,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.backup_export),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.backup_export_body),
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
            )
            Spacer(Modifier.height(12.dp))

            ShareNotice(outcome = shareState.outcome, onDismiss = onDismissNotice)

            // Shared with `ExportKhataScreen`, which is the same export reached from its own
            // settings row. Two doors, one set of formats.
            ExportFormatButtons(shareState = shareState, onExport = onExport)

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BackupPreview() {
    LedgerTheme {
        BackupContent(
            syncStatus = SyncStatus.SYNCED,
            shareState = ShareUiState(),
            onExport = {},
            onDismissNotice = {},
            onBack = {},
        )
    }
}
