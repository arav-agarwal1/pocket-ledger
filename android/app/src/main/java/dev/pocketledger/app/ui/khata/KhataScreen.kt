package dev.pocketledger.app.ui.khata

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import dev.pocketledger.app.R
import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.sync.SyncStatus
import dev.pocketledger.app.domain.CustomerSort
import dev.pocketledger.app.domain.ShopTotals
import dev.pocketledger.app.domain.isSettled
import dev.pocketledger.app.ui.components.AmountSize
import dev.pocketledger.app.ui.components.AmountText
import dev.pocketledger.app.ui.components.AmountTone
import dev.pocketledger.app.ui.components.AvatarCircle
import dev.pocketledger.app.ui.components.BottomActionBar
import dev.pocketledger.app.ui.components.ClockWarningBanner
import dev.pocketledger.app.ui.components.EmptyState
import dev.pocketledger.app.ui.components.LedgerHeader
import dev.pocketledger.app.ui.components.NudgeCard
import dev.pocketledger.app.ui.components.OWNER_AVATAR_DP
import dev.pocketledger.app.ui.components.OwnerAvatar
import dev.pocketledger.app.ui.components.PrimaryCta
import dev.pocketledger.app.ui.components.SyncChip
import dev.pocketledger.app.ui.format.dateText
import dev.pocketledger.app.ui.sync.SyncViewModel
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.Neutral100
import dev.pocketledger.app.ui.theme.Neutral200
import dev.pocketledger.app.ui.theme.StatusInformation
import dev.pocketledger.app.ui.theme.SurfaceInformation
import dev.pocketledger.app.ui.theme.SurfacePayable
import dev.pocketledger.app.ui.theme.SurfaceReceivable
import dev.pocketledger.app.ui.theme.TextDisabled
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.theme.TextPrimary
import dev.pocketledger.app.ui.tips.TipStep
import dev.pocketledger.app.ui.tips.tipAnchor
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

/**
 * P7 — the home screen, and the one the merchant opens several times a day.
 *
 * §6.3: *"Each visit is: glance at the two totals in the header, find a customer by scrolling or
 * searching, add an entry, close. Nothing else should compete for attention on that path."*
 *
 * Four of P7's design rules are structural here rather than stylistic, and each is load-bearing:
 *
 * - **Header is fixed; only lists scroll.** The totals and the search field live in
 *   [LedgerHeader], outside the `LazyColumn`. *"Totals and search must never be scrolled away."*
 * - **Customers sort by amount outstanding, descending.** That is SQL, in `CustomerDao` — the
 *   question is always "who owes me most", never "who is alphabetically first".
 * - **Settled customers stay visible, dimmed, sorted last.** Disappearing records destroy trust in
 *   a ledger, and a settled customer is the one most likely to take udhaar again tomorrow.
 * - **One prominent button.** `home_add_customer`, pinned above the nav bar.
 */
@Composable
fun KhataScreen(
    onCustomerClick: (String) -> Unit,
    onAddCustomer: () -> Unit,
    onOpenProfile: () -> Unit,
    onSecureKhata: () -> Unit,
    onEditShop: (String) -> Unit,
    onAddShop: () -> Unit,
    onOpenDeletedCustomers: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: KhataViewModel = hiltViewModel(),
    syncViewModel: SyncViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val customers = viewModel.customers.collectAsLazyPagingItems()
    val nudge by viewModel.nudge.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val syncStatus by syncViewModel.status.collectAsStateWithLifecycle()
    val clockWarning by syncViewModel.clockWarningVisible.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshNudge() }
    KhataContent(
        state = state,
        customers = customers,
        nudgeVisible = nudge != null,
        query = query,
        syncStatus = syncStatus,
        clockWarning = clockWarning,
        onDismissClockWarning = syncViewModel::dismissClockWarning,
        onQueryChange = viewModel::onQueryChange,
        onSortChange = viewModel::setSort,
        onCustomerClick = onCustomerClick,
        onAddCustomer = onAddCustomer,
        onOpenProfile = onOpenProfile,
        onAcceptNudge = {
            viewModel.acceptNudge()
            onSecureKhata()
        },
        onDismissNudge = viewModel::dismissNudge,
        onSwitchShop = viewModel::switchShop,
        onEditShop = onEditShop,
        onAddShop = onAddShop,
        onOpenDeletedCustomers = onOpenDeletedCustomers,
        modifier = modifier,
    )
}

