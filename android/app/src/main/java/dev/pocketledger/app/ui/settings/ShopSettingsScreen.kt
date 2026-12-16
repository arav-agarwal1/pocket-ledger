package dev.pocketledger.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.domain.AppLocale
import dev.pocketledger.app.ui.components.LedgerHeader
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.StatusInformation

/**
 * The shop's settings, on the third tab.
 *
 * P15 was one settings screen holding two unrelated things: how the shop is set up, and who the
 * merchant is. They are split now, and this is the half that belongs on a tab — a merchant renames
 * his shop, adds its photos or opens a second one while he is working, and he does it often enough
 * for it to be one tap from the ledger. The half about *him* — his number, his name, his language,
 * his account — sits behind his own face in the khata header and is reached from nowhere else.
 *
 * Switching between shops is not here. It is the header's chevron on the khata screen, next to the
 * name of the shop being switched away from, which is where a merchant looks for it.
 */
@Composable
fun ShopSettingsScreen(
    onEditShop: () -> Unit,
    onAddShop: () -> Unit,
    onShopPhotos: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ShopSettingsContent(
        state = state,
        onEditShop = onEditShop,
        onAddShop = onAddShop,
        onShopPhotos = onShopPhotos,
        modifier = modifier,
    )
}

@Composable
internal fun ShopSettingsContent(
    state: SettingsState,
    onEditShop: () -> Unit,
    onAddShop: () -> Unit,
    onShopPhotos: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        LedgerHeader(title = stringResource(R.string.settings_shop_title))

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            SectionHeader(R.string.settings_group_shop)
            SettingsGroup {
                SettingsRow(
                    label = state.shopName.ifBlank { stringResource(R.string.shop_edit_title) },
                    onClick = onEditShop,
                )
                SettingsRow(label = stringResource(R.string.settings_shop_photos), onClick = onShopPhotos)
                SettingsRow(
                    label = stringResource(R.string.settings_add_shop),
                    labelColor = StatusInformation,
                    onClick = onAddShop,
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ShopSettingsPreview() {
    LedgerTheme {
        ShopSettingsContent(
            state = SettingsState(locale = AppLocale.ENGLISH),
            onEditShop = {},
            onAddShop = {},
            onShopPhotos = {},
        )
    }
}
