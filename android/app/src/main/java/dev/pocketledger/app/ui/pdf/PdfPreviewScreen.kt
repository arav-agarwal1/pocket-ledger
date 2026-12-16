package dev.pocketledger.app.ui.pdf

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.platform.pdf.PdfPages
import dev.pocketledger.app.ui.components.BottomActionBar
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.components.ShareNotice
import dev.pocketledger.app.ui.share.ShareUiState
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral200
import dev.pocketledger.app.ui.theme.SurfaceWhite
import dev.pocketledger.app.ui.theme.TextMuted

/**
 * The page before it is sent.
 *
 * Every PDF this app produces arrives here first, and the share lives on this screen rather than on
 * the one behind it. A statement is a customer's name next to what he owes and it is being sent into
 * a WhatsApp conversation the merchant cannot unsend; a page he has read is a page he will not have
 * to apologise for.
 *
 * It costs the statement flow one tap, which P4 is what permits: *"send statement"* is the weekly
 * action, not the daily one, and `+ Entry` is untouched.
 */
@Composable
fun PdfPreviewScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PdfPreviewViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()

    PdfPreviewContent(
        state = state,
        shareState = shareState,
        onShare = viewModel::shareFile,
        onDismissNotice = viewModel::dismissShareNotice,
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
private fun PdfPreviewContent(
    state: PdfPreviewState,
    shareState: ShareUiState,
    onShare: () -> Unit,
    onDismissNotice: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = stringResource(R.string.preview_title), onBack = onBack)

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Neutral200),
            contentAlignment = Alignment.Center,
        ) {
            when {
                state.loading -> Message(stringResource(R.string.common_loading))
                // `cacheDir` is emptied on every app start, so a preview restored into a new process
                // is looking at a file that is genuinely gone. Saying so beats an empty grey screen.
                state.pages == null -> Message(stringResource(R.string.preview_unavailable))
                else -> Pages(state.pages)
            }
        }

        if (state.pages != null) {
            BottomActionBar {
                Column {
                    ShareNotice(outcome = shareState.outcome, onDismiss = onDismissNotice)
                    PrimaryCta(
                        text =
                            stringResource(
                                if (shareState.preparing) R.string.statement_preparing else R.string.preview_share,
                            ),
                        onClick = onShare,
                        enabled = !shareState.preparing,
                    )
                }
            }
        }
    }
}

@Composable
private fun Pages(pages: PdfPages) {
    // The width every page is rasterised at, taken from the viewport rather than assumed. Capped
    // because a tablet in landscape would otherwise ask for a bitmap several times the size of
    // anything the screen can show, on handsets where heap is the binding constraint.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx =
            with(density) { (maxWidth - PAGE_MARGIN * 2).toPx() }
                .toInt()
                .coerceIn(1, MAX_RENDER_WIDTH_PX)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(PAGE_MARGIN),
            verticalArrangement = Arrangement.spacedBy(PAGE_MARGIN),
        ) {
            items(
                items = pages.pageSizes.indices.toList(),
                // A stable key, so scrolling back to page one does not re-rasterise it.
                key = { it },
            ) { index ->
                PdfPage(pages = pages, index = index, widthPx = widthPx)
            }
        }
    }
}

/**
 * One page, rasterised when it scrolls into view.
 *
 * Lazily and not all at once: an A4 page at this width is several megabytes as `ARGB_8888`, and a
 * merchant with two hundred customers exports a document with a great many of them. `LazyColumn`
 * disposing an off-screen page is what makes the bitmap collectable.
 */
@Composable
private fun PdfPage(
    pages: PdfPages,
    index: Int,
    widthPx: Int,
) {
    val size = pages.pageSizes[index]
    var bitmap by remember(index, widthPx) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(index, widthPx) { bitmap = pages.render(index, widthPx) }

    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(LedgerVisualTokens.BadgeRadius),
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                // Reserved from the page's own dimensions before the bitmap exists, so the list does
                // not jump under the merchant's thumb as pages finish rendering.
                .aspectRatio(size.width.toFloat() / size.height.toFloat()),
        ) {
            bitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = stringResource(R.string.cd_pdf_page, index + 1),
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = TextMuted,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(32.dp),
    )
}

private val PAGE_MARGIN = 12.dp
private const val MAX_RENDER_WIDTH_PX = 1400