@Composable
internal fun KhataContent(
    state: KhataState,
    customers: LazyPagingItems<CustomerBalanceRow>,
    nudgeVisible: Boolean,
    query: String,
    syncStatus: SyncStatus,
    clockWarning: Boolean,
    onDismissClockWarning: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSortChange: (CustomerSort) -> Unit,
    onCustomerClick: (String) -> Unit,
    onAddCustomer: () -> Unit,
    onOpenProfile: () -> Unit,
    onAcceptNudge: () -> Unit,
    onDismissNudge: () -> Unit,
    onSwitchShop: (String) -> Unit,
    onEditShop: (String) -> Unit,
    onAddShop: () -> Unit,
    onOpenDeletedCustomers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var shopListOpen by remember { mutableStateOf(false) }
    val switchDescription = stringResource(R.string.cd_switch_shop)
    Column(modifier.fillMaxSize()) {
        LedgerHeader(
            // §12b spotlights the shop name, so the anchor rides the title itself rather than the
            // whole header — the hole has to sit on what the tip is talking about.
            titleModifier = Modifier.tipAnchor(TipStep.SHOP),
            // §4.2 creates the shop with an empty name and P2 fills it in. Between the two the
            // app's own name stands in rather than a literal written here (invariant 11).
            title = state.shopName.ifBlank { stringResource(R.string.app_name) },
            // Always the way into P3's switcher, and always drawn with the chevron that says so.
            // It used to appear only above two shops, which hid it from the merchant on his way to
            // the second one: the switcher was where he would have added it from, and the shop he
            // had was the only thing that could tell him the switcher existed.
            titleOnClick = { shopListOpen = true },
            titleContentDescription = switchDescription,
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // §6: the chip is the whole of what the merchant is ever told about sync.
                    //
                    // Weighted so it is measured *after* the avatar, with whatever the avatar
                    // leaves. Unweighted, a `Row` measures it first and it takes the width its
                    // longest label wants — and `backup_offline` is a four-word sentence — so the
                    // avatar's fixed 48 dp was coerced into the few pixels left over and rendered
                    // as a vertical sliver of the merchant's own photograph. The chip already
                    // documents itself as the half that gives way when the row runs short; this
                    // is what makes that true against the circle as well as against the shop name.
                    SyncChip(syncStatus, Modifier.weight(1f, fill = false))
                    ProfileAvatar(
                        ownerName = state.ownerName,
                        ownerPhoto = state.ownerPhoto,
                        onClick = onOpenProfile,
                        modifier = Modifier.tipAnchor(TipStep.PROFILE),
                    )
                }
            },
        ) {
            // P7: the totals appear once there is something to total. An empty khata showing
            // ₹0 and ₹0 teaches the merchant nothing and takes the space the empty state needs.
            if (state.hasCustomers) {
                ShopTotalsRow(state.totals)
                Spacer(Modifier.height(12.dp))
            }
            SearchField(
                query = query,
                onQueryChange = onQueryChange,
                modifier = Modifier.tipAnchor(TipStep.SEARCH),
            )
            // §7.7. Only where there is a list to order and no search narrowing it — a merchant
            // who has typed a name is not choosing between orderings, and search results keep P7's
            // regardless. An empty `sortOptions` is the flag being off, and the control is then
            // absent rather than dimmed (§12).
            if (state.sortOptions.isNotEmpty() && state.hasCustomers && !state.isSearching) {
                Spacer(Modifier.height(10.dp))
                SortControl(
                    sort = state.sort,
                    options = state.sortOptions,
                    onSortChange = onSortChange,
                )
            }
        }

        if (clockWarning) {
            ClockWarningBanner(onDismiss = onDismissClockWarning, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        }

        if (nudgeVisible && !state.isSearching) {
            NudgeCard(
                title = stringResource(R.string.settings_secure_title),
                body = stringResource(R.string.settings_secure_body),
                onClick = onAcceptNudge,
                onDismiss = onDismissNudge,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loading || customers.loadState.refresh is LoadState.Loading -> Unit

                customers.itemCount == 0 ->
                    EmptyState(
                        title = stringResource(if (state.isSearching) R.string.home_search_empty_title else R.string.home_empty_title),
                        body = stringResource(if (state.isSearching) R.string.home_search_empty_body else R.string.home_empty_body),
                        modifier = Modifier.align(Alignment.Center),
                    )

                else ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            count = customers.itemCount,
                            key = customers.itemKey { it.id },
                        ) { index ->
                            customers[index]?.let { customer ->
                                CustomerRow(
                                    customer = customer,
                                    today = state.today,
                                    onClick = { onCustomerClick(customer.id) },
                                )
                            }
                        }
                    }
            }
        }

        if (state.hasDeletedCustomers) {
            TextButton(
                onClick = onOpenDeletedCustomers,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.customer_deleted_history),
                    color = TextMuted,
                )
            }
        }

        BottomActionBar {
            PrimaryCta(
                text = stringResource(R.string.home_add_customer),
                onClick = onAddCustomer,
                modifier = Modifier.tipAnchor(TipStep.ADD_CUSTOMER),
            )
        }
    }

    if (shopListOpen) {
        ShopSwitcherDialog(
            shops = state.shops,
            activeShopId = state.shopId,
            onDismiss = { shopListOpen = false },
            onSwitch = { shopId ->
                shopListOpen = false
                onSwitchShop(shopId)
            },
            onEdit = { shopId ->
                shopListOpen = false
                onEditShop(shopId)
            },
            onAddShop = {
                shopListOpen = false
                onAddShop()
            },
        )
    }
}

