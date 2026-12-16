package dev.pocketledger.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import dev.pocketledger.app.data.local.dao.CustomerBalanceRow
import dev.pocketledger.app.data.local.entity.EntryEntity
import dev.pocketledger.app.data.local.entity.ShopEntity
import dev.pocketledger.app.data.sync.SyncStatus
import dev.pocketledger.app.domain.PeriodSummary
import dev.pocketledger.app.domain.ShopTotals
import dev.pocketledger.app.domain.SummaryPeriod
import dev.pocketledger.app.domain.model.Direction
import dev.pocketledger.app.domain.model.EntryKind
import dev.pocketledger.app.domain.model.RecordStatus
import dev.pocketledger.app.platform.share.ShareOutcome
import dev.pocketledger.app.ui.customer.CustomerContent
import dev.pocketledger.app.ui.customer.CustomerState
import dev.pocketledger.app.ui.entry.EntryFormContent
import dev.pocketledger.app.ui.entry.EntryFormState
import dev.pocketledger.app.ui.khata.KhataContent
import dev.pocketledger.app.ui.khata.KhataState
import dev.pocketledger.app.ui.settings.ProfileSettingsContent
import dev.pocketledger.app.ui.settings.ReferralContent
import dev.pocketledger.app.ui.settings.ReferralState
import dev.pocketledger.app.ui.settings.SettingsState
import dev.pocketledger.app.ui.settings.ShopSettingsContent
import dev.pocketledger.app.ui.share.ShareUiState
import dev.pocketledger.app.ui.summary.SummaryContent
import dev.pocketledger.app.ui.summary.SummaryState
import dev.pocketledger.app.ui.theme.LedgerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.Instant
import java.time.LocalDate
import java.util.Collections

/**
 * Debug-only host that composes one whole screen at a time, so `AccessibilityAuditTest` can read the
 * rendered accessibility tree — bounds, clickability and labels — for each of them.
 *
 * The screens are composed from their `*Content` composables with a fixed state rather than driven
 * through their view models. A touch target is a property of the layout, not of where the data came
 * from, and a fixed state is what makes the audit deterministic: the same rows, the same banners and
 * the same dialogs on every run.
 *
 * **Each state is deliberately the busiest legitimate one.** Every optional element the screen can
 * draw is turned on — the nudge, the clock banner, the share notice, the shop switcher, a settled
 * customer, a deleted entry — because a control that is only sometimes on screen is exactly the one
 * whose touch target nobody checks.
 *
 * Names, amounts and shop names below are a merchant's *data*, not copy, which is why they are
 * written here and not in `strings.xml`; `LocaleProbeActivity` carries fixtures on the same footing.
 * Every word the screens themselves render still comes from resources.
 */
