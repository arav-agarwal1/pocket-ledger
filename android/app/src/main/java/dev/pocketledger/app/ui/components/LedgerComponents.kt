package dev.pocketledger.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.ui.format.balanceColor
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral100
import dev.pocketledger.app.ui.theme.StatusWarning
import dev.pocketledger.app.ui.theme.SurfaceNudge
import dev.pocketledger.app.ui.theme.SurfacePayable
import dev.pocketledger.app.ui.theme.SurfaceReceivable
import dev.pocketledger.app.ui.theme.SurfaceSettled
import dev.pocketledger.app.ui.theme.TextDisabled
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import dev.pocketledger.app.ui.theme.TextSecondary
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss

/*
 * `docs/SPEC.md` §17's shared component set — `LedgerHeader`, `AmountText`, `AvatarCircle`,
 * `EmptyState`, `NudgeCard`. `SyncChip` has its own file from phase 4.
 *
 * These exist so P7's design rules hold by construction rather than by everyone remembering them:
 *
 * - *"Header is fixed; only lists scroll."* — [LedgerHeader] is never inside a scroll container.
 * - *"The amount is the largest element on any screen it appears on."* — [AmountText] carries the
 *   sizes, so no screen picks its own.
 * - *"Green receivable, red payable, everywhere."* — every amount goes through [balanceColor] or
 *   an explicit [AmountTone], and amber appears in none of them (P5).
 */

/**
 * [LedgerHeader] with a way back, for every screen that is not one of the three tabs.
 *
 * The tabs need no back link — the bottom bar is the way between them — but a screen the merchant
 * opened on purpose does, and every one of them has one. `actions` is the slot for whatever else
 * belongs at the top of that screen; on a customer's ledger it is edit and remove.
 */
@Composable
fun ScreenHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backLabel: String? = null,
    actions: @Composable (RowScope.() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BackButton(onBack = onBack, label = backLabel)
            Spacer(Modifier.weight(1f))
            actions?.invoke(this)
        }
        LedgerHeader(title = title, content = content)
    }
}

/**
 * The way back, sized for a thumb.
 *
 * A drawn chevron rather than a glyph, for the reason the entry keypad's backspace is a drawn shape:
 * `←` is a character a font may or may not carry, and a missing glyph on the one control that leaves
 * a screen is a merchant who cannot leave it. The word beside it is `common_back`, already shipped
 * and already translated.
 *
 * [LedgerVisualTokens.MinTouchTarget] in both dimensions. It was a 34 dp pill with body-sized text
 * before, which is under the floor `AccessibilityAuditTest` holds every other control to.
 */
