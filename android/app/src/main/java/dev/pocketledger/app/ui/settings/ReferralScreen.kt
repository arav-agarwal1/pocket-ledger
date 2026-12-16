package dev.pocketledger.app.ui.settings

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.theme.Amber200
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.SurfaceSettled
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextDisabled
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import kotlinx.coroutines.delay

/**
 * P14 — `docs/SPEC.md` §11's referral, behind P15's `settings_refer`.
 *
 * **No reward, and nothing on this screen implies one** (S6, §11). It is a distribution experiment:
 * the merchant is asked whether he knows another shopkeeper keeping a paper khata, and that is the
 * whole of the pitch. A reward would also be a fraud surface, which matters in an app that holds
 * people's money records. `refer_how_1/2/3` explain the mechanism and stop there — what the friend
 * gets is the app, and what the merchant gets is named nowhere.
 *
 * The tiles replaced a single "Share" button on 2026-08-02. A chooser is one tap of overhead on the
 * channel this segment actually uses, and the screen whose only job is to make sharing happen should
 * not spend that tap.
 *
 * **There is no SMS tile.** It was the second channel on the theory that the shopkeeper most worth
 * referring is the one without WhatsApp; in this segment that shopkeeper does not exist, and the
 * tile spent a quarter of the row on a channel nobody uses. WhatsApp takes its place and is drawn
 * unconditionally — `shareTextToWhatsApp` already falls back to the chooser — so the merchant is
 * never left looking for the one channel he was going to use.
 *
 * `refer_installs` renders only above zero. §11 measures referral rather than paying for it, and
 * *"0 shopkeepers joined through you"* is a true statement that reads as a reproach on the one
 * screen whose job is to make a merchant want to share. Same rule as §7.3's hidden average.
 */
@Composable
fun ReferralScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ReferralViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val copied by viewModel.showCopiedNotice.collectAsStateWithLifecycle()

    ReferralContent(
        state = state,
        copied = copied,
        onWhatsApp = viewModel::shareToWhatsApp,
        onCopy = viewModel::copyLink,
        onMore = viewModel::share,
        onCopiedNoticeShown = viewModel::dismissCopiedNotice,
        onBack = onBack,
        modifier = modifier,
    )
}

/** `internal` so `A11yProbeActivity` can compose it with a fixed state, as it does every other screen. */
@Composable
internal fun ReferralContent(
    state: ReferralState,
    copied: Boolean,
    onWhatsApp: () -> Unit,
    onCopy: () -> Unit,
    onMore: () -> Unit,
    onCopiedNoticeShown: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = stringResource(R.string.refer_title), onBack = onBack)

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.refer_body),
                style = MaterialTheme.typography.bodyLarge,
                color = TextBody,
            )

            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.refer_your_code),
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
            )
            Spacer(Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SurfaceSettled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    // §11: *"Case-insensitive on input, uppercase on display."* The code is the
                    // merchant's own data, not copy, and the alphabet excludes 0/O and 1/I so it
                    // survives being read out over a phone line.
                    text = state.referralCode.orEmpty(),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = CODE_LETTER_SPACING.sp,
                    color = TextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(20.dp).fillMaxWidth(),
                )
            }

            // Only above zero — see the class comment.
            if (state.referredCount > 0) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.refer_installs,
                            state.referredCount,
                            state.referredCount,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
            }

            Spacer(Modifier.height(28.dp))
            Text(
                text = stringResource(R.string.refer_share),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
            )
            Spacer(Modifier.height(12.dp))
            ShareChannels(
                state = state,
                onWhatsApp = onWhatsApp,
                onCopy = onCopy,
                onMore = onMore,
            )

            // API 32 and below only — from Android 13 the platform posts its own confirmation and a
            // second one would be the same news twice. `ClipboardWriter.copy` is what decides.
            if (copied) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.refer_link_copied),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
                // Clears itself. A confirmation is news, and news stops being news — leaving it on
                // screen would have it still there the next time he opens the row. In a
                // `LaunchedEffect` rather than in the `if`, because writing to a flow during
                // composition is a recomposition that schedules itself.
                LaunchedEffect(Unit) {
                    delay(COPIED_NOTICE_MILLIS)
                    onCopiedNoticeShown()
                }
            }

            Spacer(Modifier.height(32.dp))
            HowItWorks()
            Spacer(Modifier.height(32.dp))
        }
    }
}

