package dev.pocketledger.app.ui.otp

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.data.identity.ConflictChoice
import dev.pocketledger.app.data.identity.ConflictSummaries
import dev.pocketledger.app.data.identity.KhataSummary
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.ui.components.BackButton
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.TertiaryAction
import dev.pocketledger.app.ui.format.dateText
import dev.pocketledger.app.ui.theme.Amber500
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral300
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextPrimary
import java.time.LocalDate

/*
 * `docs/SPEC.md` §5's screens, in the plain form phase 3 established and phase 5 repeated: real
 * layouts, real behaviour, shipped `strings.xml` keys, and no visual work. Phase 7 owns the styling,
 * the `en-XA` pass, and P15's "add phone is a bottom sheet, not a screen".
 *
 * Not one string is written in Kotlin (invariant 11), and nothing is composed by concatenation —
 * which is precisely why the conflict screen shows no summaries. See [ConflictScreen].
 */

@Composable
fun OtpFlowScreen(
    state: OtpUiState,
    onPhoneChanged: (String) -> Unit,
    onCodeChanged: (String) -> Unit,
    onSend: () -> Unit,
    onVerify: () -> Unit,
    onResend: () -> Unit,
    onEditNumber: () -> Unit,
    onResolve: (ConflictChoice) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    when (state.step) {
        OtpStep.PHONE_ENTRY ->
            PhoneEntryScreen(state, onPhoneChanged, onSend, modifier, onBack)

        OtpStep.CODE_ENTRY ->
            CodeEntryScreen(state, onCodeChanged, onVerify, onResend, onEditNumber, modifier, onBack)

        // No way out of either of these two. I11 requires an explicit choice between two khatas and
        // a back button would be a third, silent one; and by DONE the identity has already moved,
        // so there is nothing behind the screen to go back to.
        OtpStep.CONFLICT -> ConflictScreen(state, onResolve, modifier)
        OtpStep.DONE -> DoneScreen(state, onDone, modifier)
    }
}

/**
 * The number.
 *
 * On §4.4's SIGN_IN_TO_RESTORE the heading is `restore_signin_title` and the body is
 * `restore_signin_body`, which takes the last four digits directly — §4.3's `phone_masked` is
 * exactly those four digits and is never sliced here.
 */
