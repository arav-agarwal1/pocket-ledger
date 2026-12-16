package dev.pocketledger.app.ui.ledger

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.pocketledger.app.R
import dev.pocketledger.app.data.repo.FeatureFlagKeys
import dev.pocketledger.app.domain.PhotoScope
import dev.pocketledger.app.ui.customer.CustomerFormScreen
import dev.pocketledger.app.ui.customer.CustomerScreen
import dev.pocketledger.app.ui.customer.DeletedCustomersScreen
import dev.pocketledger.app.ui.customer.EntryHistoryScreen
import dev.pocketledger.app.ui.entry.EntryFormScreen
import dev.pocketledger.app.ui.flags.FeatureFlagsViewModel
import dev.pocketledger.app.ui.khata.KhataScreen
import dev.pocketledger.app.ui.otp.OtpFlow
import dev.pocketledger.app.ui.otp.OtpHostScreen
import dev.pocketledger.app.ui.pdf.PdfPreviewScreen
import dev.pocketledger.app.ui.pdf.PdfPreviewViewModel
import dev.pocketledger.app.ui.photos.PhotosScreen
import dev.pocketledger.app.ui.settings.BackupScreen
import dev.pocketledger.app.ui.settings.CloseKhataScreen
import dev.pocketledger.app.ui.settings.ExportKhataScreen
import dev.pocketledger.app.ui.settings.ProfileSettingsScreen
import dev.pocketledger.app.ui.settings.ReferralScreen
import dev.pocketledger.app.ui.settings.ShopFormScreen
import dev.pocketledger.app.ui.settings.ShopSettingsScreen
import dev.pocketledger.app.ui.share.PreviewTarget
import dev.pocketledger.app.ui.summary.SummaryScreen
import dev.pocketledger.app.ui.theme.Amber500
import dev.pocketledger.app.ui.theme.Amber800
import dev.pocketledger.app.ui.theme.LedgerVisualTokens
import dev.pocketledger.app.ui.theme.TextMuted
import dev.pocketledger.app.ui.tips.LocalTipAnchors
import dev.pocketledger.app.ui.tips.TipAnchors
import dev.pocketledger.app.ui.tips.TipStep
import dev.pocketledger.app.ui.tips.TipsOverlay
import dev.pocketledger.app.ui.tips.TipsViewModel
import dev.pocketledger.app.ui.tips.tipAnchor

/**
 * P11's three tabs and everything reached from them.
 *
 * The bottom bar belongs to the three tab routes and to nothing deeper: a form, or one customer's
 * ledger, is somewhere the merchant went on purpose, and switching tabs underneath him from there
 * would lose what he was doing.
 */
