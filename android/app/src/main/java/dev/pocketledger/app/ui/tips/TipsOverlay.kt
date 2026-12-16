package dev.pocketledger.app.ui.tips

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.components.SecondaryCta
import dev.pocketledger.app.ui.theme.Amber500
import dev.pocketledger.app.ui.theme.Amber800
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * §12b's coach marks, drawn over the live khata rather than in front of it.
 *
 * The screen underneath is the real screen — the merchant's own shop name, his own empty list, the
 * button he is about to press. That is the whole reason this is an overlay: §6.1 counts every
 * screen before the first entry as a place people are lost, so a sixth explaining screen would cost
 * more than it taught, while five sentences over the destination cost nothing to leave.
 *
 * Rendered above `LedgerNavHost`'s `Scaffold`, including its bottom bar, because one of the five
 * controls is the hisaab tab. Every anchor reports `boundsInRoot()`, so they all share this
 * composable's coordinate space whatever subtree they came from.
 */
@Composable
fun TipsOverlay(
    state: TipsState,
    anchors: TipAnchors,
    onNext: () -> Unit,
    onSkip: () -> Unit,
) {
    val step = state.current ?: return
    val target = anchors.bounds[step]

    /**
     * Where this overlay itself sits in the root, so the anchors can be translated into its space.
     *
     * The anchors report `boundsInRoot()`, and the root includes the status-bar strip that
     * `MainActivity` consumes above the app's content. This overlay is drawn *inside* that consumed
     * area, so its own origin is not the root's — and without this subtraction every spotlight
     * lands one status-bar height too low. It is invisible in a probe or a preview, where nothing
     * is consumed and the offset is zero, and obvious on a handset.
     */
    var overlayOrigin by remember { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOrigin = it.boundsInRoot().topLeft }
            // Every tap belongs to the overlay while it is up, including taps on the hole. The
            // spotlight shows the merchant where the button is; it does not hand him the button
            // mid-explanation, which would leave a coach mark describing a screen he has left.
            .pointerInput(state.index) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
    ) {
        val screenHeight = maxHeight
        val density = androidx.compose.ui.platform.LocalDensity.current
        val hole =
            target
                ?.translate(-overlayOrigin.x, -overlayOrigin.y)
                ?.inflate(with(density) { SPOTLIGHT_PADDING_DP.dp.toPx() })

        Scrim(hole)

        // Below the spotlight where there is room, above it otherwise. The add-customer button and
        // the hisaab tab both sit at the bottom of the screen, so a card that only ever appeared
        // below them would be off-screen for two of the five.
        val holeBottomDp = hole?.let { with(density) { it.bottom.toDp() } } ?: 0.dp
        val holeTopDp = hole?.let { with(density) { it.top.toDp() } } ?: 0.dp
        val below = hole == null || screenHeight - holeBottomDp > CARD_SPACE_DP.dp

        Box(
            Modifier
                .fillMaxWidth()
                .align(if (below) Alignment.TopStart else Alignment.BottomStart)
                .offset(
                    y =
                        if (below) {
                            holeBottomDp + CARD_GAP_DP.dp
                        } else {
                            -(screenHeight - holeTopDp + CARD_GAP_DP.dp)
                        },
                ).padding(horizontal = 20.dp),
        ) {
            TipCard(
                step = step,
                index = state.index,
                total = state.steps.size,
                isLast = state.isLast,
                onNext = onNext,
                onSkip = onSkip,
            )
        }
    }
}

/**
 * The dimmed field, with the spotlit control punched out of it.
 *
 * `CompositingStrategy.Offscreen` is what makes [BlendMode.Clear] mean "cut a hole in the scrim"
 * rather than "clear the whole window" — without its own layer, the blend applies to everything
 * already drawn beneath, which on this screen is the merchant's khata.
 */
@Composable
private fun Scrim(hole: Rect?) {
    Canvas(
        Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
    ) {
        drawRect(color = Color.Black.copy(alpha = SCRIM_ALPHA))
        hole ?: return@Canvas
        drawRoundRect(
            color = Color.Transparent,
            topLeft = Offset(hole.left, hole.top),
            size = Size(hole.width, hole.height),
            cornerRadius = CornerRadius(HOLE_RADIUS_DP.dp.toPx()),
            blendMode = BlendMode.Clear,
        )
        // A thin amber edge, so the hole reads as *pointing at* the control rather than as a gap
        // where the scrim failed. P5 holds: this is the app asking for a tap, which is an action.
        drawRoundRect(
            color = Amber500,
            topLeft = Offset(hole.left, hole.top),
            size = Size(hole.width, hole.height),
            cornerRadius = CornerRadius(HOLE_RADIUS_DP.dp.toPx()),
            style =
                androidx.compose.ui.graphics.drawscope
                    .Stroke(width = 2.dp.toPx()),
        )
    }
}

@Composable
private fun TipCard(
    step: TipStep,
    index: Int,
    total: Int,
    isLast: Boolean,
    onNext: () -> Unit,
    onSkip: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = MaterialTheme.colorScheme.background,
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(step.titleRes),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                // Numerals are Western Arabic in both locales, and the whole counter is one
                // placeholder string — Hindi puts the total first.
                //
                // Beside the title rather than on the button row: the two actions now hold the
                // bottom corners, and a third thing between them read as a control that was not
                // one. It is a position indicator, so it sits with the heading it indexes.
                Text(
                    text = stringResource(R.string.tips_step_counter, index + 1, total),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(step.bodyRes),
                style = MaterialTheme.typography.bodyMedium,
                color = TextBody,
            )
            Spacer(Modifier.height(14.dp))
            /*
             * The two ways out, one in each bottom corner, identical on all five steps.
             *
             * Skip on the left and next on the right, in that order, because the row reads the way
             * the sequence moves — leaving on the near side, continuing on the far one — and
             * because the merchant's thumb finds the same button in the same corner on every step.
             * Nothing about this row changes between steps except the last one's word.
             *
             * Both are amber. `docs/ARCHITECTURE.md` puts hierarchy in intensity rather than in a hue
             * switch to grey, so continuing is a filled amber tint and skipping is the same amber
             * as plain text — two weights of one action colour instead of an amber button beside a
             * grey one, which read as an offer beside a disabled control.
             *
             * Not a `PrimaryCta`: that treatment is full width and one to a screen, and the screen
             * underneath this card already has its own.
             */
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // §12b: Skip is on every step, not only the first. A merchant who decides on tip
                // four that he has seen enough must not have to tap through to the end to say so.
                TextButton(
                    onClick = onSkip,
                    modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
                ) {
                    Text(
                        text = stringResource(R.string.tips_skip),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Amber800,
                    )
                }
                SecondaryCta(
                    text = stringResource(if (isLast) R.string.tips_done else R.string.tips_next),
                    onClick = onNext,
                    fillWidth = false,
                )
            }
        }
    }
}

/** Enough that the control is clearly inside the hole, not so much that it lights up its neighbours. */
private const val SPOTLIGHT_PADDING_DP = 6
private const val HOLE_RADIUS_DP = 14
private const val CARD_GAP_DP = 12

/** Below the spotlight only where a card of roughly this height fits under it. */
private const val CARD_SPACE_DP = 220
private const val SCRIM_ALPHA = 0.72f
