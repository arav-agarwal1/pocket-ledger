package dev.pocketledger.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

// One scheme. docs/ARCHITECTURE.md defines a plain white shell and no dark palette, so
// there is no dark scheme to fall back to and none is declared here.
private val LedgerColorScheme =
    lightColorScheme(
        primary = Amber500,
        onPrimary = TextPrimary,
        primaryContainer = Amber100,
        onPrimaryContainer = Amber800,
        secondary = Neutral700,
        onSecondary = TextInverse,
        secondaryContainer = Neutral100,
        onSecondaryContainer = TextBody,
        tertiary = Supporting,
        onTertiary = TextInverse,
        background = SurfaceWhite,
        onBackground = TextPrimary,
        surface = SurfaceWhite,
        onSurface = TextPrimary,
        surfaceVariant = Neutral100,
        onSurfaceVariant = TextSecondary,
        outline = Neutral400,
        outlineVariant = Neutral300,
        error = StatusError,
        onError = TextInverse,
        errorContainer = TierNeedsAttentionBackground,
        onErrorContainer = StatusError,
    )

/**
 * The prototype's geometry, applied as a Material baseline so a component never falls back to the
 * sharp framework defaults when a screen does not need a bespoke shape.
 *
 * Explicit component shapes still win: 6 dp status badges, 14 dp fields, 16 dp cards, 24 dp
 * sheets/dialogs and 28 dp pill actions are the complete visual vocabulary.
 */
private val LedgerShapes =
    Shapes(
        extraSmall = RoundedCornerShape(LedgerVisualTokens.BadgeRadius),
        small = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        medium = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        large = RoundedCornerShape(LedgerVisualTokens.SheetRadius),
        extraLarge = RoundedCornerShape(LedgerVisualTokens.ActionRadius),
    )

@Composable
fun LedgerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LedgerColorScheme,
        typography = scriptTypography(),
        shapes = LedgerShapes,
        content = content,
    )
}
