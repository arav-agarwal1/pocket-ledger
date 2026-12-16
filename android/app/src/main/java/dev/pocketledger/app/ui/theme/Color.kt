package dev.pocketledger.app.ui.theme

import androidx.compose.ui.graphics.Color

// Brand tokens — docs/ARCHITECTURE.md. Every value here is copied from that file;
// none is invented. Never introduce a gray outside the neutral scale, never use more
// than three text colours on one screen, and reach for font weight before another colour.

// Primary — amber. An action colour: things the user can tap. Never money, scores or status.
val Amber100 = Color(0xFFFFECB3)
val Amber200 = Color(0xFFFFE082)
val Amber300 = Color(0xFFFFD54F)
val Amber400 = Color(0xFFFFCA28)
val Amber500 = Color(0xFFFFC107)
val Amber600 = Color(0xFFFFB300)
val Amber700 = Color(0xFFFFA000)
val Amber800 = Color(0xFFFF8F00)
val Amber900 = Color(0xFFFF6F00)

// Secondary — neutral.
val Neutral100 = Color(0xFFF5F5F5)
val Neutral200 = Color(0xFFEEEEEE)
val Neutral300 = Color(0xFFE0E0E0)
val Neutral400 = Color(0xFFBDBDBD)
val Neutral500 = Color(0xFF9E9E9E)
val Neutral600 = Color(0xFF757575)
val Neutral700 = Color(0xFF616161)
val Neutral800 = Color(0xFF424242)
val Neutral900 = Color(0xFF212121)

// App shell is plain white, matching the pattern of major consumer apps.
val SurfaceWhite = Color(0xFFFFFFFF)

// Text by role. Never pure black.
val TextPrimary = Neutral900
val TextBody = Neutral800
val TextSecondary = Neutral700
val TextMuted = Neutral600
val TextDisabled = Neutral400
val TextInverse = SurfaceWhite

// Status and insight only — never decoration.
val Supporting = Color(0xFF0745FF)
val StatusError = Color(0xFFDA2C38)
val StatusSuccess = Color(0xFF0B6E4F)
val StatusInformation = Color(0xFF1E88E5)
val StatusWarning = Color(0xFFFF9800)

// Status tier badges — map a product's own states onto these explicitly.
val TierExcellentText = Color(0xFF0B6E4F)
val TierExcellentBackground = Color(0xFFE8F5E9)
val TierGoodText = Color(0xFF2E7D32)
val TierGoodBackground = Color(0xFFF1F8E9)
val TierAverageText = Color(0xFFFF9800)
val TierAverageBackground = Color(0xFFFFF8E1)
val TierNeedsAttentionText = Color(0xFFDA2C38)
val TierNeedsAttentionBackground = Color(0xFFFDECEC)

// Numeric values.
val ValueIncome = Color(0xFF0B6E4F)
val ValueExpense = Color(0xFF424242)
val ValueProfit = Color(0xFF0B6E4F)
val ValueLoss = Color(0xFFDA2C38)
val ValueCashFlow = Color(0xFF1E88E5)
val ValueEmi = Color(0xFFFF9800)

/** Primary CTA fill — linear-gradient(90deg, #FFCA28, #FFC107) with secondary-900 text. */
val PrimaryCtaGradient = listOf(Amber400, Amber500)

/*
 * Surface tints for the alert/status card pattern.
 *
 * docs/ARCHITECTURE.md: *"Card background is a light tint of the same hue (e.g. bg-error/10,
 * bg-alert/15, bg-information/10), not solid white with just a colored icon."* These are those
 * tints, derived from the tokens above rather than picked by eye — a hard-coded pastel would be a
 * colour outside the palette, which the brand rules forbid.
 *
 * The green and red money tints are the status tier backgrounds, reused rather than re-derived:
 * they are already the palette's answer to "a light green" and "a light red".
 *
 * **Every tint that sits on a raised surface is opaque.** A translucent fill over an elevation
 * shadow lets the shadow through the card and reads as a grey rectangle laid over the content —
 * which is exactly what `SurfaceNudge` did on the settings banner before it became the palette's own
 * alert tint. `SurfaceInformation` stays derived because the info pill it fills is flat and casts no
 * shadow.
 */
val SurfaceReceivable = TierExcellentBackground
val SurfacePayable = TierNeedsAttentionBackground
val SurfaceInformation = StatusInformation.copy(alpha = 0.10f)
val SurfaceNudge = TierAverageBackground

/** Settled: neither receivable nor payable, and never a colour that suggests either. */
val SurfaceSettled = Neutral100
