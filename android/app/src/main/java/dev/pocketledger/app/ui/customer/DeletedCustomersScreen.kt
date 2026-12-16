package dev.pocketledger.app.ui.customer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import dev.pocketledger.app.R
import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import dev.pocketledger.app.ui.components.AmountText
import dev.pocketledger.app.ui.components.ScreenHeader
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary

/**
 * Deleted customers never reappear in the daily khata. This separate, reachable list preserves the
 * dispute trail and opens the same retained local ledger in read-only mode.
 */
@Composable
fun DeletedCustomersScreen(
    onCustomerClick: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DeletedCustomersViewModel = hiltViewModel(),
) {
    val customers = viewModel.customers.collectAsLazyPagingItems()
    DeletedCustomersContent(customers, onCustomerClick, onBack, modifier)
}

@Composable
internal fun DeletedCustomersContent(
    customers: LazyPagingItems<CustomerBalanceRow>,
    onCustomerClick: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title = stringResource(R.string.customer_deleted_history),
            onBack = onBack,
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                customers.loadState.refresh is LoadState.Loading -> Unit
                customers.itemCount == 0 -> Unit
                else ->
                    LazyColumn {
                        items(
                            count = customers.itemCount,
                            key = customers.itemKey { it.id },
                        ) { index ->
                            customers[index]?.let { customer ->
                                DeletedCustomerRow(customer) { onCustomerClick(customer.id) }
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                )
                            }
                        }
                    }
            }
        }
    }
}

@Composable
private fun DeletedCustomerRow(
    customer: CustomerBalanceRow,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = customer.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.customer_deleted_label),
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        }
        AmountText(paise = customer.balancePaise)
    }
}