@Composable
fun BackButton(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    val backDescription = stringResource(R.string.cd_back)
    Row(
        // A `Row` rather than a clickable `Surface`, for two reasons that both show up in the
        // accessibility tree. `Surface(onClick = …)` appends its own `clickable` *after* whatever
        // modifier it is handed, so a `contentDescription` passed in lands on a different semantics
        // node from the click and TalkBack never reads it — this control announced as its own label
        // by accident, through the word inside it. It also wraps the fill in
        // `minimumInteractiveComponentSize`, which grows the touch target and leaves the drawn pill
        // at whatever the content measured: 44 dp, under the floor it was supposed to hold.
        modifier =
            modifier
                .heightIn(min = LedgerVisualTokens.MinTouchTarget)
                .clip(RoundedCornerShape(LedgerVisualTokens.ActionRadius))
                .background(Neutral100)
                .clickable(onClick = onBack)
                .semantics { contentDescription = backDescription }
                .padding(start = 14.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Chevron(direction = ChevronDirection.BACK, color = TextSecondary)
        Spacer(Modifier.size(6.dp))
        Text(
            text = label ?: stringResource(R.string.common_back),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A secondary action in a screen header — edit, remove, cancel.
 *
 * The same pill as [BackButton] and the same floor under it. These were bare `Text` nodes with a
 * `clickable` on them, which is a ~20 dp target on the controls that delete a customer.
 */
@Composable
fun HeaderAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    color: Color = TextSecondary,
) {
    Box(
        // Same shape as [BackButton], and same reason for not being a `Surface` — see there.
        modifier =
            modifier
                .heightIn(min = LedgerVisualTokens.MinTouchTarget)
                .clip(RoundedCornerShape(LedgerVisualTokens.ActionRadius))
                .background(Neutral100)
                .clickable(onClick = onClick)
                .semantics { contentDescription?.let { this.contentDescription = it } }
                .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Which way a [Chevron] points. */
internal enum class ChevronDirection {
    BACK,
    DOWN,
}

/**
 * The one arrow shape in the app, drawn rather than typed.
 *
 * Every arrow the merchant sees comes through here so a font without `←` or `⌄` cannot leave a
 * control unlabelled. Decorative: the thing it sits inside owns the semantics.
 */
@Composable
internal fun Chevron(
    direction: ChevronDirection,
    color: Color,
    size: Int = CHEVRON_DP,
) {
    Canvas(Modifier.size(size.dp)) {
        val width = this.size.width
        val height = this.size.height
        val corners =
            when (direction) {
                ChevronDirection.BACK ->
                    listOf(
                        Offset(width * CHEVRON_TIP_OFF, height * CHEVRON_ARM),
                        Offset(width * CHEVRON_TIP, height * CHEVRON_MID),
                        Offset(width * CHEVRON_TIP_OFF, height * (1f - CHEVRON_ARM)),
                    )

                ChevronDirection.DOWN ->
                    listOf(
                        Offset(width * CHEVRON_ARM, height * CHEVRON_TIP_OFF),
                        Offset(width * CHEVRON_MID, height * CHEVRON_TIP),
                        Offset(width * (1f - CHEVRON_ARM), height * CHEVRON_TIP_OFF),
                    )
            }
        val path =
            Path().apply {
                moveTo(corners[0].x, corners[0].y)
                lineTo(corners[1].x, corners[1].y)
                lineTo(corners[2].x, corners[2].y)
            }
        drawPath(
            path = path,
            color = color,
            style =
                Stroke(
                    width = CHEVRON_STROKE_DP.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
        )
    }
}

/**
 * The fixed top of a tab screen: a title, and whatever sits on its right.
 *
 * Not a Material `TopAppBar`. P7 requires the header to hold the shop totals and the search field
 * on the khata screen — *"Totals and search must never be scrolled away"* — which is a block of
 * content rather than a bar, and `TopAppBar` has its own height and scroll behaviour that fights it.
 */
@Composable
fun LedgerHeader(
    title: String,
    modifier: Modifier = Modifier,
    /** §12b's spotlight rides the title, not the whole header. Inert unless the tips are running. */
    titleModifier: Modifier = Modifier,
    titleOnClick: (() -> Unit)? = null,
    titleContentDescription: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        shadowElevation = LedgerVisualTokens.HeaderElevation,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (titleOnClick == null) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = titleModifier.weight(TITLE_WEIGHT, fill = false),
                    )
                } else {
                    // A title that opens something says so. The shop name was tappable with nothing
                    // to show for it, so the one merchant in P3's multi-shop case who most needed
                    // the switcher had no way of knowing it was there.
                    Row(
                        modifier =
                            titleModifier
                                .weight(TITLE_WEIGHT, fill = false)
                                .heightIn(min = LedgerVisualTokens.MinTouchTarget)
                                .clip(RoundedCornerShape(LedgerVisualTokens.ActionRadius))
                                // Description immediately after the click, on one semantics node:
                                // separated by a layout modifier they become two, and the one
                                // TalkBack lands on is the one without the label.
                                .clickable(onClick = titleOnClick)
                                .semantics {
                                    titleContentDescription?.let { contentDescription = it }
                                },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.size(6.dp))
                        Box(
                            Modifier
                                .size(SWITCHER_BADGE_DP.dp)
                                .background(Neutral100, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Chevron(direction = ChevronDirection.DOWN, color = TextSecondary)
                        }
                    }
                }
                trailing?.let {
                    Spacer(Modifier.size(12.dp))
                    // Both sides are capped, and the title's cap is the larger one.
                    //
                    // The title is the shop's name and the trailing slot is status — on the khata
                    // screen a `SyncChip` whose longest label is a four-word sentence. With the
                    // trailing content unweighted it measured first, at whatever width its text
                    // wanted, and the title took what was left: under `en-XA` a shop called
                    // "Sharma Kirana Store" rendered as "Sharma …".
                    //
                    // An even split fixed that and then cost the name again once the switcher
                    // chevron joined it on the left. The two are not equals: `SyncChip` says it is
                    // *"the quieter of the two, so when the row runs short this is what gives
                    // way"*, and the name of the shop is what the screen is about. So the weights
                    // are uneven, and the label ellipsizes before the name does. A header with no
                    // trailing content is unaffected — this branch does not run.
                    Box(Modifier.weight(TRAILING_WEIGHT, fill = false)) { it() }
                }
            }
            content?.let {
                Column(Modifier.padding(horizontal = 20.dp)) { it() }
                Spacer(Modifier.height(12.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** Which of P6's two directions an amount is, when the balance's sign cannot say so alone. */
enum class AmountTone {
    RECEIVABLE,
    PAYABLE,
    NEUTRAL,
    ;

    val color: Color
        get() =
            when (this) {
                RECEIVABLE -> ValueIncome
                PAYABLE -> ValueLoss
                NEUTRAL -> TextDisabled
            }

    /** The card tint that carries the same direction behind the figure. */
    val surface: Color
        get() =
            when (this) {
                RECEIVABLE -> SurfaceReceivable
                PAYABLE -> SurfacePayable
                NEUTRAL -> SurfaceSettled
            }

    companion object {
        /**
         * P6 for one transaction, which is a different question from the one [balanceColor] answers.
         *
         * A **balance** is coloured by who is owed — green when the customer owes the shop, red when
         * the shop owes the customer. A **transaction** is coloured by which way the money moved:
         * out of the shop is red, into it is green. That is how every khata reads, on paper and on a
         * phone, and it is what a merchant sees without stopping to read the label beside it.
         *
         * The two deliberately disagree in sign. Giving udhaar is money out — red on the row — and
         * it raises a receivable — green in the header. Both are true at once and both are shown,
         * which is why this is not simply `balanceColor` with the sign flipped.
         */
        fun ofEntry(given: Boolean): AmountTone = if (given) PAYABLE else RECEIVABLE
    }
}

/** How loud an amount is. P7: *"The amount is the largest element on any screen it appears on."* */
enum class AmountSize {
    /** The entry screen's running total — the single biggest thing the app ever draws. */
    HERO,

    /** A shop total or a customer balance: the figure a screen is about. */
    LARGE,

    /** A row in a list. */
    ROW,
}

/**
 * Money, formatted once and coloured by direction.
 *
 * Every rupee value in the app comes through here, which is what makes §14's *"always through one
 * formatter"* and P6's *"green receivable, red payable, everywhere"* true rather than aspirational.
 * [Money.format] renders the magnitude only: P6 puts direction in the colour and the label, and a
 * minus sign would be a second, weaker encoding that reads as an error.
 */
@Composable
fun AmountText(
    paise: Long,
    modifier: Modifier = Modifier,
    tone: AmountTone? = null,
    size: AmountSize = AmountSize.ROW,
    dimmed: Boolean = false,
) {
    val style =
        when (size) {
            AmountSize.HERO ->
                MaterialTheme.typography.headlineSmall.copy(fontSize = HERO_SP.sp, lineHeight = HERO_LINE_SP.sp)

            AmountSize.LARGE ->
                MaterialTheme.typography.headlineSmall.copy(fontSize = LARGE_SP.sp, lineHeight = LARGE_LINE_SP.sp)

            AmountSize.ROW -> MaterialTheme.typography.titleMedium
        }
    Text(
        text = Money.format(paise),
        // Poppins for every numeral, in every locale: §14 fixes Western Arabic digits and the
        // heading families are for words. Lora has no Devanagari and Tiro is a text face.
        style = style.copy(fontFamily = dev.pocketledger.app.ui.theme.BodyFamily),
        fontWeight = FontWeight.Bold,
        color = if (dimmed) TextDisabled else (tone?.color ?: balanceColor(paise)),
        modifier = modifier,
    )
}

/**
 * A customer's initials in a tinted circle.
 *
 * The tint follows the balance, on the same green / red / dimmed scale as the amount beside it —
 * P6's rule applied to the whole row rather than to one element of it. **It is never amber**, which
 * is where this diverges from the spec's mockup: `docs/ARCHITECTURE.md` and P7 both state that amber is
 * an action colour and never a data colour, and an avatar tinted by what a customer owes is data.
 *
 * Initials are derived from the name, which is the merchant's own data — not copy, and not a string
 * this file invents. A name with no letters at all — a khata whose owner has not typed his own name
 * yet, which is what the header circle shows on day one — falls back to a **drawn silhouette**
 * rather than to a fallback character, because a character would be an invention and an empty
 * circle reads as something that failed to load. Same treatment every social app ships as its
 * default photo, and the shape says "a person" in every script.
 */
@Composable
fun AvatarCircle(
    name: String,
    modifier: Modifier = Modifier,
    balancePaise: Long? = null,
    size: Int = AVATAR_DP,
) {
    val description = stringResource(R.string.cd_customer_avatar)
    val background =
        when {
            balancePaise == null -> Neutral100
            balancePaise > 0 -> SurfaceReceivable
            balancePaise < 0 -> SurfacePayable
            else -> SurfaceSettled
        }
    val foreground = if (balancePaise == null) TextMuted else balanceColor(balancePaise)
    val initials = initialsOf(name)
    Surface(
        shape = CircleShape,
        color = background,
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier =
            modifier
                .size(size.dp)
                .semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (initials.isEmpty()) {
                // Full-bleed on purpose: the shoulders run past the bottom of the circle and the
                // `Surface`'s own `CircleShape` clip cuts them off, which is what gives the shape
                // its head-and-shoulders read instead of a floating blob.
                Canvas(Modifier.fillMaxSize()) { personSilhouette(foreground) }
            } else {
                Text(
                    text = initials,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                )
            }
        }
    }
}

/**
 * The default photo: a head and a pair of shoulders, drawn rather than shipped as a drawable.
 *
 * Drawn because the app carries no icon font and no vector set for one glyph, and because a
 * `Canvas` scales with whatever `size` the caller asked for — the 48 dp header circle and the 40 dp
 * list circle get the same silhouette at the same proportions with no second asset.
 */
private fun DrawScope.personSilhouette(color: Color) {
    drawCircle(
        color = color,
        radius = size.minDimension * SILHOUETTE_HEAD_RADIUS_RATIO,
        center = Offset(size.width / 2, size.height * SILHOUETTE_HEAD_CENTRE_RATIO),
    )
    // A half-ellipse whose lower half falls outside the circle and is clipped away.
    drawArc(
        color = color,
        startAngle = 180f,
        sweepAngle = 180f,
        useCenter = true,
        topLeft = Offset(size.width * SILHOUETTE_BODY_INSET_RATIO, size.height * SILHOUETTE_BODY_TOP_RATIO),
        size =
            Size(
                size.width * (1f - 2 * SILHOUETTE_BODY_INSET_RATIO),
                size.height * SILHOUETTE_BODY_HEIGHT_RATIO,
            ),
    )
}

private const val SILHOUETTE_HEAD_RADIUS_RATIO = 0.17f
private const val SILHOUETTE_HEAD_CENTRE_RATIO = 0.36f
private const val SILHOUETTE_BODY_INSET_RATIO = 0.19f
private const val SILHOUETTE_BODY_TOP_RATIO = 0.62f
private const val SILHOUETTE_BODY_HEIGHT_RATIO = 0.62f

/**
 * Up to two initials, one per word.
 *
 * Uses code points rather than `Char`, so a name whose first letter is outside the BMP is not cut in
 * half. Devanagari matras are combining marks and belong with the consonant they sit on, so the
 * grapheme, not the char, is what gets taken.
 */
internal fun initialsOf(name: String): String =
    name
        .trim()
        .split(WHITESPACE)
        .asSequence()
        .filter { it.isNotBlank() }
        .take(2)
        .map { word -> word.firstGrapheme() }
        .joinToString(separator = "")

private val WHITESPACE = Regex("\\s+")

private fun String.firstGrapheme(): String {
    if (isEmpty()) return ""
    val iterator = java.text.BreakIterator.getCharacterInstance()
    iterator.setText(this)
    val end = iterator.next()
    return if (end == java.text.BreakIterator.DONE) this else substring(0, end)
}

/**
 * The centred "there is nothing here yet" block. P7: a khata never hides records, so this appears
 * only where there genuinely are none.
 */
@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Neutral100,
        shape = RoundedCornerShape(LedgerVisualTokens.HeroRadius),
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.background,
                shadowElevation = LedgerVisualTokens.CardElevation,
                modifier = Modifier.size(EMPTY_MARK_DP.dp),
            ) {
                Box(contentAlignment = Alignment.Center) { LedgerMark() }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/** A quiet ledger glyph for empty states; decorative, so the surrounding copy owns semantics. */
@Composable
private fun LedgerMark() {
    Canvas(Modifier.size(EMPTY_GLYPH_DP.dp)) {
        val stroke = Stroke(width = EMPTY_GLYPH_STROKE_DP.dp.toPx())
        val inset = EMPTY_GLYPH_INSET_DP.dp.toPx()
        drawRoundRect(
            color = TextDisabled,
            topLeft = Offset(inset, 0f),
            size = Size(size.width - inset * 2, size.height),
            cornerRadius = CornerRadius(EMPTY_GLYPH_CORNER_DP.dp.toPx()),
            style = stroke,
        )
        repeat(3) { index ->
            val y = size.height * (EMPTY_LINE_START_RATIO + index * EMPTY_LINE_STEP_RATIO)
            drawLine(
                color = TextDisabled,
                start = Offset(size.width * EMPTY_LINE_LEFT_RATIO, y),
                end = Offset(size.width * EMPTY_LINE_RIGHT_RATIO, y),
                strokeWidth = EMPTY_GLYPH_STROKE_DP.dp.toPx(),
            )
        }
    }
}

/**
 * §13's settings banner, in `docs/ARCHITECTURE.md`'s alert-card shape: a tinted background of the same
 * hue as the icon badge, not white with a coloured edge.
 *
 * §13 is emphatic about the copy and the reason: `settings_secure_title` / `settings_secure_body`,
 * *"never 'back up your data'"*. P9 explains why — the only scenario that genuinely loses a khata is
 * a new phone with no number saved, so *"your khata comes with you to your next phone"* is both the
 * truer sentence and the motivating one.
 *
 * **This is a static row, not a driven nudge.** §13's triggers, the 72-hour rule and `nudge_state`
 * belong to the nudge engine, which §18 assigns to no phase; the settings banner is the one entry in
 * §13's table marked *"Always visible in settings; not rate-limited"*, and that is what this is.
 */
@Composable
fun NudgeCard(
    title: String,
    body: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    Surface(
        onClick = onClick,
        color = SurfaceNudge,
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                Modifier
                    .size(BADGE_DP.dp)
                    .background(StatusWarning.copy(alpha = BADGE_ALPHA), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                ShieldMark()
            }
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = StatusWarning,
                )
                Spacer(Modifier.height(4.dp))
                Text(text = body, style = MaterialTheme.typography.bodyMedium, color = TextMuted)
                onDismiss?.let {
                    TextButton(
                        onClick = it,
                        modifier =
                            Modifier
                                .align(Alignment.End)
                                .heightIn(min = LedgerVisualTokens.MinTouchTarget),
                    ) {
                        Text(stringResource(R.string.common_close), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

/** The security badge from the visual system, drawn locally so it adds no asset or dependency. */
@Composable
private fun ShieldMark() {
    Canvas(Modifier.size(SHIELD_DP.dp)) {
        val path =
            Path().apply {
                moveTo(size.width / 2, 0f)
                lineTo(size.width * SHIELD_RIGHT_RATIO, size.height * SHIELD_TOP_SIDE_RATIO)
                lineTo(size.width * SHIELD_LOWER_RIGHT_RATIO, size.height * SHIELD_LOWER_SIDE_RATIO)
                quadraticTo(
                    size.width / 2,
                    size.height,
                    size.width * SHIELD_LOWER_LEFT_RATIO,
                    size.height * SHIELD_LOWER_SIDE_RATIO,
                )
                lineTo(size.width * SHIELD_LEFT_RATIO, size.height * SHIELD_TOP_SIDE_RATIO)
                close()
            }
        drawPath(path, color = StatusWarning, style = Stroke(width = SHIELD_STROKE_DP.dp.toPx()))
        drawLine(
            color = StatusWarning,
            start = Offset(size.width * SHIELD_CHECK_LEFT_RATIO, size.height * SHIELD_CHECK_MID_Y_RATIO),
            end = Offset(size.width * SHIELD_CHECK_MID_X_RATIO, size.height * SHIELD_CHECK_BOTTOM_RATIO),
            strokeWidth = SHIELD_STROKE_DP.dp.toPx(),
        )
        drawLine(
            color = StatusWarning,
            start = Offset(size.width * SHIELD_CHECK_MID_X_RATIO, size.height * SHIELD_CHECK_BOTTOM_RATIO),
            end = Offset(size.width * SHIELD_CHECK_RIGHT_RATIO, size.height * SHIELD_CHECK_TOP_RATIO),
            strokeWidth = SHIELD_STROKE_DP.dp.toPx(),
        )
    }
}

private const val AVATAR_DP = 48
private const val SWITCHER_BADGE_DP = 28

/** The header row's split: the shop's name gets the larger share, the status chip the smaller. */
private const val TITLE_WEIGHT = 1.4f
private const val TRAILING_WEIGHT = 1f
private const val CHEVRON_DP = 18
private const val CHEVRON_STROKE_DP = 2

/*
 * The chevron path, as fractions of its own box: the tip, the shoulder just behind it, and where
 * the two arms end. One set of ratios draws both directions — the axes swap.
 */
private const val CHEVRON_TIP = 0.28f
private const val CHEVRON_TIP_OFF = 0.66f
private const val CHEVRON_ARM = 0.24f
private const val CHEVRON_MID = 0.50f

private const val EMPTY_MARK_DP = 88
private const val EMPTY_GLYPH_DP = 40
private const val EMPTY_GLYPH_STROKE_DP = 2
private const val EMPTY_GLYPH_INSET_DP = 4
private const val EMPTY_GLYPH_CORNER_DP = 4
private const val EMPTY_LINE_START_RATIO = 0.30f
private const val EMPTY_LINE_STEP_RATIO = 0.20f
private const val EMPTY_LINE_LEFT_RATIO = 0.30f
private const val EMPTY_LINE_RIGHT_RATIO = 0.70f
private const val BADGE_DP = 40
private const val BADGE_ALPHA = 0.35f
private const val SHIELD_DP = 22
private const val SHIELD_STROKE_DP = 2
private const val SHIELD_RIGHT_RATIO = 0.85f
private const val SHIELD_LEFT_RATIO = 0.15f
private const val SHIELD_TOP_SIDE_RATIO = 0.18f
private const val SHIELD_LOWER_RIGHT_RATIO = 0.78f
private const val SHIELD_LOWER_LEFT_RATIO = 0.22f
private const val SHIELD_LOWER_SIDE_RATIO = 0.62f
private const val SHIELD_CHECK_LEFT_RATIO = 0.33f
private const val SHIELD_CHECK_MID_X_RATIO = 0.46f
private const val SHIELD_CHECK_RIGHT_RATIO = 0.70f
private const val SHIELD_CHECK_TOP_RATIO = 0.38f
private const val SHIELD_CHECK_MID_Y_RATIO = 0.52f
private const val SHIELD_CHECK_BOTTOM_RATIO = 0.66f
private const val HERO_SP = 48
private const val HERO_LINE_SP = 56
private const val LARGE_SP = 30
private const val LARGE_LINE_SP = 38

@Preview(showBackground = true)
@Composable
private fun EmptyStatePreview() {
    LedgerTheme {
        EmptyState(
            title = stringResource(R.string.home_empty_title),
            body = stringResource(R.string.home_empty_body),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun NudgeCardPreview() {
    LedgerTheme {
        NudgeCard(
            title = stringResource(R.string.settings_secure_title),
            body = stringResource(R.string.settings_secure_body),
            onClick = {},
            modifier = Modifier.padding(16.dp),
        )
    }
}

/**
 * Amounts at all three sizes, in both directions.
 *
 * No customer names anywhere in these previews: `docs/CONVENTIONS.md` extends invariant 11 to Compose
 * previews, and sample names are exactly how user-visible strings written in Kotlin get in.
 */
@Preview(showBackground = true)
@Composable
private fun AmountPreview() {
    LedgerTheme {
        Column(Modifier.padding(16.dp)) {
            AmountText(paise = 1_425_000, size = AmountSize.HERO, tone = AmountTone.RECEIVABLE)
            AmountText(paise = 180_000, size = AmountSize.LARGE, tone = AmountTone.PAYABLE)
            AmountText(paise = 0, size = AmountSize.ROW, tone = AmountTone.NEUTRAL)
        }
    }
}