@Composable
fun LedgerNavHost(
    navController: NavHostController = rememberNavController(),
    flagsViewModel: FeatureFlagsViewModel = hiltViewModel(),
    tipsViewModel: TipsViewModel = hiltViewModel(),
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val flags by flagsViewModel.flags.collectAsStateWithLifecycle()
    val closureEnabled =
        flags.isEnabled(
            FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED,
            default = FeatureFlagKeys.ACCOUNT_CLOSURE_ENABLED_DEFAULT,
        )
    val tips by tipsViewModel.state.collectAsStateWithLifecycle()
    val tipAnchors = remember { TipAnchors() }
    // Only from the khata. §12b's five controls are that screen's and the bar beneath it, so a
    // merchant who reached hisaab or settings first is not shown coach marks for somewhere else.
    LaunchedEffect(currentRoute) {
        if (currentRoute == Routes.KHATA) tipsViewModel.start()
    }

    CompositionLocalProvider(LocalTipAnchors provides tipAnchors) {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                // The root already consumed the system bars (see `MainActivity`), so the scaffold must not
                // consume them a second time — that is how a bottom bar ends up floating above the gesture
                // bar with a band of background under it.
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (currentRoute in TAB_ROUTES) {
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                            shadowElevation = LedgerVisualTokens.BottomActionElevation,
                        ) {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.background,
                                tonalElevation = 0.dp,
                                windowInsets = WindowInsets(0, 0, 0, 0),
                            ) {
                                TABS.forEach { tab ->
                                    NavigationBarItem(
                                        selected = currentRoute == tab.route,
                                        // §12b spotlights the hisaab tab, which is why the overlay is
                                        // drawn over this whole Scaffold rather than inside KhataScreen —
                                        // one of the five controls it points at is not on that screen.
                                        modifier =
                                            if (tab.route == Routes.SUMMARY) {
                                                Modifier.tipAnchor(TipStep.SUMMARY)
                                            } else {
                                                Modifier
                                            },
                                        onClick = { navController.switchTab(tab.route) },
                                        icon = { TabIcon(tab, selected = currentRoute == tab.route) },
                                        label = { Text(stringResource(tab.labelRes)) },
                                        colors =
                                            NavigationBarItemDefaults.colors(
                                                // Amber marks the tab the merchant can move to — an action
                                                // colour, never a data one (P5).
                                                selectedIconColor = Amber800,
                                                selectedTextColor = Amber800,
                                                indicatorColor = Amber500.copy(alpha = INDICATOR_ALPHA),
                                                unselectedIconColor = TextMuted,
                                                unselectedTextColor = TextMuted,
                                            ),
                                    )
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                NavHost(
                    navController = navController,
                    startDestination = Routes.KHATA,
                    modifier = Modifier.padding(padding),
                ) {
                    composable(Routes.KHATA) {
                        KhataScreen(
                            onCustomerClick = { navController.navigate(Routes.customer(it)) },
                            onAddCustomer = { navController.navigate(Routes.CUSTOMER_NEW) },
                            // The avatar is the only way to the merchant's own settings — a pushed
                            // destination, not the tab, so his shop's settings stay one tap from the ledger
                            // and his account is somewhere he went on purpose.
                            onOpenProfile = { navController.navigate(Routes.PROFILE) },
                            onSecureKhata = { navController.navigate(Routes.otp(OtpFlow.ADD_NUMBER)) },
                            onEditShop = { navController.navigate(Routes.shopEdit(it)) },
                            onAddShop = { navController.navigate(Routes.SHOP_NEW) },
                            onOpenDeletedCustomers = { navController.navigate(Routes.DELETED_CUSTOMERS) },
                        )
                    }

                    composable(Routes.SUMMARY) {
                        SummaryScreen(onPreview = { navController.navigate(Routes.pdfPreview(it)) })
                    }

                    composable(Routes.SETTINGS) {
                        ShopSettingsScreen(
                            onEditShop = { navController.navigate(Routes.SHOP_EDIT_ACTIVE) },
                            onAddShop = { navController.navigate(Routes.SHOP_NEW) },
                            onShopPhotos = { navController.navigate(Routes.photos(PhotoScope.SHOP)) },
                        )
                    }

                    composable(Routes.PROFILE) {
                        ProfileSettingsScreen(
                            onBack = { navController.popBackStack() },
                            onAddNumber = { navController.navigate(Routes.otp(OtpFlow.ADD_NUMBER)) },
                            onChangeNumber = { navController.navigate(Routes.otp(OtpFlow.CHANGE_NUMBER_OLD)) },
                            onOwnerPhoto = { navController.navigate(Routes.photos(PhotoScope.ACCOUNT)) },
                            onBackup = { navController.navigate(Routes.BACKUP) },
                            onExport = { navController.navigate(Routes.EXPORT) },
                            onRefer = { navController.navigate(Routes.REFERRAL) },
                            onCloseKhata = { navController.navigate(Routes.CLOSE_KHATA) },
                        )
                    }

                    // §9's slots. One screen, two routes: the scope decides which slots it shows and
                    // whether they hang off the active shop or the account.
                    composable(
                        route = Routes.PHOTOS,
                        arguments = listOf(navArgument(ARG_PHOTO_SCOPE) { type = NavType.StringType }),
                    ) {
                        PhotosScreen(onBack = { navController.popBackStack() })
                    }

                    composable(Routes.BACKUP) {
                        BackupScreen(
                            onBack = { navController.popBackStack() },
                            onPreview = { navController.navigate(Routes.pdfPreview(it)) },
                        )
                    }

                    // §8.3, on its own rather than only inside backup and the closure form.
                    composable(Routes.EXPORT) {
                        ExportKhataScreen(
                            onBack = { navController.popBackStack() },
                            onPreview = { navController.navigate(Routes.pdfPreview(it)) },
                        )
                    }

                    // §8.1 and §8.3's PDFs, in the app, before they go anywhere. The route carries a directory key and a file name and never a path: it is
                    // reachable by a restored back stack, and a destination that opened whatever absolute
                    // path it was handed would read any file this app can.
                    composable(
                        route = Routes.PDF_PREVIEW,
                        arguments =
                            listOf(
                                navArgument(ARG_PDF_DIRECTORY) { type = NavType.StringType },
                                navArgument(ARG_PDF_FILE_NAME) { type = NavType.StringType },
                            ),
                    ) {
                        PdfPreviewScreen(onBack = { navController.popBackStack() })
                    }

                    composable(Routes.REFERRAL) { ReferralScreen(onBack = { navController.popBackStack() }) }

                    // §12: registered only while the flag allows it. Not "registered and refuses to
                    // render" — a destination that exists is reachable, and "the row is absent" has to
                    // mean the same thing to a deep link and a restored back stack as it does to a thumb.
                    if (closureEnabled) {
                        composable(Routes.CLOSE_KHATA) {
                            CloseKhataScreen(onBack = { navController.popBackStack() })
                        }
                    }

                    composable(
                        route = Routes.OTP,
                        arguments = listOf(navArgument(ARG_OTP_FLOW) { type = NavType.StringType }),
                    ) { entry ->
                        OtpHostScreen(
                            flow = OtpFlow.valueOf(entry.arguments?.getString(ARG_OTP_FLOW) ?: OtpFlow.ADD_NUMBER.name),
                            onDone = { navController.popBackStack() },
                            onBack = { navController.popBackStack() },
                        )
                    }

                    composable(Routes.SHOP_NEW) {
                        ShopFormScreen(
                            onDone = { navController.popBackStack() },
                            onCancel = { navController.popBackStack() },
                        )
                    }

                    composable(
                        route = Routes.SHOP_EDIT,
                        arguments = listOf(navArgument(ARG_SHOP_ID) { type = NavType.StringType }),
                    ) {
                        ShopFormScreen(
                            onDone = { navController.popBackStack() },
                            onCancel = { navController.popBackStack() },
                        )
                    }

                    composable(
                        route = Routes.CUSTOMER,
                        arguments = listOf(navArgument(ARG_CUSTOMER_ID) { type = NavType.StringType }),
                    ) {
                        CustomerScreen(
                            onAddEntry = { navController.navigate(Routes.entryNew(it)) },
                            onEditEntry = { navController.navigate(Routes.entryEdit(it)) },
                            onViewEntryHistory = { navController.navigate(Routes.entryHistory(it)) },
                            onEditCustomer = { navController.navigate(Routes.customerEdit(it)) },
                            onBack = { navController.popBackStack() },
                            onPreview = { navController.navigate(Routes.pdfPreview(it)) },
                        )
                    }

                    composable(Routes.DELETED_CUSTOMERS) {
                        DeletedCustomersScreen(
                            onCustomerClick = { navController.navigate(Routes.customer(it)) },
                            onBack = { navController.popBackStack() },
                        )
                    }

                    composable(Routes.CUSTOMER_NEW) {
                        CustomerFormScreen(
                            // A new customer replaces the form on the back stack rather than stacking on top
                            // of it, so backing out of his ledger returns to the khata screen and not to the
                            // form that created him.
                            onSaved = { customerId ->
                                navController.popBackStack()
                                navController.navigate(Routes.customer(customerId))
                            },
                            // §7.8: the same move, to the customer he already had.
                            onOpenCustomer = { customerId ->
                                navController.popBackStack()
                                navController.navigate(Routes.customer(customerId))
                            },
                            onCancel = { navController.popBackStack() },
                        )
                    }

                    composable(
                        route = Routes.CUSTOMER_EDIT,
                        arguments = listOf(navArgument(ARG_CUSTOMER_ID) { type = NavType.StringType }),
                    ) {
                        CustomerFormScreen(
                            onSaved = { navController.popBackStack() },
                            // Not `onSaved`: that pops back to the customer being edited, and
                            // §7.8's "open existing" means the *other* customer.
                            onOpenCustomer = { customerId ->
                                navController.popBackStack()
                                navController.navigate(Routes.customer(customerId))
                            },
                            onCancel = { navController.popBackStack() },
                        )
                    }

                    composable(
                        route = Routes.ENTRY_NEW,
                        arguments = listOf(navArgument(ARG_CUSTOMER_ID) { type = NavType.StringType }),
                    ) {
                        EntryFormScreen(
                            onSaved = { navController.popBackStack() },
                            onCancel = { navController.popBackStack() },
                        )
                    }

                    composable(
                        route = Routes.ENTRY_EDIT,
                        arguments = listOf(navArgument(ARG_ENTRY_ID) { type = NavType.StringType }),
                    ) {
                        EntryFormScreen(
                            onSaved = { navController.popBackStack() },
                            onCancel = { navController.popBackStack() },
                        )
                    }

                    composable(
                        route = Routes.ENTRY_HISTORY,
                        arguments = listOf(navArgument(ARG_ENTRY_ID) { type = NavType.StringType }),
                    ) {
                        EntryHistoryScreen(onBack = { navController.popBackStack() })
                    }
                }
            }

            // §12b, drawn last so it is over the scaffold *and* its bottom bar — one of the five
            // controls it spotlights is the hisaab tab. Absent unless the sequence is running, so
            // this costs a merchant who has seen it nothing at all.
            if (tips.visible) {
                TipsOverlay(
                    state = tips,
                    anchors = tipAnchors,
                    onNext = tipsViewModel::next,
                    onSkip = tipsViewModel::skip,
                )
            }
        }
    }
}

