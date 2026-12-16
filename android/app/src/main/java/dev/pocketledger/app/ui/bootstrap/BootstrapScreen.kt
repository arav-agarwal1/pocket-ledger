package dev.pocketledger.app.ui.bootstrap

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketledger.app.R
import dev.pocketledger.app.data.identity.BootstrapState
import dev.pocketledger.app.data.identity.OfflineReason
import dev.pocketledger.app.ui.ledger.LedgerNavHost
import dev.pocketledger.app.ui.onboarding.OnboardingScreen
import dev.pocketledger.app.ui.onboarding.ShopSetupScreen
import dev.pocketledger.app.ui.otp.OtpFlow
import dev.pocketledger.app.ui.otp.OtpHostScreen
import dev.pocketledger.app.ui.restore.ActiveElsewhereScreen
import dev.pocketledger.app.ui.restore.RestorePromptScreen
import dev.pocketledger.app.ui.restore.TooManySwitchesScreen
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.theme.TextBody

/**
 * What §4.4 decided, turned into a screen.
 *
 * Every state here now has a real one: phase 5 built the restore prompt, the reclaim and the flap
 * cap; phase 6 built sign-in-to-restore; phase 7 builds P1 and P2 in front of the ledger. Invariant
 * 11 applies in full — not one string on any of them is written in Kotlin.
 */
@Composable
fun BootstrapScreen(
    viewModel: BootstrapViewModel = hiltViewModel(),
    onReady: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hasLocalLedger by viewModel.hasLocalLedger.collectAsStateWithLifecycle()
    val startFreshBlocked by viewModel.startFreshBlocked.collectAsStateWithLifecycle()
    val onboarding by viewModel.onboarding.collectAsStateWithLifecycle()

    // RESOLVING is the one state with nothing to show. Everything else — the ledger, P1, a restore
    // prompt, an offline khata — is a real screen, and it is what the splash is waiting for.
    LaunchedEffect(state) {
        if (state !is BootstrapState.Resolving) onReady()
    }

    // P1's "Already have a khata?" link. Local to the screen because it is a detour off onboarding
    // rather than a §4.4 state: nothing about the cold start changed, the merchant simply says he
    // has a khata elsewhere. A successful verify re-runs the tree through `adoptOtpSession`, which
    // is what takes him out of here.
    var signingIn by remember { mutableStateOf(false) }

    BootstrapContent(
        state = state,
        hasLocalLedger = hasLocalLedger,
        startFreshEnabled = !startFreshBlocked,
        onboarding = onboarding,
        signingIn = signingIn,
        onSignIn = { signingIn = true },
        onSignInDone = { signingIn = false },
        onEducationDone = viewModel::educationSeen,
        onClaim = viewModel::claimThisKhata,
        onStartFresh = viewModel::startFresh,
    )
}

/**
 * Which §4.4 states open the ledger, and why OFFLINE is one of them.
 *
 * NORMAL and ONBOARDING are obvious — a validated token, or an account just minted with an empty
 * shop waiting for a name. OFFLINE is the one that matters for phase 3's gate. §4.4 sends a network
 * error to *"OFFLINE (local data, retry with backoff)"*, and invariant 1 says the app never blocks
 * on network; a merchant with a khata on disk and no signal must land on his customers, not on an
 * error, while the retry ladder runs underneath him and quietly resolves.
 *
 * The other four states keep phase 2's placeholder. ACTIVE_ELSEWHERE, RESTORE_PROMPT and
 * SIGN_IN_TO_RESTORE all mean the identity question is unsettled, and opening a ledger behind an
 * unsettled identity is how the wrong khata ends up in front of the wrong person (I6, I8).
 */