/**
 * P3's shops, from the header that names the one he is looking at.
 *
 * The active row is named, every other row is one tap away, and edit never changes the selection.
 * `settings_add_shop` closes the loop: a merchant with one shop opens this and finds the way to his
 * second, which is the only reason he would have opened it.
 */
@Composable
internal fun ShopSwitcherDialog(
    shops: List<ShopEntity>,
    activeShopId: String?,
    onDismiss: () -> Unit,
    onSwitch: (String) -> Unit,
    onEdit: (String) -> Unit,
    onAddShop: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shop_switch_title)) },
        text = {
            Column {
                shops.forEach { shop ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSwitch(shop.id) }
                                .heightIn(min = LedgerVisualTokens.MinTouchTarget)
                                .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = shop.name.ifBlank { stringResource(R.string.app_name) },
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (shop.id == activeShopId) {
                                Text(
                                    text = stringResource(R.string.shop_active_label),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextMuted,
                                )
                            }
                        }
                        TextButton(
                            onClick = { onEdit(shop.id) },
                            modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
                        ) {
                            Text(stringResource(R.string.common_edit), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
                TextButton(
                    onClick = onAddShop,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = LedgerVisualTokens.MinTouchTarget),
                ) {
                    Text(
                        text = stringResource(R.string.settings_add_shop),
                        style = MaterialTheme.typography.titleMedium,
                        color = StatusInformation,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
            ) {
                Text(stringResource(R.string.common_close), style = MaterialTheme.typography.titleMedium)
            }
        },
    )
}

/**
 * §7.2's two figures, never netted. *"Receivable is the sum of positive customer balances; payable
 * is the absolute sum of negative ones. Never net them into one figure."*
 *
 * Two tinted cards rather than two lines of text, because P7 makes the amount the largest element
 * on any screen it appears on and these are the two the merchant came to read.
 */
@Composable
private fun ShopTotalsRow(totals: ShopTotals) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TotalCard(
            labelRes = R.string.home_receivable,
            paise = totals.receivablePaise,
            tone = AmountTone.RECEIVABLE,
            background = SurfaceReceivable,
            modifier = Modifier.weight(1f),
        )
        TotalCard(
            labelRes = R.string.home_payable,
            paise = totals.payablePaise,
            tone = AmountTone.PAYABLE,
            background = SurfacePayable,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TotalCard(
    labelRes: Int,
    paise: Long,
    tone: AmountTone,
    background: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = background,
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.bodyMedium,
                color = tone.color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            AmountText(paise = paise, tone = tone, size = AmountSize.LARGE)
        }
    }
}

/**
 * §7.7's ordering, as one row the merchant reads rather than a control he has to open.
 *
 * A menu behind an icon would be P8's mistake made again — *"merchants reach 50–200 customers
 * within weeks; an icon is a barrier for this segment"* — and the ordering of the list is exactly
 * the thing a merchant needs to know *without* tapping anything, because it is what explains why
 * the name he is looking for is not where he expected it.
 *
 * So the current ordering is named on the row, and tapping it opens the choice. P5 holds: the chip
 * is neutral when it shows the default and tinted when the merchant has changed it, and amber is
 * not used — this is a state, not an action.
 */
