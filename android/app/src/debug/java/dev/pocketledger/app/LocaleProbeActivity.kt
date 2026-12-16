package dev.pocketledger.app

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.sync.SyncStatus
import dev.pocketledger.app.domain.CustomerSort
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.ui.customer.DeletedCustomersContent
import dev.pocketledger.app.ui.customer.EntryHistoryContent
import dev.pocketledger.app.ui.customer.EntryHistoryState
import dev.pocketledger.app.ui.customer.EntryRow
import dev.pocketledger.app.ui.khata.KhataContent
import dev.pocketledger.app.ui.khata.KhataState
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.tips.LocalTipAnchors
import dev.pocketledger.app.ui.tips.TipAnchors
import dev.pocketledger.app.ui.tips.TipStep
import dev.pocketledger.app.ui.tips.TipsOverlay
import dev.pocketledger.app.ui.tips.TipsState
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** Debug-only host whose Compose accessibility tree is inspected without Espresso input injection. */
class LocaleProbeActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra(MODE) ?: MODE_LOCALE
        setContent {
            LedgerTheme {
                when (mode) {
                    MODE_ONE_SHOP -> MultiShopProbe(includeSecond = false)
                    MODE_TWO_SHOPS -> MultiShopProbe(includeSecond = true)
                    MODE_DELETED_ENTRY ->
                        EntryRow(
                            entry = entry("deleted", 50_000, RecordStatus.DELETED),
                            today = TODAY,
                            onClick = {},
                        )
                    MODE_HISTORY -> HistoryProbe()
                    MODE_SORT -> SortProbe()
                    MODE_TIPS -> TipsProbe()
                    else -> {
                        val localized = forLanguage(intent.getStringExtra(LANGUAGE).orEmpty())
                        CompositionLocalProvider(LocalContext provides localized) {
                            Column {
                                Text(stringResource(R.string.settings_title))
                                Text(stringResource(R.string.home_empty_title))
                                Text(stringResource(R.string.error_generic))
                                Text(stringResource(R.string.cd_settings))
                            }
                        }
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun MultiShopProbe(includeSecond: Boolean) {
        val shops = if (includeSecond) listOf(FIRST_SHOP, SECOND_SHOP) else listOf(FIRST_SHOP)
        val customers = remember { MutableStateFlow(PagingData.empty<CustomerBalanceRow>()) }.collectAsLazyPagingItems()
        var selectedId by remember { mutableStateOf(FIRST_SHOP.id) }
        val selected = shops.first { it.id == selectedId }
        KhataContent(
            state =
                KhataState(
                    loading = false,
                    shopId = selected.id,
                    shopName = selected.name,
                    shops = shops,
                ),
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
            onSwitchShop = { selectedId = it },
            onEditShop = {},
            onAddShop = {},
            onOpenDeletedCustomers = {},
        )
    }

    /**
     * §7.7's sort control, on a khata with customers in it.
     *
     * `hasCustomers` matters: the control is drawn only where there is a list to order, so a probe
     * on an empty khata would assert against a screen the control is correctly absent from.
     */
    @androidx.compose.runtime.Composable
    private fun SortProbe() {
        val customers = remember { MutableStateFlow(PagingData.from(listOf(SORT_ROW))) }.collectAsLazyPagingItems()
        var sort by remember { mutableStateOf(CustomerSort.DEFAULT) }
        KhataContent(
            state =
                KhataState(
                    loading = false,
                    shopId = FIRST_SHOP.id,
                    shopName = FIRST_SHOP.name,
                    shops = listOf(FIRST_SHOP),
                    hasCustomers = true,
                    sort = sort,
                    sortOptions = CustomerSort.entries.toList(),
                ),
            customers = customers,
            nudgeVisible = false,
            query = "",
            syncStatus = SyncStatus.SYNCED,
            clockWarning = false,
            onDismissClockWarning = {},
            onQueryChange = {},
            onSortChange = { sort = it },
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

    /**
     * §12b's overlay over a real khata, driven by its own state rather than by the view model.
     *
     * The anchors come from the screen underneath through [LocalTipAnchors], exactly as they do in
     * `LedgerNavHost` — so this exercises the measuring path and not just the card.
     */
    @androidx.compose.runtime.Composable
    private fun TipsProbe() {
        val customers = remember { MutableStateFlow(PagingData.empty<CustomerBalanceRow>()) }.collectAsLazyPagingItems()
        val anchors = remember { TipAnchors() }
        var index by remember { mutableStateOf(0) }
        var visible by remember { mutableStateOf(true) }
        CompositionLocalProvider(LocalTipAnchors provides anchors) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                KhataContent(
                    state =
                        KhataState(
                            loading = false,
                            shopId = FIRST_SHOP.id,
                            shopName = FIRST_SHOP.name,
                            shops = listOf(FIRST_SHOP),
                        ),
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
                if (visible) {
                    TipsOverlay(
                        state = TipsState(visible = true, index = index, steps = TipStep.entries.toList()),
                        anchors = anchors,
                        onNext = { if (index == TipStep.entries.lastIndex) visible = false else index++ },
                        onSkip = { visible = false },
                    )
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun HistoryProbe() {
        val original = entry("old", 50_000, RecordStatus.SUPERSEDED)
        val replacement = entry("new", 70_000, RecordStatus.ACTIVE).copy(supersedesId = original.id)
        val deletedCustomers =
            remember {
                MutableStateFlow(
                    PagingData.from(
                        listOf(
                            CustomerBalanceRow(
                                id = "removed-customer",
                                name = "Ramesh",
                                phoneE164 = null,
                                balancePaise = 70_000,
                            ),
                        ),
                    ),
                )
            }.collectAsLazyPagingItems()
        Column {
            DeletedCustomersContent(
                customers = deletedCustomers,
                onCustomerClick = {},
                onBack = {},
                modifier = Modifier.weight(1f),
            )
            EntryHistoryContent(
                state =
                    EntryHistoryState(
                        loading = false,
                        today = TODAY,
                        entries = listOf(replacement, original),
                    ),
                onBack = {},
                modifier = Modifier.weight(1f),
            )
        }
    }

    private fun Context.forLanguage(tag: String): Context {
        val configuration = Configuration(resources.configuration)
        configuration.setLocales(LocaleList(Locale.forLanguageTag(tag)))
        return createConfigurationContext(configuration)
    }

    companion object {
        const val LANGUAGE = "language"
        const val MODE = "mode"
        const val MODE_LOCALE = "locale"
        const val MODE_ONE_SHOP = "one_shop"
        const val MODE_TWO_SHOPS = "two_shops"
        const val MODE_DELETED_ENTRY = "deleted_entry"
        const val MODE_HISTORY = "history"
        const val MODE_SORT = "sort"
        const val MODE_TIPS = "tips"

        private val TODAY = LocalDate.of(2026, 7, 29)

        /** One row, so §7.7's control has a list to be about. */
        private val SORT_ROW =
            CustomerBalanceRow(
                id = "sort-customer",
                name = "Ramesh",
                phoneE164 = null,
                balancePaise = 70_000,
            )
        private val FIRST_SHOP =
            ShopEntity(
                id = "shop-one",
                accountId = "account",
                name = "Retail Counter",
                createdAt = Instant.EPOCH,
            )
        private val SECOND_SHOP =
            ShopEntity(
                id = "shop-two",
                accountId = "account",
                name = "Wholesale Counter",
                createdAt = Instant.EPOCH.plusSeconds(1),
            )

        private fun entry(
            id: String,
            amountPaise: Long,
            status: RecordStatus,
        ) = EntryEntity(
            id = id,
            customerId = "customer",
            shopId = FIRST_SHOP.id,
            direction = Direction.GIVEN,
            amountPaise = amountPaise,
            entryDate = TODAY,
            kind = EntryKind.NORMAL,
            status = status,
            clientCreatedAt = Instant.parse("2026-07-29T12:00:00Z").plusSeconds(amountPaise),
        )
    }
}