@Composable
private fun PhoneEntryScreen(
    state: OtpUiState,
    onPhoneChanged: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    OtpSurface(modifier, onBack) {
        Heading(
            title =
                when (state.flow) {
                    OtpFlow.SIGN_IN_TO_RESTORE -> R.string.restore_signin_title
                    OtpFlow.CHANGE_NUMBER_OLD, OtpFlow.CHANGE_NUMBER_NEW -> R.string.otp_change_title
                    OtpFlow.ADD_NUMBER -> R.string.otp_phone_title
                },
        )

        Text(
            text =
                when {
                    state.flow == OtpFlow.SIGN_IN_TO_RESTORE && state.expectedLastFour != null ->
                        stringResource(R.string.restore_signin_body, state.expectedLastFour)

                    state.flow == OtpFlow.CHANGE_NUMBER_OLD || state.flow == OtpFlow.CHANGE_NUMBER_NEW ->
                        stringResource(R.string.otp_change_body)

                    else -> stringResource(R.string.otp_phone_body)
                },
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
        )
        Spacer(Modifier.height(24.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            // A label the merchant reads, not a value the app builds a number out of — `toE164`
            // prepends the country code, and this never enters the string that goes on the wire.
            Text(
                text = stringResource(R.string.add_phone_country_code),
                style = MaterialTheme.typography.bodyLarge,
                color = TextBody,
            )
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = state.phoneInput,
                onValueChange = onPhoneChanged,
                placeholder = { Text(stringResource(R.string.add_phone_hint)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Message(state)
        Spacer(Modifier.height(24.dp))
        PrimaryCta(text = stringResource(R.string.otp_send), onClick = onSend, enabled = !state.inFlight)
    }
}

/** The code. `otp_code_body` names the number it went to. */
@Composable
private fun CodeEntryScreen(
    state: OtpUiState,
    onCodeChanged: (String) -> Unit,
    onVerify: () -> Unit,
    onResend: () -> Unit,
    onEditNumber: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    OtpSurface(modifier, onBack) {
        Heading(R.string.otp_code_title)
        Text(
            // The number the merchant typed, going back to him. Data, not copy.
            text = stringResource(R.string.otp_code_body, state.challenge?.phoneE164.orEmpty()),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
        )
        Spacer(Modifier.height(24.dp))

        OtpCodeBoxes(value = state.codeInput, onValueChange = onCodeChanged)

        Message(state)
        Spacer(Modifier.height(24.dp))
        PrimaryCta(
            text = stringResource(R.string.otp_verify),
            onClick = onVerify,
            enabled = !state.inFlight && state.codeInput.length == OTP_CODE_LENGTH,
        )

        // §5's 30-second cooldown, counted down and then offered.
        TertiaryAction(
            text =
                if (state.resendInSeconds > 0) {
                    pluralStringResource(
                        R.plurals.otp_resend_in,
                        state.resendInSeconds,
                        state.resendInSeconds,
                    )
                } else {
                    stringResource(R.string.otp_resend)
                },
            onClick = onResend,
            enabled = !state.inFlight && state.resendInSeconds == 0,
            modifier = Modifier.fillMaxWidth(),
        )

        TertiaryAction(
            text = stringResource(R.string.otp_change_number),
            onClick = onEditNumber,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * §5's six digits, as six boxes.
 *
 * One `BasicTextField` behind six drawn boxes, rather than six fields wired to each other. The code
 * is one value — the view model already holds it as one string, an SMS autofill arrives as one
 * string, and a merchant who mistypes the third digit expects backspace to walk back through the
 * code and not to fight six focus owners. Six real fields would need focus forwarding on every
 * keystroke, backwards forwarding on every delete, and paste handling that splits a value across
 * them; all of that exists here as `value.getOrNull(index)`.
 *
 * The field itself renders nothing: transparent text and a transparent cursor, with the boxes drawn
 * in its decoration. It still owns the keyboard, the IME action and the selection, so autofill and
 * the number pad behave exactly as they did when this was one `OutlinedTextField`.
 *
 * The keyboard opens on arrival. This screen exists to receive six digits and nothing else is on
 * it, so making the merchant tap the field first would be one tap asking him to confirm he meant to
 * be here.
 */
@Composable
private fun OtpCodeBoxes(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.cd_otp_code)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    BasicTextField(
        value = value,
        // The view model already filters to digits and caps at six; this keeps the boxes honest
        // even when the value arrives from somewhere else, such as an autofilled SMS.
        onValueChange = { onValueChange(it.filter(Char::isDigit).take(OTP_CODE_LENGTH)) },
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done,
            ),
        singleLine = true,
        textStyle = TextStyle(color = Color.Transparent),
        cursorBrush = SolidColor(Color.Transparent),
        modifier =
            modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                // One field to a screen reader, not six unlabelled boxes: the boxes are how the
                // code is drawn, and the thing being asked for is the code.
                .semantics { contentDescription = description },
        decorationBox = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OTP_BOX_GAP_DP.dp),
            ) {
                repeat(OTP_CODE_LENGTH) { index ->
                    OtpDigitBox(
                        digit = value.getOrNull(index),
                        // The box the next digit lands in. Past the last one nothing is next, so a
                        // full code highlights none of them rather than parking a marker on the six.
                        isNext = index == value.length,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
    )
}

/** One digit, or the empty box waiting for it. */
@Composable
private fun OtpDigitBox(
    digit: Char?,
    isNext: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        color = MaterialTheme.colorScheme.background,
        // Amber marks where the next digit goes, which is the app asking for a tap-equivalent and
        // therefore an action (P5). A box already holding a digit is data and stays neutral.
        border = BorderStroke(if (isNext) 2.dp else 1.dp, if (isNext) Amber500 else Neutral300),
        modifier = modifier.height(OTP_BOX_HEIGHT_DP.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            // Western Arabic numerals in both locales, and the digit is the merchant's own input
            // rather than copy — nothing here comes from Kotlin.
            digit?.let {
                Text(
                    text = it.toString(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                )
            }
        }
    }
}

/**
 * §5's sign-in collision — I11's *"client MUST present an explicit choice. Never merge silently."*
 *
 * **Both summaries render in full**, which is the point of the screen: the merchant is choosing
 * between two khatas and these four fields are the only things that tell them apart. Until the
 * 2026-07-28 copy decision the two strings carried one placeholder between four values and the
 * screen showed neither summary; they now take four ordered placeholders each and nothing is
 * composed in Kotlin.
 *
 * The summaries are unmasked, unlike the probe's block. I7 masks because a probe is answered to
 * whoever is holding the handset; here the caller has proved possession of the number on one account
 * and holds a live token on the other, so both khatas are his.
 */
@Composable
private fun ConflictScreen(
    state: OtpUiState,
    onResolve: (ConflictChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    OtpSurface(modifier) {
        Heading(R.string.restore_conflict_title)
        Text(
            text = stringResource(R.string.restore_conflict_body),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
        )

        state.summaries?.let { summaries ->
            Spacer(Modifier.height(16.dp))
            SummaryLine(R.string.restore_conflict_this_summary, summaries.local)
            Spacer(Modifier.height(8.dp))
            SummaryLine(R.string.restore_conflict_old_summary, summaries.existing)
        }

        Message(state)
        Spacer(Modifier.height(24.dp))

        PrimaryCta(
            text = stringResource(R.string.restore_conflict_keep_old),
            onClick = { onResolve(ConflictChoice.KEEP_OLD) },
            enabled = !state.inFlight,
        )
        TertiaryAction(
            text = stringResource(R.string.restore_conflict_keep_this),
            onClick = { onResolve(ConflictChoice.KEEP_THIS) },
            enabled = !state.inFlight,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * One khata, in one sentence the translator owns.
 *
 * §5's four fields go into the four ordered placeholders: shop name, customer count (already
 * pluralised through `plural_customers`, which is itself a translated resource), receivable, and
 * last-used date. `restore_found_body` has had exactly this shape since phase 5.
 *
 * `total_outstanding_paise` is the **receivable** — §7.2 forbids netting it against the payable —
 * and it goes through [Money], like every other rupee value in the app.
 */
@Composable
private fun SummaryLine(
    templateRes: Int,
    summary: KhataSummary,
) {
    Text(
        text =
            stringResource(
                templateRes,
                summary.shopName,
                pluralStringResource(R.plurals.plural_customers, summary.customerCount, summary.customerCount),
                Money.format(summary.outstandingPaise),
                lastUsedText(summary.lastUsedDate),
            ),
        style = MaterialTheme.typography.bodyMedium,
        color = TextBody,
    )
}

/**
 * §5's `last_used_date`, a bare `yyyy-MM-dd` (§14) that the contract allows to be absent.
 *
 * An unparseable or missing date falls back to the shipped `common_loading`, which is the same
 * fallback `RestorePromptScreen` has used since phase 5 — there is no "unknown date" string, and
 * inventing one for a case that needs a device row to have never been stamped is not worth a key.
 */
@Composable
private fun lastUsedText(isoDate: String?): String {
    val parsed = isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    return if (parsed == null) stringResource(R.string.common_loading) else dateText(parsed, LocalDate.now())
}

@Composable
private fun DoneScreen(
    state: OtpUiState,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OtpSurface(modifier) {
        Heading(state.message ?: R.string.otp_verified)
        Spacer(Modifier.height(24.dp))
        PrimaryCta(text = stringResource(R.string.common_done), onClick = onDone)
    }
}

@Composable
private fun Heading(
    title: Int,
    modifier: Modifier = Modifier,
) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleLarge,
        color = TextBody,
        modifier = modifier,
    )
    Spacer(Modifier.height(8.dp))
}

/** Whatever the flow last had to say, as a resource id. Never a composed sentence. */
@Composable
private fun Message(state: OtpUiState) {
    val message = state.message ?: return
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(message),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun OtpSurface(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            // Above the centred block rather than in it: a merchant who opened this from settings
            // and changed his mind should not have to find the way out among the fields.
            onBack?.let {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp)) {
                    BackButton(onBack = it)
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.Center,
                content = content,
            )
        }
    }
}

/** §5: 6 digits, numeric. One box each. */
private const val OTP_CODE_LENGTH = 6

/**
 * Tall enough to be tapped, and the boxes take their width from the row rather than a fixed dp —
 * six fixed boxes plus five gaps overflow a 320 dp handset at any size worth reading.
 */
private const val OTP_BOX_HEIGHT_DP = 56
private const val OTP_BOX_GAP_DP = 8

@Preview(showBackground = true)
@Composable
private fun PhoneEntryPreview() {
    LedgerTheme {
        OtpFlowScreen(
            state = OtpUiState(flow = OtpFlow.ADD_NUMBER, phoneInput = "98765 43210"),
            onPhoneChanged = {},
            onCodeChanged = {},
            onSend = {},
            onVerify = {},
            onResend = {},
            onEditNumber = {},
            onResolve = {},
            onDone = {},
        )
    }
}

/** §4.4's SIGN_IN_TO_RESTORE, where the ending is already known. */
@Preview(showBackground = true)
@Composable
private fun SignInToRestorePreview() {
    LedgerTheme {
        OtpFlowScreen(
            state = OtpUiState(flow = OtpFlow.SIGN_IN_TO_RESTORE, expectedLastFour = "3210"),
            onPhoneChanged = {},
            onCodeChanged = {},
            onSend = {},
            onVerify = {},
            onResend = {},
            onEditNumber = {},
            onResolve = {},
            onDone = {},
        )
    }
}

/**
 * The conflict, with both summaries.
 *
 * The shop names are empty strings rather than sample names: `docs/CONVENTIONS.md` extends invariant
 * 11 to previews, and a plausible shop name here would be user-visible text written in Kotlin. What
 * the preview is for is the layout at four values per line, which the counts and amounts give.
 */
@Preview(showBackground = true)
@Composable
private fun ConflictPreview() {
    LedgerTheme {
        OtpFlowScreen(
            state =
                OtpUiState(
                    step = OtpStep.CONFLICT,
                    summaries =
                        ConflictSummaries(
                            existing = KhataSummary("", 23, 1_425_000, "2026-07-12"),
                            local = KhataSummary("", 4, 180_000, null),
                        ),
                ),
            onPhoneChanged = {},
            onCodeChanged = {},
            onSend = {},
            onVerify = {},
            onResend = {},
            onEditNumber = {},
            onResolve = {},
            onDone = {},
        )
    }
}
