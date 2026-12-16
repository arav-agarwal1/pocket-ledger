package dev.pocketledger.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.components.TertiaryAction
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.StatusError
import dev.pocketledger.app.ui.theme.TextMuted

/**
 * P11's `shop_edit_title` and `settings_add_shop`, on one form.
 *
 * Both write the same two fields through the same `upsert_shop` op; the only difference is whether
 * the row already exists. §3.4 names that sync op as the sole v1 transport: the id is a
 * client-generated UUID, so creating a shop is an upsert of a row the server has not seen, exactly
 * as creating a customer is.
 *
 * Adding a shop makes it active. A merchant who has just named his second shop is looking at it.
 */
@Composable
fun ShopFormScreen(
    onDone: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ShopFormViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(if (state.isEdit) R.string.shop_edit_title else R.string.shop_add_title),
            onBack = onCancel,
        )
        Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(
                value = state.name,
                onValueChange = { viewModel.onNameChange(it.take(SHOP_NAME_MAX_LENGTH)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = { Text(stringResource(R.string.shop_setup_name_hint), color = TextMuted) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
                isError = state.error != null,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = state.city,
                onValueChange = { viewModel.onCityChange(it.take(CITY_MAX_LENGTH)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = { Text(stringResource(R.string.shop_setup_city_hint), color = TextMuted) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            state.error?.let {
                Spacer(Modifier.height(10.dp))
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = StatusError)
            }
        }
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                PrimaryCta(text = stringResource(R.string.common_save), onClick = { viewModel.save(onDone) })
                TertiaryAction(
                    text = stringResource(R.string.common_cancel),
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** §2's `shop.name VARCHAR(120)` and `shop.city VARCHAR(80)`. */
private const val SHOP_NAME_MAX_LENGTH = 120
private const val CITY_MAX_LENGTH = 80

@Preview(showBackground = true)
@Composable
private fun ShopFormPreview() {
    LedgerTheme { ShopFormScreen(onDone = {}, onCancel = {}) }
}
