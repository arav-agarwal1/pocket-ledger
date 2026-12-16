package dev.pocketledger.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.BuildConfig
import dev.pocketledger.app.R
import dev.pocketledger.app.data.sync.SyncStatus
import dev.pocketledger.app.domain.AppLocale
import dev.pocketledger.app.platform.navigation.openInAppBrowser
import dev.pocketledger.app.ui.components.NudgeCard
import dev.pocketledger.app.ui.components.OwnerAvatar
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.onboarding.labelRes
import dev.pocketledger.app.ui.sync.SyncViewModel
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.StatusSuccess
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * P15's other half — the merchant himself, reached only by tapping his own face in the khata header.
 *
 * **It is not a tab and it is not reachable from one.** The shop's settings are something he does
 * while working; his number, his name, his language and his account are things he sets once and
 * looks for by thinking "me", so they live behind the one control on the screen that *is* him. That
 * also keeps the tab from being a drawer of everything, which is what it had become.
 *
 * §13's settings banner leads the screen — *"Always visible in settings; not rate-limited"* — and
 * stops permanently once `phone_verified_at` is set, which is the one nudge rule phase 7 implements.
 *
 * Being a pushed destination rather than a tab, it carries a back button, like every other screen
 * that is not one of the three.
 */
@Composable
fun ProfileSettingsScreen(
    onBack: () -> Unit,
    onAddNumber: () -> Unit,
    onChangeNumber: () -> Unit,
    onOwnerPhoto: () -> Unit,
    onBackup: () -> Unit,
    onExport: () -> Unit,
    onRefer: () -> Unit,
    onCloseKhata: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
    syncViewModel: SyncViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val syncStatus by syncViewModel.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val helpUrl = stringResource(R.string.settings_help_url)
    val privacyPolicyUrl = stringResource(R.string.settings_privacy_policy_url)
    val termsUrl = stringResource(R.string.settings_terms_url)

    var editingOwnerName by remember { mutableStateOf(false) }

    ProfileSettingsContent(
        state = state,
        syncStatus = syncStatus,
        onBack = onBack,
        onSecureKhata = { if (state.hasVerifiedNumber) onChangeNumber() else onAddNumber() },
        onEditOwnerName = { editingOwnerName = true },
        onToggleLanguage = viewModel::toggleLocale,
        onAnalyticsChanged = viewModel::setAnalyticsEnabled,
        onOwnerPhoto = onOwnerPhoto,
        onBackup = onBackup,
        onExport = onExport,
        onRefer = onRefer,
        // All three open in a Custom Tab over the app rather than handing the merchant to a
        // browser he then has to navigate back out of.
        onHelp = { context.openInAppBrowser(helpUrl) },
        onPrivacyPolicy = { context.openInAppBrowser(privacyPolicyUrl) },
        onTerms = { context.openInAppBrowser(termsUrl) },
        onCloseKhata = onCloseKhata,
        modifier = modifier,
    )

    if (editingOwnerName) {
        OwnerNameDialog(
            current = state.ownerName.orEmpty(),
            onDismiss = { editingOwnerName = false },
            onSave = {
                viewModel.setOwnerName(it)
                editingOwnerName = false
            },
        )
    }
}

