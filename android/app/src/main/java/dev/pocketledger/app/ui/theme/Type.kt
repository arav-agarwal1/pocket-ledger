package dev.pocketledger.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.googlefonts.Font
import androidx.compose.ui.text.googlefonts.GoogleFont
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.pocketledger.app.R

/**
 * docs/ARCHITECTURE.md → Typography, and Typography → Script coverage.
 *
 * Lora carries no Devanagari: a Hindi heading set in Lora silently falls back to a
 * system serif, renders differently on every OEM skin and reads as broken. Headings
 * therefore switch to Tiro Devanagari Hindi in Devanagari locales. Poppins does ship
 * Devanagari, so body text needs no switch.
 *
 * Downloadable Fonts via the Google Fonts provider, not bundled — bundling three
 * families across two scripts adds several MB, and install size measurably affects
 * conversion on the low-storage phones this segment uses.
 */

private val provider =
    GoogleFont.Provider(
        providerAuthority = "com.google.android.gms.fonts",
        providerPackage = "com.google.android.gms",
        certificates = R.array.com_google_android_gms_fonts_certs,
    )

private val Lora = GoogleFont("Lora")
private val TiroDevanagariHindi = GoogleFont("Tiro Devanagari Hindi")
private val Poppins = GoogleFont("Poppins")

/** Headings, Latin. */
val HeadingLatinFamily = FontFamily(Font(googleFont = Lora, fontProvider = provider))

/** Headings, Devanagari (hi, mr). Tiro is a matched superfamily across Indic scripts. */
val HeadingDevanagariFamily = FontFamily(Font(googleFont = TiroDevanagariHindi, fontProvider = provider))

/** Body, numerals and UI, every locale. */
val BodyFamily =
    FontFamily(
        Font(googleFont = Poppins, fontProvider = provider, weight = FontWeight.Normal),
        Font(googleFont = Poppins, fontProvider = provider, weight = FontWeight.Medium),
        Font(googleFont = Poppins, fontProvider = provider, weight = FontWeight.SemiBold),
        Font(googleFont = Poppins, fontProvider = provider, weight = FontWeight.Bold),
    )

private val devanagariLanguages = setOf("hi", "mr")

/**
 * Devanagari carries ascenders and matras above the shirorekha and descenders below,
 * so its heading line height is 1.5x the font size where Latin uses the brand's 24/31.
 */
private val latinHeadingLineHeight = 31.sp
private val devanagariHeadingLineHeight = 36.sp

@Composable
internal fun scriptTypography(): Typography {
    val devanagari = Locale.current.language in devanagariLanguages
    return brandTypography(
        heading = if (devanagari) HeadingDevanagariFamily else HeadingLatinFamily,
        headingLineHeight = if (devanagari) devanagariHeadingLineHeight else latinHeadingLineHeight,
    )
}

private fun brandTypography(
    heading: FontFamily,
    headingLineHeight: TextUnit,
): Typography {
    val default = Typography()

    fun TextStyle.body(): TextStyle = copy(fontFamily = BodyFamily)

    return Typography(
        displayLarge = default.displayLarge.body(),
        displayMedium = default.displayMedium.body(),
        displaySmall = default.displaySmall.body(),
        headlineLarge = default.headlineLarge.body(),
        headlineMedium = default.headlineMedium.body(),
        // Heading — Lora / Tiro Devanagari Hindi, 24sp.
        headlineSmall =
            TextStyle(
                fontFamily = heading,
                fontWeight = FontWeight.Normal,
                fontSize = 24.sp,
                lineHeight = headingLineHeight,
            ),
        titleLarge =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                lineHeight = 28.sp,
            ),
        // Secondary heading — Poppins 16/24.
        titleMedium =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            ),
        titleSmall =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        bodyLarge =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            ),
        // Subtext — Poppins 14/21.
        bodyMedium =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 14.sp,
                lineHeight = 21.sp,
            ),
        bodySmall =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            ),
        labelLarge =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
        labelMedium =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            ),
        labelSmall =
            TextStyle(
                fontFamily = BodyFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            ),
    )
}
