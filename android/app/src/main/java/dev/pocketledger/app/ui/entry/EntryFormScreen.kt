package dev.pocketledger.app.ui.entry

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.KeypadKey
import dev.pocketledger.app.domain.Money
import dev.pocketledger.app.domain.NOTE_MAX_LENGTH
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.platform.pickers.SpeakNote
import dev.pocketledger.app.ui.components.AmountKeypad
import dev.pocketledger.app.ui.components.AmountTone
import dev.pocketledger.app.ui.components.BottomActionBar
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.form.DateField
import dev.pocketledger.app.ui.theme.Amber200
import dev.pocketledger.app.ui.theme.BodyFamily
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral100
import dev.pocketledger.app.ui.theme.Neutral300
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.SurfacePayable
import dev.pocketledger.app.ui.theme.SurfaceReceivable
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import dev.pocketledger.app.ui.theme.ValueIncome
import dev.pocketledger.app.ui.theme.ValueLoss
import java.time.LocalDate

/**
 * P6 — the screen the whole product is measured on.
 *
 * §4 of the product spec: *"Write an udhaar entry in under five seconds"*, and *"Entry speed decides
 * whether the product lives. Tap customer, type amount, save. Every extra field on that screen costs
 * activation, which is why date and note are pre-filled and optional."*
 *
 * So: the amount is the largest thing on screen and is focused from the first frame, the keypad is
 * already open rather than waiting on a keyboard animation, the direction is two taps' worth of
 * decision at most, and the date arrives correct. Nothing here is required except the amount.
 */
@Composable
fun EntryFormScreen(
    onSaved: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EntryFormViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val speechAvailable = remember(context) { SpeakNote.isAvailable(context) }
    val speak =
        rememberLauncherForActivityResult(SpeakNote()) { spoken ->
            spoken?.let(viewModel::onNoteSpoken)
        }

    EntryFormContent(
        state = state,
        today = viewModel.today,
        speechAvailable = speechAvailable,
        onDirectionChange = viewModel::onDirectionChange,
        onKey = viewModel::onKey,
        onDateChange = viewModel::onDateChange,
        onNoteChange = viewModel::onNoteChange,
        onSpeakNote = { speak.launch(Unit) },
        onSave = { viewModel.save(onSaved) },
        onBack = onCancel,
        modifier = modifier,
    )
}

@Composable
internal fun EntryFormContent(
    state: EntryFormState,
    today: LocalDate,
    speechAvailable: Boolean,
    onDirectionChange: (Direction) -> Unit,
    onKey: (KeypadKey) -> Unit,
    onDateChange: (LocalDate) -> Unit,
    onNoteChange: (String) -> Unit,
    onSpeakNote: () -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            // The customer's name, which is data. The screen's own title is the amount below it.
            title =
                state.customerName.ifBlank {
                    stringResource(
                        if (state.isEdit) R.string.entry_edit_title else R.string.entry_new_title,
                    )
                },
            // "Cancel" rather than "Back": leaving this screen throws away a half-keyed amount, and
            // the word for that is not the word for stepping out of a list.
            backLabel = stringResource(R.string.common_cancel),
            onBack = onBack,
        )

        Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(20.dp))
            // P7: *"The amount is the largest element on any screen it appears on."* On this screen
            // it is the screen.
            // The tone the row will carry once this entry is in the ledger: money out of the shop
            // is red, money in is green. The screen the entry is made on and the screen it lands on
            // must not disagree about which colour it is.
            val tone = AmountTone.ofEntry(state.direction == Direction.GIVEN)
            Surface(
                shape = RoundedCornerShape(LedgerVisualTokens.HeroRadius),
                color = tone.surface,
                shadowElevation = LedgerVisualTokens.CardElevation,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = Money.formatTyped(state.amount),
                    style =
                        MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = BodyFamily,
                            fontSize = AMOUNT_SP.sp,
                            lineHeight = AMOUNT_LINE_SP.sp,
                        ),
                    fontWeight = FontWeight.Bold,
                    color = tone.color,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                )
            }
            Spacer(Modifier.height(20.dp))

            // P6: the direction is chosen first and is what makes the amount green or red.
            Surface(
                shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
                color = Neutral100,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DirectionChip(
                        labelRes = R.string.entry_gave_full,
                        selected = state.direction == Direction.GIVEN,
                        tone = AmountTone.ofEntry(given = true),
                        onClick = { onDirectionChange(Direction.GIVEN) },
                        modifier = Modifier.weight(1f),
                    )
                    DirectionChip(
                        labelRes = R.string.entry_got_full,
                        selected = state.direction == Direction.RECEIVED,
                        tone = AmountTone.ofEntry(given = false),
                        onClick = { onDirectionChange(Direction.RECEIVED) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            // Pre-filled with today (§4: "date and note are pre-filled and optional"). D8 allows
            // backdating; §7.5 blocks the future, and DateField will not offer it.
            FieldRow {
                DateField(
                    label = stringResource(R.string.entry_date),
                    date = state.entryDate,
                    today = today,
                    onDateChange = onDateChange,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(12.dp))

            NoteRow(
                note = state.note,
                speechAvailable = speechAvailable,
                onNoteChange = onNoteChange,
                onSpeakNote = onSpeakNote,
            )

            state.error?.let {
                Spacer(Modifier.height(10.dp))
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = StatusError)
            }

            Spacer(Modifier.height(16.dp))
            AmountKeypad(onKey = onKey)
        }

        BottomActionBar {
            PrimaryCta(
                text = stringResource(if (state.isSaving) R.string.backup_pending else R.string.entry_save),
                onClick = onSave,
                enabled = !state.isSaving,
            )
        }
    }
}