/**
 * The row of channels.
 *
 * A [Row] rather than a grid: there are three and they are one decision, so they belong on one line
 * at equal weight. Three tiles rather than four also means each is wider, which is the tile most
 * likely to be tapped getting more of the row than it had.
 */
@Composable
private fun ShareChannels(
    state: ReferralState,
    onWhatsApp: () -> Unit,
    onCopy: () -> Unit,
    onMore: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        // Top, so a tile whose label needs two lines at a large font scale does not push its
        // neighbours' discs down to meet it.
        verticalAlignment = Alignment.Top,
    ) {
        // Unconditional — see the class comment. A handset without WhatsApp gets the chooser out of
        // this tile rather than nothing at all.
        ChannelTile(
            labelRes = R.string.refer_via_whatsapp,
            glyph = DrawScope::chatBubble,
            enabled = state.canShare,
            onClick = onWhatsApp,
            modifier = Modifier.weight(1f),
        )
        ChannelTile(
            labelRes = R.string.refer_copy,
            glyph = DrawScope::twoSheets,
            enabled = state.canShare,
            onClick = onCopy,
            modifier = Modifier.weight(1f),
        )
        ChannelTile(
            labelRes = R.string.refer_more,
            glyph = DrawScope::threeDots,
            enabled = state.canShare,
            onClick = onMore,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * One channel: an amber disc with a drawn glyph, and the channel's name under it.
 *
 * P5 — amber is an action colour and these are the four things on this screen to tap. The glyphs are
 * drawn rather than set in a font, exactly as `EntryFormScreen`'s microphone is, because a font that
 * carries them is not something this app ships. **None is a brand mark**: the WhatsApp tile draws a
 * plain speech bubble and is identified by its label, which is honest, avoids putting someone else's
 * trademark in the binary, and keeps all four tiles in one visual language.
 *
 * The label carries the meaning, so the glyph is decorative and takes no `contentDescription` —
 * TalkBack would otherwise read the channel twice.
 */
@Composable
private fun ChannelTile(
    labelRes: Int,
    glyph: DrawScope.() -> Unit,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = MaterialTheme.colorScheme.background,
        modifier = modifier,
    ) {
        Column(
            Modifier.padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = CircleShape,
                color = if (enabled) Amber200 else SurfaceSettled,
                modifier = Modifier.size(TILE_DISC_DP.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(TILE_GLYPH_DP.dp)) { glyph() }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) TextBody else TextDisabled,
                textAlign = TextAlign.Center,
                // Two lines, not one. At a font scale of 2.0 a quarter-width tile cannot fit
                // "WhatsApp" on one line, and `maxLines = 1` clipped it to "Whats" — a brand name
                // cut in half with nothing to indicate it. Found on the emulator at 2.0, not in
                // review. Two lines let the word break and stay whole; the ellipsis is the floor
                // under whatever a future translation does.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * `refer_how_1/2/3` — what the merchant is actually being asked to do, and what happens after.
 *
 * The information the screen was missing, and the reason it can be added without breaking S6: every
 * line describes the *mechanism*. Step two is what the other shopkeeper gets — the app, free, with
 * no signup — and step three is what the merchant gets, which is a number on this screen and
 * nothing else. Neither says nor implies a reward.
 */
@Composable
private fun HowItWorks() {
    Text(
        text = stringResource(R.string.refer_how_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
    )
    Spacer(Modifier.height(12.dp))
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = SurfaceSettled,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            val steps =
                listOf(R.string.refer_how_1, R.string.refer_how_2, R.string.refer_how_3)
            steps.forEachIndexed { index, step ->
                if (index > 0) Spacer(Modifier.height(14.dp))
                Step(number = index + 1, bodyRes = step)
            }
        }
    }
}

@Composable
private fun Step(
    number: Int,
    bodyRes: Int,
) {
    Row(Modifier.fillMaxWidth()) {
        // A numeral, not a bullet: §14 puts every digit in the app in Western Arabic, and these
        // three lines are a sequence rather than a list — step two only makes sense after step one.
        Text(
            text = number.toString(),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            color = TextMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(STEP_NUMBER_WIDTH_DP.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = stringResource(bodyRes),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
            modifier = Modifier.weight(1f),
        )
    }
}

/*
 * The four glyphs. Each draws inside the square `Canvas` it is handed and assumes nothing about how
 * large that is, so a font-scale change moves the disc and the glyph together.
 */

/** WhatsApp — a speech bubble with a tail. Deliberately generic; see [ChannelTile]. */
private fun DrawScope.chatBubble() {
    val bodyHeight = size.height * BUBBLE_BODY_RATIO
    drawRoundRect(
        color = TextPrimary,
        size = Size(size.width, bodyHeight),
        cornerRadius = CornerRadius(bodyHeight * BUBBLE_CORNER_RATIO),
        style = Stroke(width = GLYPH_STROKE),
    )
    // The tail, hanging off the lower left — the corner every messaging app puts it in.
    drawPath(
        path =
            Path().apply {
                moveTo(size.width * TAIL_START_RATIO, bodyHeight)
                lineTo(size.width * TAIL_TIP_RATIO, size.height)
                lineTo(size.width * TAIL_END_RATIO, bodyHeight)
                close()
            },
        color = TextPrimary,
    )
}

/** Copy — one sheet behind another. */
private fun DrawScope.twoSheets() {
    val sheet = size.width * SHEET_RATIO
    drawRoundRect(
        color = TextPrimary,
        topLeft = Offset(0f, 0f),
        size = Size(sheet, sheet),
        cornerRadius = CornerRadius(GLYPH_CORNER),
        style = Stroke(width = GLYPH_STROKE),
    )
    drawRoundRect(
        color = TextPrimary,
        topLeft = Offset(size.width - sheet, size.height - sheet),
        size = Size(sheet, sheet),
        cornerRadius = CornerRadius(GLYPH_CORNER),
        style = Stroke(width = GLYPH_STROKE),
    )
}

/** More — the three dots that mean "the rest of them" on every Android surface. */
private fun DrawScope.threeDots() {
    val radius = size.width * DOT_RADIUS_RATIO
    for (fraction in listOf(DOT_LEFT_RATIO, 0.5f, DOT_RIGHT_RATIO)) {
        drawCircle(
            color = TextPrimary,
            radius = radius,
            center = Offset(size.width * fraction, size.height / 2),
        )
    }
}

private const val CODE_LETTER_SPACING = 4
private const val COPIED_NOTICE_MILLIS = 2_500L
private const val TILE_DISC_DP = 48
private const val TILE_GLYPH_DP = 22
private const val STEP_NUMBER_WIDTH_DP = 16
private const val GLYPH_STROKE = 4f
private const val GLYPH_CORNER = 4f
private const val BUBBLE_BODY_RATIO = 0.78f
private const val BUBBLE_CORNER_RATIO = 0.3f
private const val TAIL_START_RATIO = 0.22f
private const val TAIL_TIP_RATIO = 0.16f
private const val TAIL_END_RATIO = 0.44f
private const val SHEET_RATIO = 0.72f
private const val DOT_RADIUS_RATIO = 0.1f
private const val DOT_LEFT_RATIO = 0.16f
private const val DOT_RIGHT_RATIO = 0.84f

@Preview(showBackground = true)
@Composable
private fun ReferralPreview() {
    LedgerTheme {
        ReferralContent(
            state = ReferralState(referralCode = "K7MPQ2", referredCount = 3),
            copied = false,
            onWhatsApp = {},
            onCopy = {},
            onMore = {},
            onCopiedNoticeShown = {},
            onBack = {},
        )
    }
}

/** Nobody yet — the count is not drawn at zero, and the three tiles are unchanged. */
@Preview(showBackground = true)
@Composable
private fun ReferralNobodyYetPreview() {
    LedgerTheme {
        ReferralContent(
            state = ReferralState(referralCode = "K7MPQ2"),
            copied = false,
            onWhatsApp = {},
            onCopy = {},
            onMore = {},
            onCopiedNoticeShown = {},
            onBack = {},
        )
    }
}
