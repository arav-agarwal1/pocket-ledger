package dev.pocketledger.app.ui.onboarding

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.AppLocale
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.TertiaryAction
import dev.pocketledger.app.ui.theme.Amber100
import dev.pocketledger.app.ui.theme.Amber500
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral300
import dev.pocketledger.app.ui.theme.StatusInformation
import dev.pocketledger.app.ui.theme.SurfaceInformation
import dev.pocketledger.app.ui.theme.SurfaceWhite
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss
import kotlinx.coroutines.launch

/**
 * P1 — education. Three cards, a language switcher top right, one primary CTA.
 *
 * §6.1 of the product spec: *"Every step before the first entry is a step where we lose people,
 * which is why there are so few of them."* So the pager does not gate the CTA — "Get started" is
 * live on card one, and a merchant who wants to skip the reading can.
 *
 * The account and the shop already exist by the time this renders: §4.2 mints both at
 * `bootstrap/create`, before the merchant knows an account is a thing. Nothing on this screen calls
 * the network.
 */
@Composable
fun OnboardingScreen(
    onGetStarted: () -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val locale by viewModel.locale.collectAsStateWithLifecycle()
    OnboardingContent(
        locale = locale,
        onLocaleToggle = viewModel::toggleLocale,
        onGetStarted = onGetStarted,
        onSignIn = onSignIn,
        onPageViewed = viewModel::screenViewed,
        modifier = modifier,
    )
}

@Composable
private fun OnboardingContent(
    locale: AppLocale,
    onLocaleToggle: () -> Unit,
    onGetStarted: () -> Unit,
    onSignIn: () -> Unit,
    onPageViewed: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pages = remember { onboardingPages() }
    val pagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    LaunchedEffect(pagerState.currentPage) {
        onPageViewed(pagerState.currentPage)
    }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = LedgerVisualTokens.ScreenHorizontalPadding),
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                LanguageChip(locale = locale, onClick = onLocaleToggle)
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
            ) { page ->
                OnboardingPage(pages[page])
            }

            PageDots(
                count = pages.size,
                selected = pagerState.currentPage,
                onSelect = { index -> scope.launch { pagerState.animateScrollToPage(index) } },
            )
            Spacer(Modifier.height(20.dp))

            // I6's promise, stated before anything is asked for. It is the product's single
            // strongest differentiator on a low-end handset and it costs one line.
            InfoPill(text = stringResource(R.string.onboarding_no_permissions))
            Spacer(Modifier.height(20.dp))

            PrimaryCta(text = stringResource(R.string.onboarding_get_started), onClick = onGetStarted)
            TertiaryAction(
                text = stringResource(R.string.onboarding_have_account),
                onClick = onSignIn,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.onboarding_consent),
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
            )
        }
    }
}

@Composable
private fun OnboardingPage(page: OnboardingPage) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
    ) {
        OnboardingIllustration()
        Spacer(Modifier.height(32.dp))
        Text(
            text = stringResource(page.titleRes),
            style = MaterialTheme.typography.headlineSmall,
            color = TextPrimary,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(page.bodyRes),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
        )
    }
}

/**
 * A warm ledger vignette instead of the previous single dot.
 *
 * It uses only brand tokens and abstract rows, so it adds visual character without inventing a
 * product capability, a user-visible string, or a bundled bitmap.
 */
@Composable
private fun OnboardingIllustration() {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Amber100,
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = Modifier.size(width = 144.dp, height = 120.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(width = 104.dp, height = 78.dp)) {
                val corner = CornerRadius(14.dp.toPx())
                drawRoundRect(color = SurfaceWhite, cornerRadius = corner)
                repeat(3) { index ->
                    val rowY = 16.dp.toPx() + index * 22.dp.toPx()
                    drawCircle(
                        color = if (index == 1) ValueLoss else ValueIncome,
                        radius = 5.dp.toPx(),
                        center = Offset(16.dp.toPx(), rowY),
                    )
                    drawRoundRect(
                        color = TextMuted.copy(alpha = 0.32f),
                        topLeft = Offset(30.dp.toPx(), rowY - 3.dp.toPx()),
                        size = Size((32 + index * 6).dp.toPx(), 6.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                    drawRoundRect(
                        color = if (index == 1) ValueLoss else ValueIncome,
                        topLeft = Offset(76.dp.toPx(), rowY - 3.dp.toPx()),
                        size = Size(14.dp.toPx(), 6.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(14.dp)
                    .size(30.dp)
                    .background(Amber500, CircleShape),
            )
        }
    }
}

/**
 * The language switcher, P1's top-right control.
 *
 * A toggle rather than a menu: v1 has two languages and invariant 9 makes English the default, so a
 * chip showing the *other* language is one tap instead of two. `language_english` and
 * `language_hindi` are both shipped keys and are deliberately written in their own scripts — a
 * language switcher that names Hindi in English is the one place the app should not be translated.
 *
 * The complete Hindi resource makes the change visible immediately; the same choice is persisted
 * and synced so it survives a restart and restore.
 */
@Composable
private fun LanguageChip(
    locale: AppLocale,
    onClick: () -> Unit,
) {
    val other = if (locale == AppLocale.ENGLISH) AppLocale.HINDI else AppLocale.ENGLISH
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.background,
        border = androidx.compose.foundation.BorderStroke(1.dp, Neutral300),
    ) {
        Text(
            text = stringResource(other.labelRes()),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun PageDots(
    count: Int,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { index ->
            val active = index == selected
            Surface(
                onClick = { onSelect(index) },
                shape = CircleShape,
                color = if (active) Amber500 else Neutral300,
            ) {
                Box(Modifier.height(DOT_DP.dp).width(if (active) DOT_ACTIVE_WIDTH_DP.dp else DOT_DP.dp))
            }
        }
    }
}

/** docs/ARCHITECTURE.md's information tint: a light wash of the same hue as the text on it. */
@Composable
internal fun InfoPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(shape = RoundedCornerShape(12.dp), color = SurfaceInformation, modifier = modifier) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = StatusInformation,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

internal fun AppLocale.labelRes(): Int =
    when (this) {
        AppLocale.ENGLISH -> R.string.language_english
        AppLocale.HINDI -> R.string.language_hindi
    }

private data class OnboardingPage(
    val titleRes: Int,
    val bodyRes: Int,
)

/** P1's three cards, in order. Every word is a shipped key (invariant 11). */
private fun onboardingPages() =
    listOf(
        OnboardingPage(R.string.onboarding_1_title, R.string.onboarding_1_body),
        OnboardingPage(R.string.onboarding_2_title, R.string.onboarding_2_body),
        OnboardingPage(R.string.onboarding_3_title, R.string.onboarding_3_body),
    )

private const val DOT_DP = 8
private const val DOT_ACTIVE_WIDTH_DP = 24

@Preview(showBackground = true)
@Composable
private fun OnboardingPreview() {
    LedgerTheme {
        OnboardingContent(
            locale = AppLocale.ENGLISH,
            onLocaleToggle = {},
            onGetStarted = {},
            onSignIn = {},
            onPageViewed = {},
        )
    }
}