class A11yProbeActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = intent.getStringExtra(SCREEN) ?: SCREEN_KHATA
        val fontScale = intent.getFloatExtra(FONT_SCALE, 1f)
        setContent {
            // §19's *"Devanagari rendering at every text size"* and the largest system font a
            // merchant can pick. `LocalDensity` is what Compose resolves every `sp` through, so
            // replacing its `fontScale` inflates the type exactly as the system setting does.
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                LedgerTheme {
                    when (screen) {
                        SCREEN_CUSTOMER -> CustomerProbe()
                        SCREEN_ENTRY -> EntryProbe()
                        SCREEN_SUMMARY -> SummaryProbe()
                        SCREEN_SETTINGS -> ProfileSettingsProbe()
                        SCREEN_SHOP_SETTINGS -> ShopSettingsProbe()
                        SCREEN_REFERRAL -> ReferralProbe()
                        SCREEN_SETTINGS_CLOSURE_OFF -> ProfileSettingsProbe(closureEnabled = false)
                        else -> KhataProbe()
                    }
                    // Runs after the first successful composition of the screen above. A screen that
                    // throws never reaches this, so the waiting test fails on a missing mode rather
                    // than on a timeout with no explanation.
                    SideEffect { composed += screen }
                }
            }
        }
    }

    @Composable
    private fun KhataProbe() {
        val customers =
            remember { MutableStateFlow(PagingData.from(CUSTOMERS)) }.collectAsLazyPagingItems()
        KhataContent(
            state =
                KhataState(
                    loading = false,
                    shopId = FIRST_SHOP.id,
                    shopName = FIRST_SHOP.name,
                    // Two shops so the header title becomes the shop switcher and is clickable.
                    shops = listOf(FIRST_SHOP, SECOND_SHOP),
                    ownerName = OWNER_NAME,
                    totals = ShopTotals(receivablePaise = 1_234_567_800, payablePaise = 4_500_000),
                    hasCustomers = true,
                    hasDeletedCustomers = true,
                    today = TODAY,
                ),
            customers = customers,
            nudgeVisible = true,
            query = "",
            syncStatus = SyncStatus.PENDING,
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

    @Composable
    private fun CustomerProbe() {
        val entries = remember { MutableStateFlow(PagingData.from(ENTRIES)) }.collectAsLazyPagingItems()
        CustomerContent(
            state =
                CustomerState(
                    loading = false,
                    today = TODAY,
                    customerId = "customer",
                    name = CUSTOMER_NAME,
                    // Null so `customer_add_phone` renders as the tappable link rather than a number.
                    phoneE164 = null,
                    balancePaise = 1_234_567_800,
                    entryCount = ENTRIES.size,
                    averageRepaymentDays = 12,
                ),
            entries = entries,
            removedShown = true,
            shareState = ShareUiState(outcome = ShareOutcome.SHARED_WITHOUT_WHATSAPP),
            onBack = {},
            onAddEntry = {},
            onEditEntry = {},
            onViewEntryHistory = {},
            onEditCustomer = {},
            onDeleteCustomer = {},
            onDeleteEntry = {},
            onReverseEntry = {},
            onToggleRemoved = {},
            onUpdateContact = { _, _, _ -> },
            onSendStatement = {},
            onDismissNotice = {},
        )
    }

    @Composable
    private fun EntryProbe() {
        EntryFormContent(
            state =
                EntryFormState(
                    customerName = CUSTOMER_NAME,
                    direction = Direction.GIVEN,
                    amount = "12345.50",
                    entryDate = TODAY,
                    note = NOTE,
                    error = R.string.entry_error_zero,
                ),
            today = TODAY,
            speechAvailable = true,
            onDirectionChange = {},
            onKey = {},
            onDateChange = {},
            onNoteChange = {},
            onSpeakNote = {},
            onSave = {},
            onBack = {},
        )
    }

    @Composable
    private fun SummaryProbe() {
        SummaryContent(
            state =
                SummaryState(
                    loading = false,
                    period = SummaryPeriod.MONTH,
                    summary =
                        PeriodSummary(
                            givenPaise = 1_234_567_800,
                            receivedPaise = 45_600_000,
                            averageRepaymentDays = 12,
                        ),
                ),
            shareState = ShareUiState(outcome = ShareOutcome.SHARED_WITHOUT_WHATSAPP),
            onPeriodChange = {},
            onSend = {},
            onDismissNotice = {},
        )
    }

    /**
     * @param closureEnabled §12's `account_closure_enabled`. The audit runs the default `true`;
     *   `FeatureFlagGateTest` composes both and compares the two trees.
     */
    @Composable
    private fun ProfileSettingsProbe(closureEnabled: Boolean = true) {
        ProfileSettingsContent(
            // Unverified, so §13's nudge card leads the screen rather than the done row.
            state =
                SettingsState(
                    hasVerifiedNumber = false,
                    ownerName = OWNER_NAME,
                    shopName = FIRST_SHOP.name,
                    referralCode = REFERRAL_CODE,
                    closureEnabled = closureEnabled,
                ),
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

    /**
     * §11's referral, with every tile on screen.
     *
     * Three tiles now that SMS is gone, which is a wider target each than the four this probe was
     * written for — but the row is still the only place on the screen where a 48 dp target is at
     * risk, and it is the reason this screen is worth auditing at all now that it is a row of
     * controls rather than one button.
     */
    @Composable
    private fun ReferralProbe() {
        ReferralContent(
            state = ReferralState(referralCode = REFERRAL_CODE, referredCount = 3),
            copied = false,
            onWhatsApp = {},
            onCopy = {},
            onMore = {},
            onCopiedNoticeShown = {},
            onBack = {},
        )
    }

    /** The other half of the old settings screen: the shop's, on the third tab. */
    @Composable
    private fun ShopSettingsProbe() {
        ShopSettingsContent(
            state = SettingsState(shopName = FIRST_SHOP.name),
            onEditShop = {},
            onAddShop = {},
            onShopPhotos = {},
        )
    }

    companion object {
        const val SCREEN = "screen"
        const val FONT_SCALE = "font_scale"
        const val SCREEN_KHATA = "khata"
        const val SCREEN_CUSTOMER = "customer"
        const val SCREEN_ENTRY = "entry"
        const val SCREEN_SUMMARY = "summary"
        const val SCREEN_SETTINGS = "settings"
        const val SCREEN_SHOP_SETTINGS = "shop_settings"
        const val SCREEN_REFERRAL = "referral"

        /**
         * Settings with §12's `account_closure_enabled` off.
         *
         * Deliberately **not** in [SCREENS]. The accessibility audit measures controls, and this
         * mode exists to show one of them is not there — adding it would only re-measure a strict
         * subset of what `settings` already covers, while moving the audited node counts the
         * previous entry recorded.
         */
        const val SCREEN_SETTINGS_CLOSURE_OFF = "settings_closure_off"

        /** Every screen mode this test surface covers, and the order the audit walks them in. */
        val SCREENS =
            listOf(
                SCREEN_KHATA,
                SCREEN_CUSTOMER,
                SCREEN_ENTRY,
                SCREEN_SUMMARY,
                SCREEN_SETTINGS,
                SCREEN_SHOP_SETTINGS,
                SCREEN_REFERRAL,
            )

        /**
         * Screens that have finished a composition, written from the composition and read from the
         * instrumentation thread — the two run in one process but not on one thread.
         */
        val composed: MutableSet<String> = Collections.synchronizedSet(mutableSetOf<String>())

        private val TODAY = LocalDate.of(2026, 7, 29)
        private const val OWNER_NAME = "Sunil Kumar"
        private const val CUSTOMER_NAME = "Ramesh Kumar Sharma"
        private const val NOTE = "5 kg atta"
        private const val REFERRAL_CODE = "KHT4821"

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

        private val CUSTOMERS =
            listOf(
                CustomerBalanceRow(
                    id = "customer-one",
                    name = CUSTOMER_NAME,
                    phoneE164 = "+919876543210",
                    balancePaise = 1_234_567_800,
                    lastEntryDate = TODAY,
                ),
                CustomerBalanceRow(
                    id = "customer-two",
                    name = "Anita Devi",
                    phoneE164 = null,
                    balancePaise = -4_500_000,
                    lastEntryDate = TODAY.minusDays(9),
                ),
                // Settled: P7 keeps the row, dimmed. Its target has to hold up like any other.
                CustomerBalanceRow(
                    id = "customer-three",
                    name = "Mohammed Iqbal",
                    phoneE164 = null,
                    balancePaise = 0,
                    lastEntryDate = TODAY.minusDays(40),
                ),
            )

        private val ENTRIES =
            listOf(
                entry("entry-one", 12_345_600, RecordStatus.ACTIVE, note = NOTE),
                entry("entry-two", 4_500_000, RecordStatus.ACTIVE, direction = Direction.RECEIVED),
                entry("entry-three", 100_000, RecordStatus.DELETED),
                entry("entry-four", 99_900, RecordStatus.ACTIVE, kind = EntryKind.OPENING_BALANCE),
            )

        private fun entry(
            id: String,
            amountPaise: Long,
            status: RecordStatus,
            direction: Direction = Direction.GIVEN,
            kind: EntryKind = EntryKind.NORMAL,
            note: String? = null,
        ) = EntryEntity(
            id = id,
            customerId = "customer",
            shopId = FIRST_SHOP.id,
            direction = direction,
            amountPaise = amountPaise,
            entryDate = TODAY,
            note = note,
            kind = kind,
            status = status,
            clientCreatedAt = Instant.parse("2026-07-29T12:00:00Z").plusSeconds(amountPaise),
        )
    }
}