@Composable
internal fun ProfileSettingsContent(
    state: SettingsState,
    syncStatus: SyncStatus,
    onBack: () -> Unit,
    onSecureKhata: () -> Unit,
    onEditOwnerName: () -> Unit,
    onToggleLanguage: () -> Unit,
    onAnalyticsChanged: (Boolean) -> Unit,
    onOwnerPhoto: () -> Unit,
    onBackup: () -> Unit,
    onExport: () -> Unit,
    onRefer: () -> Unit,
    onHelp: () -> Unit,
    onPrivacyPolicy: () -> Unit,
    onTerms: () -> Unit,
    onCloseKhata: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(R.string.settings_profile_title),
            onBack = onBack,
            // He arrived here by tapping his own face in the khata header, and this is the screen
            // that is *about* him — the circle following him in is what makes that legible. It is
            // not a control: there is nowhere for it to lead from the screen it would lead to.
            actions = { OwnerAvatar(photo = state.ownerPhoto, ownerName = state.ownerName) },
        )

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(16.dp))

            if (state.hasVerifiedNumber) {
                // §13: the engine disables permanently once the number is verified. What is left is
                // a statement of fact and a way to change the number, never another ask.
                SettingsRow(
                    label = stringResource(R.string.settings_secure_done),
                    value = state.phoneE164,
                    valueColor = StatusSuccess,
                    onClick = onSecureKhata,
                )
            } else {
                NudgeCard(
                    title = stringResource(R.string.settings_secure_title),
                    // P9: "your khata comes with you to your next phone", never "back up your data".
                    body = stringResource(R.string.settings_secure_body),
                    onClick = onSecureKhata,
                )
            }

            SectionHeader(R.string.settings_group_app)
            SettingsGroup {
                SettingsRow(
                    label = stringResource(R.string.settings_owner_name),
                    value = state.ownerName,
                    onClick = onEditOwnerName,
                )
                SettingsRow(label = stringResource(R.string.settings_owner_photo), onClick = onOwnerPhoto)
                // §12a: absent when the operator offers only one language. See
                // `SettingsState.availableLocales` — there is nothing to switch to, and a row that
                // names the only language available reads as a control rather than as a label.
                if (state.availableLocales.size > 1) {
                    SettingsRow(
                        label = stringResource(R.string.settings_language),
                        value = stringResource(state.locale.labelRes()),
                        onClick = onToggleLanguage,
                    )
                }
                AnalyticsSwitchRow(
                    enabled = state.analyticsEnabled,
                    onEnabledChange = onAnalyticsChanged,
                )
                SettingsRow(
                    label = stringResource(R.string.settings_data_backup),
                    // §6: the chip's three states, said in words on the row that is about them.
                    value = stringResource(syncStatus.labelRes()),
                    onClick = onBackup,
                )
                // §8.3, on a row of its own.
                //
                // The export has always been reachable — through "Data and backup", and again
                // above the closure form — but never *named* anywhere a merchant looks for it. A
                // row about sync state is where you go to find out whether your khata is safe, not
                // where you go to get a copy of it, and §15.1's copy sits inside the screen for
                // deleting the account, which is a place nobody opens on purpose to export. §11.2
                // makes the copy a right rather than a courtesy, and a right you have to find
                // behind two other intentions is one in name.
                SettingsRow(
                    label = stringResource(R.string.backup_export),
                    onClick = onExport,
                )
                SettingsRow(
                    label = stringResource(R.string.settings_refer),
                    value = state.referralCode,
                    onClick = onRefer,
                )
            }

            SectionHeader(R.string.settings_group_other)
            SettingsGroup {
                SettingsRow(
                    label = stringResource(R.string.settings_help),
                    // §12's gate reads this same value. `versionName` is semver and is what /config
                    // compares against — never a literal written here.
                    value = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                    onClick = onHelp,
                )
                SettingsRow(
                    label = stringResource(R.string.settings_privacy_policy),
                    onClick = onPrivacyPolicy,
                )
                SettingsRow(
                    label = stringResource(R.string.settings_terms),
                    onClick = onTerms,
                )
            }

            // §12's `account_closure_enabled`. Absent rather than dimmed when the flag is off —
            // see `SettingsState.closureEnabled` for why this one row breaks the dimming idiom.
            if (state.closureEnabled) {
                Spacer(Modifier.height(24.dp))
                SettingsGroup {
                    SettingsRow(
                        label = stringResource(R.string.settings_delete_account),
                        labelColor = StatusError,
                        onClick = onCloseKhata,
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun AnalyticsSwitchRow(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(
                    value = enabled,
                    role = Role.Switch,
                    onValueChange = onEnabledChange,
                ).heightIn(min = LedgerVisualTokens.MinTouchTarget)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_analytics),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_analytics_body),
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = null,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** P11's `settings_owner_name`. One field; the write goes through the outbox like every other. */
@Composable
private fun OwnerNameDialog(
    current: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var value by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_owner_name)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.take(OWNER_NAME_MAX_LENGTH) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.customer_name_hint), color = TextMuted) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(value) },
                modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
            ) { Text(stringResource(R.string.common_save), style = MaterialTheme.typography.titleMedium) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
            ) { Text(stringResource(R.string.common_cancel), style = MaterialTheme.typography.titleMedium) }
        },
    )
}

/** §2's `account.owner_name VARCHAR(120)`. */
private const val OWNER_NAME_MAX_LENGTH = 120

@Preview(showBackground = true)
@Composable
private fun ProfileUnverifiedPreview() {
    LedgerTheme {
        ProfileSettingsContent(
            state = SettingsState(locale = AppLocale.ENGLISH),
            syncStatus = SyncStatus.SYNCED,
            onBack = {},
            onSecureKhata = {},
            onEditOwnerName = {},
            onToggleLanguage = {},
            onAnalyticsChanged = {},
            onOwnerPhoto = {},
            onBackup = {},
            onExport = {},
            onRefer = {},
            onHelp = {},
            onPrivacyPolicy = {},
            onTerms = {},
            onCloseKhata = {},
        )
    }
}

/** Once verified, §13's nudge is replaced by a statement and stops asking permanently. */
@Preview(showBackground = true)
@Composable
private fun ProfileVerifiedPreview() {
    LedgerTheme {
        ProfileSettingsContent(
            state = SettingsState(hasVerifiedNumber = true, locale = AppLocale.ENGLISH),
            syncStatus = SyncStatus.OFFLINE,
            onBack = {},
            onSecureKhata = {},
            onEditOwnerName = {},
            onToggleLanguage = {},
            onAnalyticsChanged = {},
            onOwnerPhoto = {},
            onBackup = {},
            onExport = {},
            onRefer = {},
            onHelp = {},
            onPrivacyPolicy = {},
            onTerms = {},
            onCloseKhata = {},
        )
    }
}
