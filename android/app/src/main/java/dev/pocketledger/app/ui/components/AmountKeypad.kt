package dev.pocketledger.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.AmountEntry
import dev.pocketledger.app.domain.KeypadKey
import dev.pocketledger.app.ui.theme.BodyFamily
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral200
import dev.pocketledger.app.ui.theme.SurfaceWhite
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * P6's keypad: three columns, four rows, `.` and a backspace on the bottom line.
 *
 * **The digits are Kotlin literals and that is not an invariant-11 violation.** Invariant 11 governs
 * *copy* — words a translator would need to see. §14 is explicit that numerals are Western Arabic in
 * every locale, Hindi included, and `docs/ARCHITECTURE.md` says the same and says why: merchants
 * read amounts in Western digits universally, on currency notes, calculators and every other app.
 * A `1` that changed with the locale would be a bug, so it is written where it cannot.
 *
 * The one glyph on this keypad that *is* language — the backspace — is not a glyph at all: it is a
 * shape, with `cd_delete_digit` behind it for TalkBack.
 *
 * The keypad holds no state. [AmountEntry] owns every rule about what a press does, in `domain/`,
 * where it is tested without a device.
 */
@Composable
fun AmountKeypad(
    onKey: (KeypadKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KEY_GAP_DP.dp)) {
        DIGIT_ROWS.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KEY_GAP_DP.dp)) {
                row.forEach { digit ->
                    KeypadButton(
                        label = digit.toString(),
                        onClick = { onKey(KeypadKey.Digit(digit)) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KEY_GAP_DP.dp)) {
            KeypadButton(
                label = AmountEntry.DECIMAL_SEPARATOR.toString(),
                onClick = { onKey(KeypadKey.Decimal) },
                modifier = Modifier.weight(1f),
            )
            KeypadButton(
                label = "0",
                onClick = { onKey(KeypadKey.Digit('0')) },
                modifier = Modifier.weight(1f),
            )
            BackspaceButton(onClick = { onKey(KeypadKey.Backspace) }, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun KeypadButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, Neutral200),
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = modifier.height(KEY_HEIGHT_DP.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                // Poppins, always: the heading families are for words, and Lora carries no
                // Devanagari at all. A numeral is never set in a heading face here.
                style = MaterialTheme.typography.headlineSmall.copy(fontFamily = BodyFamily),
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
            )
        }
    }
}

/**
 * The backspace, drawn rather than lettered.
 *
 * A "⌫" would be a character the font may not carry — the spec's own mockup renders it as a tofu
 * box, which is exactly the failure this avoids. The shape is a chevron and a bar, and everything a
 * screen reader needs is in `cd_delete_digit`.
 */
@Composable
private fun BackspaceButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.cd_delete_digit)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, Neutral200),
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier =
            modifier
                .height(KEY_HEIGHT_DP.dp)
                .semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.height(BACKSPACE_DP.dp).fillMaxWidth()) {
                val stroke = Stroke(width = BACKSPACE_STROKE)
                val centreY = size.height / 2
                val left = size.width / 2 - BACKSPACE_HALF_WIDTH
                val right = size.width / 2 + BACKSPACE_HALF_WIDTH
                val path =
                    Path().apply {
                        // The outline: a pointed left edge running back to a squared right one.
                        moveTo(left, centreY)
                        lineTo(left + BACKSPACE_POINT, centreY - BACKSPACE_HALF_HEIGHT)
                        lineTo(right, centreY - BACKSPACE_HALF_HEIGHT)
                        lineTo(right, centreY + BACKSPACE_HALF_HEIGHT)
                        lineTo(left + BACKSPACE_POINT, centreY + BACKSPACE_HALF_HEIGHT)
                        close()
                    }
                drawPath(path, color = TextPrimary, style = stroke)
                // The cross inside it.
                drawLine(
                    color = TextPrimary,
                    start = Offset(left + BACKSPACE_CROSS_IN, centreY - BACKSPACE_CROSS),
                    end = Offset(right - BACKSPACE_CROSS_IN, centreY + BACKSPACE_CROSS),
                    strokeWidth = BACKSPACE_STROKE,
                )
                drawLine(
                    color = TextPrimary,
                    start = Offset(left + BACKSPACE_CROSS_IN, centreY + BACKSPACE_CROSS),
                    end = Offset(right - BACKSPACE_CROSS_IN, centreY - BACKSPACE_CROSS),
                    strokeWidth = BACKSPACE_STROKE,
                )
            }
        }
    }
}

private val DIGIT_ROWS =
    listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9'),
    )

private const val KEY_HEIGHT_DP = 56
private const val KEY_GAP_DP = 10
private const val BACKSPACE_DP = 24
private const val BACKSPACE_STROKE = 4f
private const val BACKSPACE_HALF_WIDTH = 26f
private const val BACKSPACE_HALF_HEIGHT = 18f
private const val BACKSPACE_POINT = 16f
private const val BACKSPACE_CROSS = 7f
private const val BACKSPACE_CROSS_IN = 24f

@Preview(showBackground = true)
@Composable
private fun AmountKeypadPreview() {
    LedgerTheme { AmountKeypad(onKey = {}, modifier = Modifier.height(280.dp)) }
}
