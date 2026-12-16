package dev.pocketledger.app.ui.theme

import androidx.compose.ui.unit.dp

/**
 * Geometry from the approved annotated visual system.
 *
 * Keeping the small vocabulary here prevents a future Material default or one-off screen value
 * from slowly pulling the app apart. These tokens affect presentation only.
 */
internal object LedgerVisualTokens {
    val BadgeRadius = 6.dp
    val FieldRadius = 16.dp
    val CardRadius = 20.dp
    val HeroRadius = 24.dp
    val SheetRadius = 24.dp
    val ActionRadius = 28.dp

    val ScreenHorizontalPadding = 20.dp
    val ContentVerticalGap = 12.dp
    val HeaderElevation = 3.dp
    val CardElevation = 2.dp
    val BottomActionElevation = 12.dp

    /**
     * The floor for anything tappable, in both dimensions.
     *
     * Material's and Android accessibility's minimum, and roughly an adult fingertip. On this app a
     * missed tap is a mis-keyed amount in someone's ledger, so `AccessibilityAuditTest` asserts it
     * on every clickable node of every screen on the daily path rather than trusting review.
     */
    val MinTouchTarget = 48.dp
}