@Composable
private fun SortControl(
    sort: CustomerSort,
    options: List<CustomerSort>,
    onSortChange: (CustomerSort) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val chosen = sort != CustomerSort.DEFAULT
    val description = stringResource(R.string.cd_sort)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            onClick = { open = true },
            shape = RoundedCornerShape(20.dp),
            color = if (chosen) SurfaceInformation else Neutral100,
            modifier =
                Modifier
                    .heightIn(min = LedgerVisualTokens.MinTouchTarget)
                    .semantics { contentDescription = description },
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.home_sort_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
                Text(
                    text = stringResource(sort.labelRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (chosen) StatusInformation else TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Chevron(tint = if (chosen) StatusInformation else TextMuted)
            }
        }
    }

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.home_sort_title)) },
            text = {
                Column {
                    options.forEach { option ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        open = false
                                        onSortChange(option)
                                    }.heightIn(min = LedgerVisualTokens.MinTouchTarget)
                                    .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(option.labelRes()),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (option == sort) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (option == sort) StatusInformation else TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { open = false },
                    modifier = Modifier.heightIn(min = LedgerVisualTokens.MinTouchTarget),
                ) {
                    Text(stringResource(R.string.common_close), style = MaterialTheme.typography.titleMedium)
                }
            },
        )
    }
}

/** A small code-native chevron, so the chip reads as something that opens. */
@Composable
private fun Chevron(tint: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(10.dp)) {
        val stroke = 1.6.dp.toPx()
        drawLine(
            color = tint,
            start = Offset(size.width * 0.2f, size.height * 0.35f),
            end = Offset(size.width * 0.5f, size.height * 0.68f),
            strokeWidth = stroke,
        )
        drawLine(
            color = tint,
            start = Offset(size.width * 0.5f, size.height * 0.68f),
            end = Offset(size.width * 0.8f, size.height * 0.35f),
            strokeWidth = stroke,
        )
    }
}

/** Every ordering's label is a shipped key — invariant 11, including the ones only a menu shows. */
@Composable
private fun CustomerSort.labelRes(): Int =
    when (this) {
        CustomerSort.OUTSTANDING -> R.string.home_sort_outstanding
        CustomerSort.NAME -> R.string.home_sort_name
        CustomerSort.RECENT_ACTIVITY -> R.string.home_sort_recent_activity
        CustomerSort.OLDEST_ACTIVITY -> R.string.home_sort_oldest_activity
        CustomerSort.NEWEST -> R.string.home_sort_newest
    }

/** P7: search is always visible, never behind an icon. §7.6 debounces it at 200 ms in the view model. */
@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.cd_search)
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        shape = RoundedCornerShape(LedgerVisualTokens.FieldRadius),
        placeholder = { Text(stringResource(R.string.home_search_hint), color = TextMuted) },
        leadingIcon = { SearchMark() },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        colors =
            androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = Neutral100,
                focusedContainerColor = Neutral100,
                unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
            ),
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
    )
}

/** Quiet, code-native search mark so the always-visible field reads as a control at a glance. */
@Composable
private fun SearchMark() {
    Canvas(Modifier.size(20.dp)) {
        val stroke = Stroke(width = 2.dp.toPx())
        val radius = size.minDimension * 0.30f
        val centre = Offset(size.width * 0.43f, size.height * 0.43f)
        drawCircle(color = TextMuted, radius = radius, center = centre, style = stroke)
        drawLine(
            color = TextMuted,
            start = Offset(size.width * 0.65f, size.height * 0.65f),
            end = Offset(size.width * 0.88f, size.height * 0.88f),
            strokeWidth = 2.dp.toPx(),
        )
    }
}

/**
 * One customer.
 *
 * The last-activity date under the name is what P7's list is scanned with alongside the amount —
 * "who owes me most, and how long has it been". §7.2's settled case is the dimmed name, the dimmed
 * avatar and `home_settled` where the amount would be: the row stays, which is the point.
 */
@Composable
private fun CustomerRow(
    customer: CustomerBalanceRow,
    today: LocalDate,
    onClick: () -> Unit,
) {
    val settled = isSettled(customer.balancePaise)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(LedgerVisualTokens.CardRadius),
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, Neutral200),
        shadowElevation = LedgerVisualTokens.CardElevation,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AvatarCircle(name = customer.name, balancePaise = customer.balancePaise)
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = customer.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (settled) TextDisabled else TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // The date of the last thing that happened on this account: his last entry, or the
                // day he was added when he has none. See `CustomerBalanceRow.lastActivityDate`.
                customer.lastActivityDate?.let { date ->
                    Text(
                        text = dateText(date, today),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (settled) TextDisabled else TextMuted,
                    )
                }
            }
            if (settled) {
                Text(
                    text = stringResource(R.string.home_settled),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDisabled,
                )
            } else {
                AmountText(
                    paise = customer.balancePaise,
                    tone = if (customer.balancePaise > 0) AmountTone.RECEIVABLE else AmountTone.PAYABLE,
                )
            }
        }
    }
}

