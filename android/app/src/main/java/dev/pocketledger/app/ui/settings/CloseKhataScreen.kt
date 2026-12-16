package dev.pocketledger.app.ui.settings

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.data.identity.ClosureOutcome
import dev.pocketledger.app.data.identity.ClosureReason
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.components.SecondaryCta
import dev.pocketledger.app.ui.components.ShareNotice
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.TextBody
import dev.pocketledger.app.ui.theme.TextMuted

/**
 * §15's closure request — a form, not a confirmation.
 *
 * The screen it replaces required the merchant to type his shop name exactly, and that existed for
 * one reason: the action was irreversible. It no longer is. **Nothing is destroyed by pressing
 * send**, here or on the server or afterwards; the request goes to a person who reads it. A wall
 * built for an irreversible action has no business standing in front of a reversible one, and a
 * merchant who cannot spell his own shop name the way he typed it during onboarding — in a script
 * he may not read well — was being refused by a spelling test rather than protected by it.
 *
 * What replaces it is a question worth asking: *why*. That is the one thing about this decision
 * no operator can reconstruct afterwards, and it is required for exactly that reason.
 *
 * §15.1's export sits **above** the send button and is offered rather than required, unchanged.
 * §11.2 makes the copy a right rather than a courtesy, but requiring it would be a second wall.
 *
 * `closure_body` tells the merchant what actually happens: signed out here, request sent, records
 * safe while it is reviewed. That is the whole of it, and it is true.
 */
@Composable
fun CloseKhataScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CloseKhataViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = stringResource(R.string.closure_title), onBack = onBack)

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.closure_body),
                style = MaterialTheme.typography.bodyLarge,
                color = TextBody,
            )

            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.closure_reason_prompt),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))
            ReasonList(selected = state.reason, onSelect = viewModel::selectReason)

            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = state.note,
                onValueChange = viewModel::updateNote,
                placeholder = {
                    Text(stringResource(R.string.closure_note_hint), color = TextMuted)
                },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(24.dp))
            ShareNotice(outcome = shareState.outcome, onDismiss = viewModel::dismissShareNotice)
            SecondaryCta(
                text =
                    stringResource(
                        if (shareState.preparing) {
                            R.string.backup_export_preparing
                        } else {
                            R.string.delete_account_export_first
                        },
                    ),
                onClick = viewModel::exportFirst,
                enabled = !shareState.preparing,
            )

            Spacer(Modifier.height(24.dp))
            // Not a `PrimaryCta`. P4 allows one prominent button per screen and the amber gradient
            // is this product's "yes, do the thing you came for" — closing a khata is not the thing
            // this app should look most inviting about.
            TextButton(
                onClick = viewModel::submit,
                enabled = state.canSubmit,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.closure_submit),
                    style = MaterialTheme.typography.titleMedium,
                    color = StatusError,
                )
            }

            state.failure?.let { failure ->
                Spacer(Modifier.height(12.dp))
                Text(
                    text =
                        stringResource(
                            // §15 needs the server, and the two failures say different things:
                            // one is "try again where there is signal", the other is "our fault".
                            if (failure == ClosureOutcome.NO_NETWORK) {
                                R.string.error_no_internet
                            } else {
                                R.string.closure_error
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = StatusError,
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (state.sent) {
        AlertDialog(
            // Not dismissable by tapping outside: there is nothing behind this screen any more —
            // the mirror is empty and the token is gone — and the only way on is a cold start.
            onDismissRequest = {},
            text = { Text(stringResource(R.string.closure_done)) },
            confirmButton = {
                TextButton(onClick = {
                    // §15.3's *"returns to bootstrap"*. Recreating the activity re-runs §4.4 from
                    // the top with no token and no rows, which mints a fresh khata exactly as a
                    // first launch would — rather than trying to unwind a navigation stack whose
                    // every screen is now reading an empty database.
                    (context as? Activity)?.recreate()
                }) { Text(stringResource(R.string.common_done)) }
            },
        )
    }
}

/**
 * §15's five reasons, single choice, required.
 *
 * `selectableGroup` plus `Role.RadioButton` is what makes this one control to a screen reader
 * rather than five unrelated switches, and the whole row is the target — a 20dp radio dot is not a
 * tap target on a phone used with a thumb in a shop.
 */
@Composable
private fun ReasonList(
    selected: ClosureReason?,
    onSelect: (ClosureReason) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        ClosureReason.entries.forEach { reason ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = reason == selected,
                            role = Role.RadioButton,
                            onClick = { onSelect(reason) },
                        ).padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = reason == selected, onClick = null)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(reason.labelRes),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CloseKhataPreview() {
    LedgerTheme {
        Column {
            ScreenHeader(title = stringResource(R.string.closure_title), onBack = {})
            Text(
                text = stringResource(R.string.closure_body),
                style = MaterialTheme.typography.bodyLarge,
                color = TextBody,
                modifier = Modifier.padding(20.dp),
            )
            Column(Modifier.padding(horizontal = 20.dp)) {
                ReasonList(selected = ClosureReason.NOT_USING, onSelect = {})
            }
        }
    }
}
