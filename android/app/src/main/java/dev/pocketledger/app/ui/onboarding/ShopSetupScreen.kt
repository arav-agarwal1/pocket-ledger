package dev.pocketledger.app.ui.onboarding

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.StatusInformation
import dev.pocketledger.app.ui.theme.SurfaceInformation
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * P2 — shop name, city optional, one CTA.
 *
 * §6.1: *"The account and the shop are created silently on our server the moment the shop name is
 * entered. The merchant is never told an account exists, because from his point of view one does
 * not — he just opened his khata."* Both already exist by the time this renders (§4.2 mints them at
 * `bootstrap/create`), so this is a rename and it never touches the network: the write lands in
 * SQLite and the outbox, and the merchant is in his khata whether or not he has signal.
 *
 * **There is no "fill it in later" here, and the mockup shows one.** The design
 * defines the empty shop name as the app's marker for *"not yet named"* and states that
 * `shop_setup_error_empty` forces a name before onboarding completes — a skip would leave the
 * marker in place and put an unnamed shop on the statements P2's own subtitle promises. This is a
 * deliberate divergence from the mockup.
 */
@Composable
fun ShopSetupScreen(
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val state by viewModel.shopSetup.collectAsStateWithLifecycle()
    ShopSetupContent(
        state = state,
        onNameChange = viewModel::onShopNameChange,
        onCityChange = viewModel::onCityChange,
        onSave = { viewModel.saveShop(onDone) },
        modifier = modifier,
    )
}

@Composable
private fun ShopSetupContent(
    state: ShopSetupState,
    onNameChange: (String) -> Unit,
    onCityChange: (String) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = LedgerVisualTokens.ScreenHorizontalPadding),
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
            ) {
                Spacer(Modifier.height(48.dp))
                Text(
                    text = stringResource(R.string.shop_setup_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = TextPrimary,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.shop_setup_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
                Spacer(Modifier.height(28.dp))

                OutlinedTextField(
                    value = state.name,
                    onValueChange = { onNameChange(it.take(SHOP_NAME_MAX_LENGTH)) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    // A hint, not a label: P2 shows the merchant an example of what belongs here.
                    placeholder = { Text(stringResource(R.string.shop_setup_name_hint), color = TextMuted) },
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Next,
                        ),
                    isError = state.error != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = state.city,
                    onValueChange = { onCityChange(it.take(CITY_MAX_LENGTH)) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    placeholder = { Text(stringResource(R.string.shop_setup_city_hint), color = TextMuted) },
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Done,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )

                state.error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = StatusError)
                }

                Spacer(Modifier.height(20.dp))
                // §11's obligation, said plainly and once. docs/ARCHITECTURE.md reserves the
                // information tint for exactly this: explanatory copy, not a warning.
                Surface(shape = RoundedCornerShape(14.dp), color = SurfaceInformation) {
                    Text(
                        text = stringResource(R.string.shop_setup_privacy),
                        style = MaterialTheme.typography.bodyMedium,
                        color = StatusInformation,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            PrimaryCta(
                text = stringResource(R.string.shop_setup_cta),
                onClick = onSave,
                enabled = !state.saving,
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

/** §2's `shop.name VARCHAR(120)` and `shop.city VARCHAR(80)`, enforced where the merchant types. */
private const val SHOP_NAME_MAX_LENGTH = 120
private const val CITY_MAX_LENGTH = 80

@Preview(showBackground = true)
@Composable
private fun ShopSetupPreview() {
    LedgerTheme {
        ShopSetupContent(state = ShopSetupState(), onNameChange = {}, onCityChange = {}, onSave = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun ShopSetupErrorPreview() {
    LedgerTheme {
        ShopSetupContent(
            state = ShopSetupState(error = R.string.shop_setup_error_empty),
            onNameChange = {},
            onCityChange = {},
            onSave = {},
        )
    }
}
