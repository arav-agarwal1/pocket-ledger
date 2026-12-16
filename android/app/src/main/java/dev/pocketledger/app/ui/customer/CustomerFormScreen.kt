package dev.pocketledger.app.ui.customer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.DuplicateMatch
import dev.pocketledger.app.domain.CUSTOMER_NAME_MAX_LENGTH
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.components.TertiaryAction
import dev.pocketledger.app.ui.form.DateField
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral300
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import java.time.LocalDate

/**
 * `customer_new_title` / `customer_edit_title`.
 *
 * §4 of the product spec is the constraint here as much as on the entry screen: *"Every extra field
 * on that screen costs activation."* A customer needs a name and nothing else — the number is
 * optional and has its own sheet (P15, §6.4), and the opening balance is offered once, on creation,
 * because that is the moment a merchant is carrying a paper book across.
 *
 * The opening balance is not shown when editing: §7.5 allows **at most one** `opening_balance` per
 * customer, so a second pass over this form must not offer a second one.
 */
@Composable
fun CustomerFormScreen(
    onSaved: (String) -> Unit,
    /**
     * §7.8's "open existing" — go to the customer this one collided with.
     *
     * Deliberately **not** defaulted to [onSaved]. They look interchangeable and are not: the edit
     * route's `onSaved` ignores the id and simply pops, which is right after a save and would
     * silently turn "open Ramesh" into "go back" here.
     */
    onOpenCustomer: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CustomerFormViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CustomerFormContent(
        state = state,
        today = viewModel.today,
        onNameChange = viewModel::onNameChange,
        onPhoneChange = viewModel::onPhoneChange,
        onOpeningBalanceChange = viewModel::onOpeningBalanceChange,
        onOpeningDateChange = viewModel::onOpeningDateChange,
        onSave = { viewModel.save(onSaved) },
        onCancel = onCancel,
        modifier = modifier,
    )

    state.duplicate?.let { duplicate ->
        DuplicateCustomerDialog(
            duplicate = duplicate,
            canOverrule = state.canOverrule,
            onDismiss = viewModel::dismissDuplicate,
            onOpenExisting = { viewModel.openDuplicate(onOpenCustomer) },
            onSaveAnyway = { viewModel.saveAnyway(onSaved) },
        )
    }
}

/**
 * §7.8's prompt, and the one place its asymmetry is visible to a merchant.
 *
 * A **name** clash offers "save anyway", because two people genuinely called Ramesh Kumar walk into
 * the same shop and a hard block would trap the merchant with nothing to do but invent a spelling.
 * A **number** clash does not, because one phone number is one person: a second customer holding it
 * is always the merchant losing track of the first, and there is no version of that he wants.
 *
 * "Open existing" is the option that actually helps, and it is offered in both cases — a merchant
 * who has forgotten he already added someone came here to reach that customer, not to be told off.
 */
@Composable
private fun DuplicateCustomerDialog(
    duplicate: DuplicateMatch,
    canOverrule: Boolean,
    onDismiss: () -> Unit,
    onOpenExisting: () -> Unit,
    onSaveAnyway: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (canOverrule) {
                        R.string.customer_duplicate_name_title
                    } else {
                        R.string.customer_duplicate_phone_title
                    },
                ),
            )
        },
        text = {
            Text(
                text =
                    if (canOverrule) {
                        stringResource(R.string.customer_duplicate_name_body, duplicate.customerName)
                    } else {
                        // Never built by concatenation — Hindi word order differs, so both the
                        // name and the number are placeholders in one sentence.
                        stringResource(
                            R.string.customer_duplicate_phone_body,
                            duplicate.customerName,
                            duplicate.matchedValue.orEmpty(),
                        )
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = TextBody,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onOpenExisting,
                modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
            ) {
                Text(
                    stringResource(R.string.customer_duplicate_open, duplicate.customerName),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.common_cancel), style = MaterialTheme.typography.titleMedium)
                }
                if (canOverrule) {
                    TextButton(
                        onClick = onSaveAnyway,
                        modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
                    ) {
                        Text(
                            stringResource(R.string.customer_duplicate_save_anyway),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun CustomerFormContent(
    state: CustomerFormState,
    today: LocalDate,
    onNameChange: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onOpeningBalanceChange: (String) -> Unit,
    onOpeningDateChange: (LocalDate) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(if (state.isEdit) R.string.customer_edit_title else R.string.customer_new_title),
            onBack = onCancel,
        )

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(
                value = state.name,
                // §2's `customer.name VARCHAR(120)`. Enforced in the view model now, which is
                // also what trims it before it is written — a field can only cap what is typed
                // into it, and `AddPhoneSheet` fills this one from the contact picker.
                onValueChange = onNameChange,
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = { Text(stringResource(R.string.customer_name_hint), color = TextMuted) },
                keyboardOptions =
                    KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                isError = state.error != null,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                // §5 is India-only in v1, so the country code is a fixed label beside the field and
                // is never something the merchant types or the app concatenates into a number.
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Neutral300),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Text(
                        text = stringResource(R.string.add_phone_country_code),
                        style = MaterialTheme.typography.titleMedium,
                        color = TextBody,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                    )
                }
                Spacer(Modifier.height(0.dp))
                OutlinedTextField(
                    value = state.phoneNational,
                    onValueChange = onPhoneChange,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions =
                        KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                    placeholder = { Text(stringResource(R.string.customer_phone_hint), color = TextMuted) },
                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
                )
            }

            if (!state.isEdit) {
                Spacer(Modifier.height(24.dp))
                Text(
                    text = stringResource(R.string.customer_opening_balance),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.customer_opening_balance_help),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = state.openingBalance,
                    onValueChange = onOpeningBalanceChange,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions =
                        KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    placeholder = { Text(stringResource(R.string.entry_amount_hint), color = TextMuted) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Neutral300),
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    DateField(
                        label = stringResource(R.string.customer_opening_balance_date),
                        date = state.openingDate,
                        today = today,
                        onDateChange = onOpeningDateChange,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            state.error?.let {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = StatusError)
            }
            Spacer(Modifier.height(24.dp))
        }

        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            PrimaryCta(
                text = stringResource(R.string.common_save),
                onClick = onSave,
                // D4: a second tap during the write is a second customer. The view model refuses it
                // outright; this is so the merchant can see that it will.
                enabled = !state.isSaving,
            )
            TertiaryAction(
                text = stringResource(R.string.common_cancel),
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CustomerFormPreview() {
    LedgerTheme {
        CustomerFormContent(
            state = CustomerFormState(),
            today = LocalDate.EPOCH,
            onNameChange = {},
            onPhoneChange = {},
            onOpeningBalanceChange = {},
            onOpeningDateChange = {},
            onSave = {},
            onCancel = {},
        )
    }
}

/** Editing: no opening-balance block, because §7.5 allows at most one per customer. */
@Preview(showBackground = true)
@Composable
private fun CustomerEditPreview() {
    LedgerTheme {
        CustomerFormContent(
            state = CustomerFormState(isEdit = true),
            today = LocalDate.EPOCH,
            onNameChange = {},
            onPhoneChange = {},
            onOpeningBalanceChange = {},
            onOpeningDateChange = {},
            onSave = {},
            onCancel = {},
        )
    }
}