private fun NavHostController.switchTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private const val ARG_CUSTOMER_ID = "customerId"
private const val ARG_ENTRY_ID = "entryId"
private const val ARG_OTP_FLOW = "otpFlow"
private const val ARG_SHOP_ID = "shopId"

/** Must match `PdfPreviewViewModel`'s constants — `SavedStateHandle` reads the route by name. */
private const val ARG_PDF_DIRECTORY = PdfPreviewViewModel.ARG_DIRECTORY
private const val ARG_PDF_FILE_NAME = PdfPreviewViewModel.ARG_FILE_NAME

/** Must match `PhotosViewModel.ARG_SCOPE` — `SavedStateHandle` reads the route by name. */
private const val ARG_PHOTO_SCOPE = "photoScope"
private const val INDICATOR_ALPHA = 0.25f

/** The bottom bar belongs to these and to nothing deeper. */
private val TAB_ROUTES = setOf(Routes.KHATA, Routes.SUMMARY, Routes.SETTINGS)

private val TABS =
    listOf(
        Tab(Routes.KHATA, R.string.nav_khata, TabShape.LEDGER),
        Tab(Routes.SUMMARY, R.string.nav_summary, TabShape.SUMMARY),
        Tab(Routes.SETTINGS, R.string.nav_settings, TabShape.SETTINGS),
    )