@Composable
private fun BootstrapContent(
    state: BootstrapState,
    hasLocalLedger: Boolean,
    startFreshEnabled: Boolean,
    onboarding: OnboardingStep,
    signingIn: Boolean,
    onSignIn: () -> Unit,
    onSignInDone: () -> Unit,
    onEducationDone: () -> Unit,
    onClaim: () -> Unit,
    onStartFresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val opensLedger =
        when (state) {
            is BootstrapState.Normal,
            is BootstrapState.Onboarding,
            is BootstrapState.LocalPending,
            -> true
            is BootstrapState.Offline -> hasLocalLedger
            else -> false
        }
    when {
        /*
         * P1's sign-in link.
         *
         * `SIGN_IN_TO_RESTORE` with no expected ending: this handset holds a token for the account
         * §4.2 minted at bootstrap, so `otp/verify` runs **with** a bearer and §5's restore branch
         * is reachable. The server derives `local_account_has_data` itself (2026-07-28 entry), and
         * on a device that has not been used it is false — so there is no collision to resolve and
         * the khata simply arrives. A merchant who *has* written entries here first gets §5's
         * conflict screen instead, which is exactly right.
         */
        signingIn ->
            // A detour off onboarding, so it can be abandoned: back returns to P1's cards. The
            // §4.4 state below cannot, and passes no `onBack` for that reason.
            OtpHostScreen(
                flow = OtpFlow.SIGN_IN_TO_RESTORE,
                onDone = onSignInDone,
                modifier = modifier,
                onBack = onSignInDone,
            )

        // P1 and P2, in order, and only where they are owed. §6.1 counts every screen before the
        // first entry as a place people are lost, so a merchant whose shop already has a name — a
        // returning device, or a restore — never sees either of them.
        opensLedger && onboarding == OnboardingStep.EDUCATION ->
            OnboardingScreen(onGetStarted = onEducationDone, onSignIn = onSignIn, modifier = modifier)

        opensLedger && onboarding == OnboardingStep.SHOP_SETUP ->
            // Nothing to do on completion: the shop now has a name, so `onboarding` moves to DONE
            // on its own and the ledger takes the screen. The state is derived, not signalled.
            ShopSetupScreen(onDone = {}, modifier = modifier)

        opensLedger -> LedgerNavHost()

        // Phase 5's three: the prompt I6 requires, the reclaim I3 makes necessary, and the cap
        // §4.5 uses to end a ping-pong.
        state is BootstrapState.RestorePrompt ->
            RestorePromptScreen(
                state = state,
                onOpen = onClaim,
                onStartFresh = onStartFresh,
                startFreshEnabled = startFreshEnabled,
                modifier = modifier,
            )

        state is BootstrapState.ActiveElsewhere ->
            ActiveElsewhereScreen(onBringHere = onClaim, modifier = modifier)

        state is BootstrapState.TooManySwitches -> TooManySwitchesScreen(modifier)

        // Phase 6. I8's whole point made visible: this khata has a verified number, so the device
        // match that got the merchant here counts for nothing until a code arrives on that number.
        // `phoneMasked` is §4.3's last four digits, and `restore_signin_body` takes them directly.
        state is BootstrapState.SignInToRestore ->
            OtpHostScreen(
                flow = OtpFlow.SIGN_IN_TO_RESTORE,
                expectedLastFour = state.phoneMasked,
                // The restore lands on §4.4 through `adoptOtpSession`, which re-runs the tree — so
                // there is nowhere to go back to and nothing for "done" to dismiss.
                onDone = {},
                modifier = modifier,
            )

        /*
         * §4.4 has not decided yet, so there is nothing true to say. Nothing is what gets drawn.
         *
         * This used to be `common_loading`, and it was the screen between the splash and the khata
         * — the merchant's first sight of the app after the mark was the word "Loading". The splash
         * now covers this frame (`MainActivity`), and on the rare cold start slow enough to outlast
         * its cap an empty surface in the app's own colour is what he sees instead.
         */
        state is BootstrapState.Resolving ->
            Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}

        else -> PlaceholderState(state.placeholderRes(), modifier)
    }
}

@Composable
private fun PlaceholderState(
    @StringRes label: Int,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(label),
                style = MaterialTheme.typography.titleMedium,
                color = TextBody,
            )
        }
    }
}

@StringRes
private fun BootstrapState.placeholderRes(): Int =
    when (this) {
        is BootstrapState.Offline ->
            when (reason) {
                OfflineReason.NO_NETWORK -> R.string.error_no_internet
                OfflineReason.SERVER -> R.string.error_server
            }
        is BootstrapState.LocalPending -> R.string.shop_setup_title
        is BootstrapState.SignInToRestore -> R.string.restore_signin_title
        is BootstrapState.Restoring -> R.string.restore_restoring
        // Drawn blank above rather than labelled — the whole point of the change. The `app_name`
        // here is unreachable and exists only to keep the `when` exhaustive.
        is BootstrapState.Resolving -> R.string.app_name
        // These three have real screens above and never reach this function; they stay here only so
        // the `when` is exhaustive and a state added later cannot slip through without a label.
        is BootstrapState.ActiveElsewhere -> R.string.restore_active_elsewhere_title
        is BootstrapState.RestorePrompt -> R.string.restore_found_title
        is BootstrapState.TooManySwitches -> R.string.restore_too_many_title
        // These two open the ledger and never reach this function; they are here only so the `when`
        // stays exhaustive and a state added later cannot slip through without a label.
        is BootstrapState.Normal -> R.string.app_name
        is BootstrapState.Onboarding -> R.string.shop_setup_title
    }

@Preview(showBackground = true)
@Composable
private fun BootstrapResolvingPreview() {
    LedgerTheme {
        BootstrapContent(
            state = BootstrapState.Resolving,
            hasLocalLedger = false,
            startFreshEnabled = true,
            onboarding = OnboardingStep.DONE,
            signingIn = false,
            onSignIn = {},
            onSignInDone = {},
            onEducationDone = {},
            onClaim = {},
            onStartFresh = {},
        )
    }
}

/** No khata on disk: §4.4's OFFLINE has nothing to fall back to, so `error_no_internet` it is. */
@Preview(showBackground = true)
@Composable
private fun BootstrapOfflinePreview() {
    LedgerTheme {
        BootstrapContent(
            state = BootstrapState.Offline(OfflineReason.NO_NETWORK),
            hasLocalLedger = false,
            startFreshEnabled = true,
            onboarding = OnboardingStep.DONE,
            signingIn = false,
            onSignIn = {},
            onSignInDone = {},
            onEducationDone = {},
            onClaim = {},
            onStartFresh = {},
        )
    }
}
