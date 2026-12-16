package dev.pocketledger.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.ExportFormat
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.components.SecondaryCta
import dev.pocketledger.app.ui.components.ShareNotice
import dev.pocketledger.app.ui.share.PreviewTarget
import dev.pocketledger.app.ui.share.ShareUiState
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.TextMuted

/**
 * §8.3's export on its own screen, reached from the `backup_export` row in the merchant's settings.
 *
 * The export was already reachable twice — inside `settings_data_backup`, and above the closure
 * form as §15.1's *"export a copy first"* — and both of those are somewhere he goes for a different
 * reason. §11.2 calls the copy a right; a right reached only through a screen about sync state or a
 * screen about deleting your account is one you have to already know exists.
 *
 * It is the same [BackupViewModel] and the same three buttons as `BackupScreen`, deliberately: two
 * doors, one export. The design refuses a second producer of this file
 * because *"two producers of one format would drift"*, and two copies of this screen's buttons
 * would drift the same way — so the buttons themselves are [ExportFormatButtons], written once.
 */
@Composable
fun ExportKhataScreen(
    onBack: () -> Unit,
    onPreview: (PreviewTarget) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BackupViewModel = hiltViewModel(),
) {
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()

    // The PDF has something to look at, so it opens in the viewer as soon as it is drawn. Consumed
    // immediately, or coming back from the preview would open it again.
    LaunchedEffect(shareState.preview) {
        shareState.preview?.let {
            onPreview(it)
            viewModel.previewOpened()
        }
    }

    ExportKhataContent(
        shareState = shareState,
        onExport = viewModel::exportKhata,
        onDismissNotice = viewModel::dismissShareNotice,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
private fun ExportKhataContent(
    shareState: ShareUiState,
    onExport: (ExportFormat) -> Unit,
    onDismissNotice: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = stringResource(R.string.backup_export), onBack = onBack)

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.backup_export_body),
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
            )
            Spacer(Modifier.height(16.dp))

            ShareNotice(outcome = shareState.outcome, onDismiss = onDismissNotice)
            ExportFormatButtons(shareState = shareState, onExport = onExport)

            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * §8.3's three shapes, in the order they are offered and with the label each carries.
 *
 * Each is named for what the merchant will do with it rather than for its file extension — `.xlsx`
 * means nothing to him and "open in Excel" means everything. The PDF leads because it is the one he
 * can read without another app.
 *
 * A list rather than three call sites, so the "preparing" state cannot be wired to two of them and
 * forgotten on the third; and one composable rather than one per screen, so the two doors onto the
 * export cannot come to offer different formats.
 */
@Composable
internal fun ExportFormatButtons(
    shareState: ShareUiState,
    onExport: (ExportFormat) -> Unit,
) {
    EXPORT_FORMATS.forEach { (format, labelRes) ->
        SecondaryCta(
            text = stringResource(if (shareState.preparing) R.string.backup_export_preparing else labelRes),
            onClick = { onExport(format) },
            enabled = !shareState.preparing,
        )
        Spacer(Modifier.height(8.dp))
    }
}

private val EXPORT_FORMATS =
    listOf(
        ExportFormat.PDF to R.string.backup_export_pdf,
        ExportFormat.EXCEL to R.string.backup_export_excel,
        ExportFormat.JSON to R.string.backup_export_json,
    )

@Preview(showBackground = true)
@Composable
private fun ExportKhataPreview() {
    LedgerTheme {
        ExportKhataContent(
            shareState = ShareUiState(),
            onExport = {},
            onDismissNotice = {},
            onBack = {},
        )
    }
}