@Composable
private fun DirectionChip(
    labelRes: Int,
    selected: Boolean,
    tone: AmountTone,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        color = if (selected) tone.surface else MaterialTheme.colorScheme.background,
        border =
            BorderStroke(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) tone.color else Neutral300,
            ),
        modifier = modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) tone.color else TextMuted,
            textAlign = TextAlign.Center,
            // Horizontal inset as well as vertical. Without it the label is laid out edge to edge
            // inside the chip, and `entry_gave_full` under `en-XA` wrapped with its first line
            // running into the 2 dp border — the two chips share the row, so a label that needs
            // more than half of it has nowhere to go but through the outline.
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
        )
    }
}

@Composable
private fun FieldRow(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        border = BorderStroke(1.dp, Neutral300),
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) { content() }
    }
}

/**
 * D10's note, with the voice button beside it.
 *
 * `BasicTextField` rather than an `OutlinedTextField`: this row sits inside its own bordered
 * surface next to a button, and Material's field would draw a second border inside the first.
 *
 * The microphone is offered only where a recogniser exists, so [SpeakNote.isAvailable] is checked
 * at composition and the merchant never reaches a control the handset cannot fulfil.
 */
@Composable
private fun NoteRow(
    note: String,
    speechAvailable: Boolean,
    onNoteChange: (String) -> Unit,
    onSpeakNote: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        border = BorderStroke(1.dp, Neutral300),
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (note.isEmpty()) {
                    Text(
                        text = stringResource(R.string.entry_note_hint),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextMuted,
                    )
                }
                BasicTextField(
                    value = note,
                    // §7.5 and §2's `entry.note VARCHAR(160)`. Capped at the field: there is no
                    // string for "note too long", and D10 makes the note optional anyway.
                    //
                    // `take` rather than a length guard that drops the whole change. The guard was
                    // right for typing — the 161st keystroke does nothing — and wrong for pasting,
                    // where it silently discarded the entire note instead of the tail of it. A
                    // merchant pasting a line from WhatsApp saw the field stay empty.
                    onValueChange = { onNoteChange(it.take(NOTE_MAX_LENGTH)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleMedium.copy(color = TextPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (speechAvailable) {
                Spacer(Modifier.size(8.dp))
                VoiceButton(onClick = onSpeakNote)
            }
        }
    }
}

/** `cd_voice_input`. Amber, because it is a thing to tap — the one action colour on this row. */
@Composable
private fun VoiceButton(onClick: () -> Unit) {
    val description = stringResource(R.string.cd_voice_input)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Amber200,
        modifier = Modifier.size(VOICE_BUTTON_DP.dp).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(VOICE_GLYPH_DP.dp)) {
                // A capsule on a stand — a microphone, drawn rather than set in a font that may
                // not carry the glyph.
                val capsuleWidth = size.width * MIC_WIDTH_RATIO
                drawRoundRect(
                    color = TextPrimary,
                    topLeft =
                        Offset((size.width - capsuleWidth) / 2, 0f),
                    size =
                        Size(capsuleWidth, size.height * MIC_HEIGHT_RATIO),
                    cornerRadius =
                        CornerRadius(capsuleWidth / 2),
                )
                drawLine(
                    color = TextPrimary,
                    start =
                        Offset(size.width / 2, size.height * MIC_HEIGHT_RATIO),
                    end =
                        Offset(size.width / 2, size.height),
                    strokeWidth = MIC_STROKE,
                )
            }
        }
    }
}

private const val AMOUNT_SP = 48
private const val AMOUNT_LINE_SP = 56
private const val VOICE_BUTTON_DP = 40
private const val VOICE_GLYPH_DP = 18
private const val MIC_WIDTH_RATIO = 0.55f
private const val MIC_HEIGHT_RATIO = 0.72f
private const val MIC_STROKE = 4f

@Preview(showBackground = true)
@Composable
private fun EntryFormPreview() {
    LedgerTheme {
        EntryFormContent(
            state = EntryFormState(entryDate = LocalDate.EPOCH, amount = "250"),
            today = LocalDate.EPOCH,
            speechAvailable = true,
            onDirectionChange = {},
            onKey = {},
            onDateChange = {},
            onNoteChange = {},
            onSpeakNote = {},
            onSave = {},
            onBack = {},
        )
    }
}

/** The received side, and a device with no speech recogniser. */
@Preview(showBackground = true)
@Composable
private fun EntryFormReceivedPreview() {
    LedgerTheme {
        EntryFormContent(
            state = EntryFormState(entryDate = LocalDate.EPOCH, direction = Direction.RECEIVED, error = R.string.entry_error_zero),
            today = LocalDate.EPOCH,
            speechAvailable = false,
            onDirectionChange = {},
            onKey = {},
            onDateChange = {},
            onNoteChange = {},
            onSpeakNote = {},
            onSave = {},
            onBack = {},
        )
    }
}
