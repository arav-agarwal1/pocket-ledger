package dev.pocketledger.app.ui.restore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.pocketledger.app.R
import dev.pocketledger.app.data.identity.BootstrapState
import dev.pocketledger.app.data.identity.MatchConfidence
import dev.pocketledger.app.ui.format.dateText
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.TextBody
import java.time.LocalDate

/*
 * `docs/SPEC.md` §4.4's three identity screens, in the plain form phase 3 established: real layouts,
 * real behaviour, shipped `strings.xml` keys, and no visual work — phase 7 owns the styling and the
 * `en-XA` pass.
 *
 * Not one string is written in Kotlin (invariant 11). The only text these compose from data is the
 * masked shop name, which is data the server sent, not copy.
 */

/**
 * §4.4's RESTORE_PROMPT — I6's *"never auto-restore on a device match, always prompt"* made visible.
 *
 * **[MatchConfidence] does exactly one thing here and nothing else** (§4.3): it decides which of the
 * two buttons is the filled one. `weak` puts "Start a new khata" first because a `weak` verdict is
 * most often a handset that changed hands, and the safer default belongs in front of its new owner.
 * It never bypasses OTP and it never restores anything on its own — the merchant taps, or nothing
 * happens.
 *
 * §4.3's masking rules bound what can appear: a customer count, a last-used date, and a shop name
 * with everything after the first word dotted out. Never a customer name, never an amount, never a
 * phone number in full (I7).
 */
@Composable
fun RestorePromptScreen(
    state: BootstrapState.RestorePrompt,
    onOpen: () -> Unit,
    onStartFresh: () -> Unit,
    startFreshEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    RestoreSurface(modifier) {
        Text(
            text = stringResource(R.string.restore_found_title),
            style = MaterialTheme.typography.titleLarge,
            color = TextBody,
        )
        Spacer(Modifier.height(8.dp))
        // Server data, not copy: the shop name with all but its first word replaced by dots.
        Text(
            text = state.shopNameMasked,
            style = MaterialTheme.typography.titleMedium,
            color = TextBody,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text =
                stringResource(
                    R.string.restore_found_body,
                    pluralStringResource(
                        R.plurals.plural_customers,
                        state.customerCount,
                        state.customerCount,
                    ),
                    lastUsedText(state.lastUsedDate),
                ),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
        )
        Spacer(Modifier.height(24.dp))

        val open = @Composable { primary: Boolean -> ChoiceButton(R.string.restore_open, primary, onOpen, true) }
        val fresh =
            @Composable { primary: Boolean ->
                ChoiceButton(R.string.restore_start_fresh, primary, onStartFresh, startFreshEnabled)
            }

        when (state.confidence) {
            MatchConfidence.STRONG -> {
                open(true)
                fresh(false)
            }

            MatchConfidence.WEAK -> {
                fresh(true)
                open(false)
            }
        }
    }
}

/**
 * §4.4's ACTIVE_ELSEWHERE, from `401 token_rotated`.
 *
 * I3's single active device is what makes conflict resolution unnecessary, and this screen is where
 * a merchant meets that rule. The reclaim is `POST /v1/session/claim` carrying the rotated token —
 * still his, still the credential — which rotates it back and deactivates the other handset.
 */
@Composable
fun ActiveElsewhereScreen(
    onBringHere: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RestoreSurface(modifier) {
        Text(
            text = stringResource(R.string.restore_active_elsewhere_title),
            style = MaterialTheme.typography.titleLarge,
            color = TextBody,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.restore_active_elsewhere_body),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
        )
        Spacer(Modifier.height(24.dp))
        ChoiceButton(R.string.restore_bring_here, primary = true, onClick = onBringHere, enabled = true)
    }
}

/**
 * §4.5's flap cap, from `429 rotation_flap`.
 *
 * Both ends of a ping-pong land here — the handset taking the token and the one taking it back —
 * which is the whole mechanism: the loop stops, and a person decides which phone this khata lives
 * on. There is no button, deliberately. `restore_too_many_body` says to wait, and a retry control
 * would be an invitation to do the thing the cap just refused.
 */
@Composable
fun TooManySwitchesScreen(modifier: Modifier = Modifier) {
    RestoreSurface(modifier) {
        Text(
            text = stringResource(R.string.restore_too_many_title),
            style = MaterialTheme.typography.titleLarge,
            color = TextBody,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.restore_too_many_body),
            style = MaterialTheme.typography.bodyMedium,
            color = TextBody,
        )
    }
}

@Composable
private fun ChoiceButton(
    labelRes: Int,
    primary: Boolean,
    onClick: () -> Unit,
    enabled: Boolean,
) {
    if (primary) {
        Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(labelRes))
        }
    } else {
        TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(labelRes))
        }
    }
}

/**
 * §4.3's `last_used_date`, which is a bare `yyyy-MM-dd` calendar date (§14) and can be absent on an
 * account whose device row was never stamped.
 *
 * An unparseable or missing date falls back to the shipped `common_loading` rather than a dash or an
 * empty gap — there is no "unknown date" string, and inventing one is a spec change.
 */
@Composable
private fun lastUsedText(isoDate: String?): String {
    val parsed = isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    return if (parsed == null) stringResource(R.string.common_loading) else dateText(parsed, LocalDate.now())
}

@Composable
private fun RestoreSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            content = content,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun RestorePromptStrongPreview() {
    LedgerTheme {
        RestorePromptScreen(
            state =
                BootstrapState.RestorePrompt(
                    confidence = MatchConfidence.STRONG,
                    shopNameMasked = "Sharma •••",
                    customerCount = 23,
                    lastUsedDate = "2026-07-12",
                ),
            onOpen = {},
            onStartFresh = {},
            startFreshEnabled = true,
        )
    }
}

/** The changed-hands case: "Start a new khata" is the filled button — §4.3. */
@Preview(showBackground = true)
@Composable
private fun RestorePromptWeakPreview() {
    LedgerTheme {
        RestorePromptScreen(
            state =
                BootstrapState.RestorePrompt(
                    confidence = MatchConfidence.WEAK,
                    shopNameMasked = "Sharma •••",
                    customerCount = 23,
                    lastUsedDate = "2026-07-12",
                ),
            onOpen = {},
            onStartFresh = {},
            startFreshEnabled = true,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ActiveElsewherePreview() {
    LedgerTheme { ActiveElsewhereScreen(onBringHere = {}) }
}

@Preview(showBackground = true)
@Composable
private fun TooManySwitchesPreview() {
    LedgerTheme { TooManySwitchesScreen() }
}
