package dev.pocketledger.app.ui.bootstrap

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.identity.BootstrapCoordinator
import dev.pocketledger.app.data.identity.BootstrapState
import dev.pocketledger.app.data.identity.IdentityChange
import dev.pocketledger.app.data.repo.AccountRepository
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.repo.OnboardingRepository
import dev.pocketledger.app.data.repo.ProfileRepository
import dev.pocketledger.app.data.sync.SyncTrigger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Runs `docs/SPEC.md` §4.4 once per cold start and holds where it landed.
 *
 * The only behaviour beyond that is the retry loop. §4.4 sends a network error to OFFLINE and says
 * "retry with backoff"; §6 gives the one backoff ladder in the document, so it is the one used
 * here. Nothing is surfaced as a blocking dialog and nothing needs a tap to recover — the state
 * simply changes under the screen when the connection comes back.
 */
@HiltViewModel
class BootstrapViewModel
    @Inject
    constructor(
        private val coordinator: BootstrapCoordinator,
        private val syncTrigger: SyncTrigger,
        accountRepository: AccountRepository,
        onboardingRepository: OnboardingRepository,
        private val profileRepository: ProfileRepository,
        private val events: EventSink = NoOpEventSink,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow<BootstrapState>(BootstrapState.Resolving)
        val state: StateFlow<BootstrapState> = mutableState.asStateFlow()

        /**
         * Whether this device has a khata on disk.
         *
         * This is what makes §4.4's OFFLINE branch mean what invariant 1 says it means — *"local
         * data, retry with backoff"*. Local-first bootstrap now creates this row before the first
         * network attempt, so a clean install and a returning merchant both have a ledger to open.
         */
        val hasLocalLedger: StateFlow<Boolean> =
            accountRepository
                .observeAccount()
                .map { it != null }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), false)

        /**
         * Whether "Start a new khata" would destroy rows that never reached the server.
         *
         * Surfaced as a disabled button rather than an explanation, because there is no string to
         * explain it with — see [IdentityChange.WouldDestroyUnsentRows]. A disabled control needs
         * no copy; inventing the copy would break invariant 11. **This is not good enough to launch
         * on**.
         */
        private val mutableStartFreshBlocked = MutableStateFlow(false)
        val startFreshBlocked: StateFlow<Boolean> = mutableStartFreshBlocked.asStateFlow()

        /**
         * Whether P1 or P2 is still owed, and which.
         *
         * The education cards are seen once per launch of a khata that has no name yet; the shop
         * form is owed for exactly as long as the shop has no name (§4.2 creates it with `name = ''`,
         * and the 2026-07-27 entry makes that the marker). Deriving the second from the shop rather
         * than from a flag means a restore — which arrives with a named shop — correctly skips both,
         * and a "start fresh" correctly sees both.
         */
        private val educationDone = MutableStateFlow(false)

        val onboarding: StateFlow<OnboardingStep> =
            combine(onboardingRepository.observeNeedsShopSetup(), educationDone) { needsSetup, seen ->
                when {
                    !needsSetup -> OnboardingStep.DONE
                    seen -> OnboardingStep.SHOP_SETUP
                    else -> OnboardingStep.EDUCATION
                }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MILLIS), OnboardingStep.DONE)

        /** P1's `onboarding_get_started`. */
        fun educationSeen() {
            educationDone.value = true
        }

        init {
            start()
        }

        /** §4.4's "Open this khata" and "Bring it to this phone" — one call, two entry points. */
        fun claimThisKhata() {
            act {
                events.emit("restore_accepted")
                coordinator.claimThisKhata()
            }
        }

        /** §4.4's "Start a new khata". Refuses rather than destroying unsent rows. */
        fun startFresh() {
            act {
                events.emit("restore_declined")
                when (val outcome = coordinator.startFresh()) {
                    is IdentityChange.Applied -> outcome.state
                    is IdentityChange.WouldDestroyUnsentRows -> {
                        mutableStartFreshBlocked.value = true
                        // The prompt stays where it is. Nothing was cleared and nothing was minted.
                        mutableState.value
                    }
                }
            }
        }

        /**
         * Runs one identity action and parks the screen on `restore_restoring` while it is in
         * flight, so a second tap cannot rotate a second token.
         */
        private fun act(action: suspend () -> BootstrapState) {
            if (mutableState.value is BootstrapState.Restoring) return
            viewModelScope.launch {
                mutableState.value = BootstrapState.Restoring
                val resolved = action()
                mutableState.value = resolved
                Log.i(TAG, "identity action -> ${resolved.label()}")
                if (resolved !is BootstrapState.Offline) syncTrigger.requestSync(fullPull = true)
            }
        }

        private fun start() {
            viewModelScope.launch {
                events.emit(
                    "app_open",
                    mapOf("cold" to true, "locale" to profileRepository.currentLocale().tag),
                )
                var attempt = 0
                while (true) {
                    val resolved = coordinator.coldStart()
                    mutableState.value = resolved
                    // Phase 7 replaces these screens; until then this log is how the decision tree is
                    // observed on a device. The state carries no token and no merchant data.
                    Log.i(TAG, "cold start -> ${resolved.label()}")

                    val linkPending = resolved is BootstrapState.LocalPending
                    if (resolved !is BootstrapState.Offline && !linkPending) {
                        // The activity's onStart also asks, but it usually fires before §4.4 has a
                        // token to sync under — and a request with no token does nothing and
                        // schedules nothing. This is the one that lands on a cold start.
                        syncTrigger.requestSync(fullPull = true)
                        return@launch
                    }
                    delay(BACKOFF_MILLIS[minOf(attempt, BACKOFF_MILLIS.lastIndex)])
                    attempt++
                }
            }
        }

        private fun BootstrapState.label(): String =
            when (this) {
                is BootstrapState.Resolving -> "RESOLVING"
                is BootstrapState.Normal -> "NORMAL"
                is BootstrapState.Onboarding -> "ONBOARDING"
                is BootstrapState.LocalPending -> "LOCAL_PENDING(${reason.name})"
                is BootstrapState.Offline -> "OFFLINE(${reason.name})"
                is BootstrapState.ActiveElsewhere -> "ACTIVE_ELSEWHERE"
                is BootstrapState.RestorePrompt -> "RESTORE_PROMPT(${confidence.name})"
                is BootstrapState.SignInToRestore -> "SIGN_IN_TO_RESTORE"
                is BootstrapState.Restoring -> "RESTORING"
                is BootstrapState.TooManySwitches -> "TOO_MANY_SWITCHES"
            }

        private companion object {
            const val TAG = "Bootstrap"

            const val SUBSCRIPTION_TIMEOUT_MILLIS = 5_000L

            /** §6's ladder: 2s, 8s, 30s, 2m, 10m, capped. */
            val BACKOFF_MILLIS = longArrayOf(2_000, 8_000, 30_000, 120_000, 600_000)
        }
    }

/** Which of P1 and P2 is still owed before the ledger takes the screen. */
enum class OnboardingStep {
    /** P1's three education cards. */
    EDUCATION,

    /** P2's shop name. Owed for as long as the shop has none. */
    SHOP_SETUP,

    DONE,
}