internal data class Tab(
    val route: String,
    val labelRes: Int,
    val shape: TabShape,
)

private object Routes {
    const val KHATA = "khata"
    const val SUMMARY = "summary"

    /** The shop's settings. One of the three tabs. */
    const val SETTINGS = "settings"

    /**
     * The merchant's own settings.
     *
     * Deliberately not a tab and deliberately not under [SETTINGS]: it is reached by tapping his
     * avatar in the khata header and by nothing else, so the bottom bar stays about the work and
     * "where do I change my number" has one answer.
     */
    const val PROFILE = "profile"
    const val OTP = "otp/{$ARG_OTP_FLOW}"
    const val CUSTOMER = "customer/{$ARG_CUSTOMER_ID}"
    const val DELETED_CUSTOMERS = "deletedCustomers"
    const val SHOP_NEW = "shopForm"
    const val SHOP_EDIT = "shopForm/{$ARG_SHOP_ID}"

    /**
     * The shop-edit row in settings edits the active shop, and the id has to be in the route for
     * `SavedStateHandle` to see it. `active` is resolved by the view model rather than by settings,
     * which would otherwise have to hold a shop id it does not use for anything else.
     */
    const val SHOP_EDIT_ACTIVE = "shopForm/active"

    // Deliberately not "customer/new": that would also match "customer/{customerId}" with the id
    // "new", and which one wins is a property of the navigation library's matcher rather than of
    // this file. A separate prefix removes the question.
    const val CUSTOMER_NEW = "customerForm"
    const val CUSTOMER_EDIT = "customerForm/{$ARG_CUSTOMER_ID}"
    const val ENTRY_NEW = "entryForm/new/{$ARG_CUSTOMER_ID}"
    const val ENTRY_EDIT = "entryForm/edit/{$ARG_ENTRY_ID}"
    const val ENTRY_HISTORY = "entryHistory/{$ARG_ENTRY_ID}"

