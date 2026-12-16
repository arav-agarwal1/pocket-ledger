package dev.pocketledger.app.ui.ledger

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.ui.theme.Amber800
import dev.pocketledger.app.ui.theme.TextMuted

/**
 * The three tab marks, drawn rather than imported.
 *
 * The spec's mockups show plain circles where the icons go — placeholders, and §7 says as much:
 * *"Layout, hierarchy and copy are specified; final visual polish sits with design."* So these are
 * the simplest shapes that say which tab is which, and they are deliberately not characters: a
 * glyph from a font the handset may not carry renders as a tofu box, which is exactly what the
 * spec's own mockup does with its backspace key.
 *
 * Each carries no `contentDescription`: the label under it is a shipped string and is what a screen
 * reader should read. A description here would make TalkBack say the same thing twice.
 */
internal enum class TabShape {
    /** Ruled lines — the khata. */
    LEDGER,

    /** Three bars — the hisaab. */
    SUMMARY,

    /** Sliders — settings. */
    SETTINGS,
}

@Composable
internal fun TabIcon(
    tab: Tab,
    selected: Boolean,
) {
    val colour = if (selected) Amber800 else TextMuted
    Canvas(Modifier.size(ICON_DP.dp)) {
        when (tab.shape) {
            TabShape.LEDGER -> drawLedger(colour)
            TabShape.SUMMARY -> drawSummary(colour)
            TabShape.SETTINGS -> drawSettings(colour)
        }
    }
}

private fun DrawScope.drawLedger(colour: androidx.compose.ui.graphics.Color) {
    drawRoundRect(
        color = colour,
        topLeft = Offset(size.width * EDGE, size.height * TOP),
        size = Size(size.width * (1 - 2 * EDGE), size.height * (1 - 2 * TOP)),
        cornerRadius = CornerRadius(size.minDimension * CORNER),
        style = Stroke(width = STROKE),
    )
    repeat(2) { index ->
        val y = size.height * (RULE_FIRST + index * RULE_GAP)
        drawLine(
            color = colour,
            start = Offset(size.width * RULE_INSET, y),
            end = Offset(size.width * (1 - RULE_INSET), y),
            strokeWidth = STROKE,
        )
    }
}

private fun DrawScope.drawSummary(colour: androidx.compose.ui.graphics.Color) {
    val heights = listOf(BAR_SHORT, BAR_TALL, BAR_MEDIUM)
    heights.forEachIndexed { index, ratio ->
        val barWidth = size.width * BAR_WIDTH
        val x = size.width * BAR_FIRST + index * size.width * BAR_STEP
        drawRoundRect(
            color = colour,
            topLeft = Offset(x, size.height * (1 - ratio)),
            size = Size(barWidth, size.height * ratio),
            cornerRadius = CornerRadius(barWidth / 2),
        )
    }
}

private fun DrawScope.drawSettings(colour: androidx.compose.ui.graphics.Color) {
    repeat(2) { index ->
        val y = size.height * (SLIDER_FIRST + index * SLIDER_GAP)
        drawLine(
            color = colour,
            start = Offset(size.width * EDGE, y),
            end = Offset(size.width * (1 - EDGE), y),
            strokeWidth = STROKE,
        )
        val knobX = size.width * (if (index == 0) KNOB_LEFT else KNOB_RIGHT)
        drawCircle(color = colour, radius = size.minDimension * KNOB_RADIUS, center = Offset(knobX, y))
    }
}

private const val ICON_DP = 24
private const val STROKE = 4f
private const val EDGE = 0.14f
private const val TOP = 0.10f
private const val CORNER = 0.14f
private const val RULE_INSET = 0.28f
private const val RULE_FIRST = 0.40f
private const val RULE_GAP = 0.20f
private const val BAR_WIDTH = 0.16f
private const val BAR_FIRST = 0.14f
private const val BAR_STEP = 0.30f
private const val BAR_SHORT = 0.40f
private const val BAR_TALL = 0.80f
private const val BAR_MEDIUM = 0.58f
private const val SLIDER_FIRST = 0.34f
private const val SLIDER_GAP = 0.32f
private const val KNOB_LEFT = 0.36f
private const val KNOB_RIGHT = 0.64f
private const val KNOB_RADIUS = 0.13f