/**
 * P7's top-right circle: the merchant himself, and the only way to the settings that are about him.
 *
 * The shop's settings are a tab, because they are part of running the shop and he goes there often.
 * His own — his name, his photo, his number, his language, his account — are behind his own face and
 * nowhere else, so a merchant looking for "where do I change my number" has one place to look and a
 * merchant looking for "where do I rename my shop" is not walked through them.
 */
@Composable
private fun ProfileAvatar(
    ownerName: String?,
    ownerPhoto: ImageBitmap?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.cd_profile)
    Box(
        modifier
            .size(PROFILE_AVATAR_DP.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            // `cd_profile` — *"Open your profile"* — and not `cd_owner_avatar`, because here the
            // circle is the way in rather than a picture of him. [OwnerAvatar] labels itself for
            // the screens where it is only his face, and the outer node wins on this one.
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        OwnerAvatar(photo = ownerPhoto, ownerName = ownerName, size = PROFILE_AVATAR_DP)
    }
}

/** [LedgerVisualTokens.MinTouchTarget]. It was 44 dp, which is under the floor. */
private const val PROFILE_AVATAR_DP = OWNER_AVATAR_DP

/**
 * Only the states that need no invented copy are previewed.
 *
 * `docs/CONVENTIONS.md` extends invariant 11 to Compose previews, and a preview populated with
 * customers needs names — user-visible strings written in Kotlin. Sample data is exactly how those
 * get in, and "it is only a preview" is how they stay. The populated list is verified on a device.
 */
@Preview(showBackground = true)
@Composable
private fun KhataEmptyPreview() {
    LedgerTheme {
        val customers = MutableStateFlow(PagingData.empty<CustomerBalanceRow>()).collectAsLazyPagingItems()
        KhataContent(
            state = KhataState(loading = false),
            customers = customers,
            nudgeVisible = false,
            query = "",
            syncStatus = SyncStatus.SYNCED,
            clockWarning = false,
            onDismissClockWarning = {},
            onQueryChange = {},
            onSortChange = {},
            onCustomerClick = {},
            onAddCustomer = {},
            onOpenProfile = {},
            onAcceptNudge = {},
            onDismissNudge = {},
            onSwitchShop = {},
            onEditShop = {},
            onAddShop = {},
            onOpenDeletedCustomers = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun KhataSearchEmptyPreview() {
    LedgerTheme {
        val customers = MutableStateFlow(PagingData.empty<CustomerBalanceRow>()).collectAsLazyPagingItems()
        KhataContent(
            state = KhataState(loading = false, isSearching = true, hasCustomers = true),
            customers = customers,
            nudgeVisible = false,
            query = "",
            syncStatus = SyncStatus.PENDING,
            clockWarning = false,
            onDismissClockWarning = {},
            onQueryChange = {},
            onSortChange = {},
            onCustomerClick = {},
            onAddCustomer = {},
            onOpenProfile = {},
            onAcceptNudge = {},
            onDismissNudge = {},
            onSwitchShop = {},
            onEditShop = {},
            onAddShop = {},
            onOpenDeletedCustomers = {},
        )
    }
}

/** §7.5's notice, on the screen it appears on. Both strings are shipped keys. */
@Preview(showBackground = true)
@Composable
private fun KhataClockWarningPreview() {
    LedgerTheme {
        val customers = MutableStateFlow(PagingData.empty<CustomerBalanceRow>()).collectAsLazyPagingItems()
        KhataContent(
            state = KhataState(loading = false, hasCustomers = true),
            customers = customers,
            nudgeVisible = true,
            query = "",
            syncStatus = SyncStatus.OFFLINE,
            clockWarning = true,
            onDismissClockWarning = {},
            onQueryChange = {},
            onSortChange = {},
            onCustomerClick = {},
            onAddCustomer = {},
            onOpenProfile = {},
            onAcceptNudge = {},
            onDismissNudge = {},
            onSwitchShop = {},
            onEditShop = {},
            onAddShop = {},
            onOpenDeletedCustomers = {},
        )
    }
}