    /** Phase 8's four settings destinations. */
    const val PHOTOS = "photos/{$ARG_PHOTO_SCOPE}"
    const val BACKUP = "backup"
    const val REFERRAL = "referral"

    /**
     * §8.3's export, with a settings row of its own.
     *
     * Separate from [BACKUP] rather than an argument to it: the two screens answer different
     * questions — *is my khata safe* and *give me a copy of it* — and a merchant who came for the
     * second should not have to read the first to find it.
     */
    const val EXPORT = "export"

    /** §8.1 and §8.3's PDFs, reviewed before they are sent. */
    const val PDF_PREVIEW = "pdfPreview/{$ARG_PDF_DIRECTORY}/{$ARG_PDF_FILE_NAME}"

    /**
     * §15. Registered only while `account_closure_enabled` is true — with the flag off the
     * destination does not exist, so nothing can reach it: not the Settings row, not a restored
     * back stack, not a deep link. "Absent, not disabled" has to mean absent from the graph too.
     */
    const val CLOSE_KHATA = "closeKhata"

    fun photos(scope: PhotoScope) = "photos/${scope.name}"

    /**
     * A file name is the merchant's own shop or customer name, so it carries spaces and Devanagari
     * and has to be encoded before it goes in a route. Navigation decodes it back on the way out.
     */
    fun pdfPreview(target: PreviewTarget) = "pdfPreview/${target.directory.path}/${Uri.encode(target.fileName)}"

    fun otp(flow: OtpFlow) = "otp/${flow.name}"

    fun customer(id: String) = "customer/$id"

    fun shopEdit(id: String) = "shopForm/$id"

    fun customerEdit(id: String) = "customerForm/$id"

    fun entryNew(customerId: String) = "entryForm/new/$customerId"

    fun entryEdit(entryId: String) = "entryForm/edit/$entryId"

    fun entryHistory(entryId: String) = "entryHistory/$entryId"
}
