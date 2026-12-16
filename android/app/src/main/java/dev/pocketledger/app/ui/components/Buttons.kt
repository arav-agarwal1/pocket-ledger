package dev.pocketledger.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.theme.Amber100
import dev.pocketledger.app.ui.theme.Amber800
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral200
import dev.pocketledger.app.ui.theme.PrimaryCtaGradient
import dev.pocketledger.app.ui.theme.TextDisabled
import dev.pocketledger.app.ui.theme.TextPrimary

/*
 * The two button treatments in `docs/ARCHITECTURE.md`, and no third.
 *
 * > **Primary action**: brand light gradient fill (`linear-gradient(90deg, #FFCA28, #FFC107)`),
 * > dark text (`secondary-900`). Every primary CTA shares this exact treatment.
 * > **Secondary action**: soft amber tint (`bg-primary-100 text-primary-800`), not neutral
 * > grey/white — hierarchy reads through intensity, not a hue switch to grey.
 * > **One primary CTA per screen.** If two actions compete, the second one is a secondary button.
 *
 * P4 says the same thing from the product side and names the case that matters: on the customer
 * screen the primary is "+ Entry", used twenty times a day, not "Send hisaab", used weekly.
 *
 * Amber is an action colour here and nowhere else (P5). Nothing in this file ever renders money.
 */

private val CtaShape = RoundedCornerShape(LedgerVisualTokens.ActionRadius)
private const val DISABLED_CONTAINER_ALPHA = 1f

/**
 * The one gradient CTA. At most one per screen.
 *
 * Material's `Button` paints its own container, so the gradient goes on a `Box` behind a
 * transparent button rather than as a container colour — a `Brush` is not a `Color` and there is no
 * `ButtonColors` that takes one.
 */
@Composable
fun PrimaryCta(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = CTA_HEIGHT_DP.dp)
                .shadow(
                    elevation = if (enabled) CTA_ELEVATION_DP.dp else 0.dp,
                    shape = CtaShape,
                    clip = false,
                ).background(
                    brush =
                        if (enabled) {
                            Brush.horizontalGradient(PrimaryCtaGradient)
                        } else {
                            // Disabled keeps the shape and loses the hue: the brand reserves amber
                            // for things that can be tapped, and this cannot be.
                            Brush.horizontalGradient(listOf(Neutral200, Neutral200))
                        },
                    shape = CtaShape,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = CtaShape,
            elevation = null,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    contentColor = TextPrimary,
                    disabledContainerColor = Color.Transparent,
                    disabledContentColor = TextDisabled,
                ),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * The fixed thumb-reachable action dock used on the daily path.
 *
 * The dock is presentation only: callers still own the exact same callback and enabled state.
 * Its soft upward elevation is the prototype's visual boundary between scrollable content and the
 * one action that should always remain available.
 */
@Composable
fun BottomActionBar(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        shadowElevation = LedgerVisualTokens.BottomActionElevation,
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = LedgerVisualTokens.ScreenHorizontalPadding,
                    vertical = 12.dp,
                ),
        ) {
            content()
        }
    }
}

/** The second action on a screen. Stays in the brand hue; never drops to grey. */
@Composable
fun SecondaryCta(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillWidth: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CtaShape,
        elevation = null,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = Amber100,
                contentColor = Amber800,
                disabledContainerColor = Neutral200.copy(alpha = DISABLED_CONTAINER_ALPHA),
                disabledContentColor = TextDisabled,
            ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        modifier =
            (if (fillWidth) modifier.fillMaxWidth() else modifier)
                .heightIn(min = SECONDARY_CTA_HEIGHT_DP.dp),
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** A plain text action — "Skip for now", "Change", the sign-in link under onboarding. */
@Composable
fun TertiaryAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        modifier = modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
    ) {
        Text(
            text = text,
            // Quiet, but not small. `TextButton` defaults to a 40 dp box and this was body-sized
            // inside it — "Cancel" on a form the merchant is trying to leave is not a control to
            // make him aim at.
            style = MaterialTheme.typography.titleMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else TextDisabled,
            textAlign = TextAlign.Center,
        )
    }
}

private const val CTA_HEIGHT_DP = 60
private const val SECONDARY_CTA_HEIGHT_DP = 56
private const val CTA_ELEVATION_DP = 6

@Preview(showBackground = true)
@Composable
private fun CtaPreview() {
    LedgerTheme {
        Column(
            modifier = Modifier.fillMaxWidth().background(Color.White),
        ) {
            PrimaryCta(text = stringResource(R.string.shop_setup_cta), onClick = {})
            SecondaryCta(text = stringResource(R.string.customer_send_statement), onClick = {})
            SecondaryCta(text = stringResource(R.string.customer_send_statement), onClick = {}, enabled = false)
            TertiaryAction(text = stringResource(R.string.common_skip), onClick = {})
        }
    }
}
