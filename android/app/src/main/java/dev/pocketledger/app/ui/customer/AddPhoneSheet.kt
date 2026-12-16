package dev.pocketledger.app.ui.customer

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.CUSTOMER_NAME_MAX_LENGTH
import dev.pocketledger.app.domain.toE164
import dev.pocketledger.app.domain.toNationalDigits
import dev.pocketledger.app.platform.pickers.PickPhoneNumber
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.theme.Amber200
import dev.pocketledger.app.ui.theme.Neutral300
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.StatusInformation
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P15 — *"Add phone — bottom sheet, not a screen."*
 *
 * §6.4 draws the line this sheet sits on and it is worth restating, because confusing the two
 * numbers would be a serious bug: **this is the customer's number**, captured so the merchant can
 * send a statement or a reminder on WhatsApp. It is never verified and no OTP is involved. The
 * merchant's *own* number is the one with the OTP behind it, and it lives in settings.
 *
 * The contact picker is `ACTION_PICK` on the phone table — invariant 6 holds, no `READ_CONTACTS`,
 * and `customer_pick_no_permission` says so on the sheet in as many words: *"We only see the one
 * contact you pick."*
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPhoneSheet(
    customerName: String,
    existingPhoneE164: String?,
    onDismiss: () -> Unit,
    onSave: (name: String, phoneE164: String?, source: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var name by remember { mutableStateOf(customerName) }
    var digits by remember { mutableStateOf(toNationalDigits(existingPhoneE164)) }
    var showError by remember { mutableStateOf(false) }
    var phoneSource by remember { mutableStateOf("typed") }

    val pick =
        rememberLauncherForActivityResult(PickPhoneNumber()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val picked = withContext(Dispatchers.IO) { readContact(context, uri) }
                picked?.let { details ->
                    digits = toNationalDigits(toE164(details.number))
                    phoneSource = "contact_picker"
                    // The picked name fills an empty field and never overwrites one the merchant
                    // typed: he named this customer, and the phonebook's spelling is not his.
                    if (name.isBlank()) name = details.name.take(CUSTOMER_NAME_MAX_LENGTH)
                    showError = false
                }
            }
        }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text(
                text = stringResource(R.string.add_phone_title),
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.add_phone_body),
                style = MaterialTheme.typography.bodyMedium,
                color = TextBody,
            )
            Spacer(Modifier.height(20.dp))

            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(CUSTOMER_NAME_MAX_LENGTH) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = { Text(stringResource(R.string.customer_name_hint), color = TextMuted) },
                keyboardOptions =
                    KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // §5 is India-only in v1, so the country code is a fixed label beside the field and
                // is never something the merchant types or the app concatenates into a number.
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Neutral300),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Text(
                        text = stringResource(R.string.add_phone_country_code),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextBody,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                    )
                }
                OutlinedTextField(
                    value = digits,
                    onValueChange = {
                        digits = it.filter(Char::isDigit).take(NATIONAL_DIGITS)
                        phoneSource = "typed"
                        showError = false
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    placeholder = { Text(stringResource(R.string.add_phone_hint), color = TextMuted) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                    isError = showError,
                    modifier = Modifier.weight(1f),
                )
                ContactPickButton(onClick = { pick.launch(Unit) })
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.customer_pick_no_permission),
                style = MaterialTheme.typography.bodyMedium,
                color = StatusInformation,
            )

            if (showError) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.add_phone_error_invalid),
                    style = MaterialTheme.typography.bodyMedium,
                    color = StatusError,
                )
            }

            Spacer(Modifier.height(24.dp))
            PrimaryCta(
                text = stringResource(R.string.common_save),
                onClick = {
                    // An empty field clears the number, which is a real intention — a customer can
                    // give a wrong one. Anything else has to be a valid Indian mobile number.
                    if (digits.isBlank()) {
                        onSave(name, null, phoneSource)
                        return@PrimaryCta
                    }
                    val e164 = toE164(digits)
                    if (e164 == null) showError = true else onSave(name, e164, phoneSource)
                },
            )
        }
    }
}

/** `cd_pick_contact`. Amber: it is a thing to tap, and the only one on this row. */
@Composable
private fun ContactPickButton(onClick: () -> Unit) {
    val description = stringResource(R.string.cd_pick_contact)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Amber200,
        modifier = Modifier.size(CONTACT_BUTTON_DP.dp).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(CONTACT_GLYPH_DP.dp)) {
                // A head and shoulders. Drawn rather than set in a font that may not carry it.
                drawCircle(
                    color = TextPrimary,
                    radius = size.minDimension * HEAD_RADIUS_RATIO,
                    center =
                        Offset(size.width / 2, size.height * HEAD_CENTRE_RATIO),
                )
                drawArc(
                    color = TextPrimary,
                    startAngle = START_ANGLE,
                    sweepAngle = SWEEP_ANGLE,
                    useCenter = true,
                    topLeft =
                        Offset(0f, size.height * SHOULDER_TOP_RATIO),
                    size =
                        Size(size.width, size.height),
                )
            }
        }
    }
}

private suspend fun readContact(
    context: Context,
    uri: android.net.Uri,
) = PickPhoneNumber.read(context, uri)

/** §5's India-only rule: ten digits, and the country code is never typed. */
private const val NATIONAL_DIGITS = 10
private const val CONTACT_BUTTON_DP = 56
private const val CONTACT_GLYPH_DP = 22
private const val HEAD_RADIUS_RATIO = 0.22f
private const val HEAD_CENTRE_RATIO = 0.28f
private const val SHOULDER_TOP_RATIO = 0.58f
private const val START_ANGLE = 180f
private const val SWEEP_ANGLE = 180f
