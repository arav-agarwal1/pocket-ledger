package dev.pocketledger.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import dagger.hilt.android.AndroidEntryPoint
import dev.pocketledger.app.data.repo.ProfileRepository
import dev.pocketledger.app.data.sync.SyncTrigger
import dev.pocketledger.app.platform.locale.LocaleApplier
import dev.pocketledger.app.ui.splash.LaunchSplashState
import dev.pocketledger.app.ui.splash.SPLASH_MAX_HOLD_MILLIS
import dev.pocketledger.app.ui.splash.remainingSplashDuration
import dev.pocketledger.app.ui.theme.LedgerTheme
import dev.pocketledger.app.ui.update.VersionGateHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    private val launchStartedAtMillis = SystemClock.elapsedRealtime()

    private val updateLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            // Flexible updates are dismissible by design. The next cold start checks again.
        }

    @Inject
    lateinit var syncTrigger: SyncTrigger

    @Inject
    lateinit var profileRepository: ProfileRepository

    @Inject
    lateinit var localeApplier: LocaleApplier

    private val launchSplashState by lazy {
        ViewModelProvider(this)[LaunchSplashState::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        /*
         * One splash, held, then cut.
         *
         * Before this there were two: the system's — which Android 12+ draws on every cold start
         * whether the app opts in or not — and a Compose one drawn over the app underneath. They
         * showed the same wordmark on the same amber at different sizes, the system's masked into
         * its icon slot and Compose's at 82% of the screen width, so the handoff between them
         * resized the wordmark in place. That is the flicker: not a gap in the colour, a jump in
         * the mark.
         *
         * `installSplashScreen` has to run before `super.onCreate`, which is what makes the theme
         * swap to `postSplashScreenTheme` land before AppCompat reads any attribute.
         */
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val holdSplash = launchSplashState.takeIfPending()
        val splashDisplayDurationMillis =
            remainingSplashDuration(SystemClock.elapsedRealtime() - launchStartedAtMillis)

        setSystemBarColor(
            if (holdSplash) R.color.brand_amber_500 else R.color.surface_white,
        )

        /*
         * Invariant 9, applied before the first frame.
         *
         * The stored choice comes from `app_state.locale`, falling back to the mirrored
         * `account.locale` — which is what makes the language survive a restore onto a new handset,
         * since the account row rides back with the khata (invariant 12) and `app_state` correctly
         * does not.
         *
         * A device that has never chosen is put on English **explicitly**. Leaving AppCompat's
         * locale list empty means "follow the system", and invariant 9 forbids exactly that: a
         * merchant whose handset is set to Marathi still opens an English app until he says
         * otherwise.
         */
        lifecycleScope.launch {
            localeApplier.applyStored(profileRepository.currentLocale())
        }

        setContent {
            LedgerTheme {
                /*
                 * One inset boundary for the whole app, here.
                 *
                 * targetSdk 35 draws edge to edge with no opt-in, so without this the khata
                 * screen's header sits under the status bar and the pinned CTA sits under the
                 * gesture bar. P7 makes the header fixed and the CTA the one prominent button
                 * on the screen; both are exactly the things that must not be half-covered.
                 *
                 * `safeDrawing` rather than `systemBars`: it also covers the display cutout and
                 * the IME, and the entry screen is a full-height keypad above a save button.
                 */
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    // SPEC.md §4.4 runs before anything else is on screen, and decides which of
                    // P1, P2 or the ledger the merchant lands on. It runs *under* the splash
                    // rather than after it, so the round trips spend the hold instead of
                    // following it.
                    VersionGateHost(
                        onRequiredUpdate = ::openPlayStore,
                        onFlexibleUpdate = ::startFlexibleUpdate,
                        onReady = {
                            contentReady = true
                            releaseSplashIfReady()
                        },
                    )
                }
            }
        }

        /*
         * After `setContent`, which is the order the platform documents and the one that matters
         * below API 31: both calls reach into the content view — the condition hangs an
         * `OnPreDrawListener` off it, and the compat splash adds its own view to the decor root
         * above it — and doing that before there is a content view to reach into is how you get an
         * observer that the first real layout replaces.
         */
        if (holdSplash) {
            splash.setKeepOnScreenCondition { splashHeld }
            /*
             * No exit animation. The system's default fades and zooms the icon out over the app,
             * which is a second thing happening to the wordmark after it has finished waiting —
             * and P1's cold start is meant to end in the khata, not in a transition about itself.
             * `remove()` is the cut.
             */
            splash.setOnExitAnimationListener { it.remove() }

            /*
             * Two conditions, because either alone is wrong: [SPLASH_DURATION_MILLIS] is the
             * brand's minimum, and `contentReady` is §4.4 having decided which screen this is.
             * The app composes underneath throughout — §12's `/config` and §4.4's cold start run
             * inside the hold rather than starting when it ends.
             */
            lifecycleScope.launch {
                delay(splashDisplayDurationMillis)
                minimumShown = true
                releaseSplashIfReady()
            }
            /*
             * The ceiling. §12's `/config` gets 2 seconds and §4.4's `session/validate` retries on
             * a ladder, so on a handset with no signal "ready" can be a long way off, and an amber
             * hold is a cold start that looks stuck.
             */
            lifecycleScope.launch {
                delay(SPLASH_MAX_HOLD_MILLIS)
                contentReady = true
                releaseSplashIfReady()
            }
        } else {
            splashHeld = false
        }
    }

    /**
     * Whether the splash is still up, read by `setKeepOnScreenCondition` on every frame.
     *
     * Deliberately a field and not Compose state: the condition is polled from the view hierarchy's
     * pre-draw pass, which is outside any composition, and it is set from a coroutine and from
     * `VersionGateHost`'s callback.
     */
    @Volatile
    private var splashHeld: Boolean = true
    private var minimumShown: Boolean = false
    private var contentReady: Boolean = false

    /**
     * The brand's minimum and §4.4's answer, both. Neither alone is enough — lifting on the clock
     * shows an unresolved screen, and lifting on readiness alone makes a warm start flash the
     * wordmark for a frame.
     */
    private fun releaseSplashIfReady() {
        if (minimumShown && contentReady) {
            splashHeld = false
            setSystemBarColor(R.color.surface_white)
        }
    }

    /**
     * §6's *"app foreground"* trigger. There is one activity, so its `onStart` is the app coming
     * forward.
     *
     * A full pull rather than only a drain: foregrounding is the moment to find out whether the
     * server holds anything this device does not, which is how a device that has been offline
     * catches up on the server-assigned timestamps for its own rows (invariant 8).
     */
    override fun onStart() {
        super.onStart()
        syncTrigger.requestSync(fullPull = true)
    }

    private fun openPlayStore() {
        val market = Intent(Intent.ACTION_VIEW, "market://details?id=$PLAY_PACKAGE".toUri())
        try {
            startActivity(market)
        } catch (_: ActivityNotFoundException) {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    "https://play.google.com/store/apps/details?id=$PLAY_PACKAGE".toUri(),
                ),
            )
        }
    }

    private fun startFlexibleUpdate() {
        val manager = AppUpdateManagerFactory.create(this)
        manager.appUpdateInfo
            .addOnSuccessListener { info ->
                runCatching {
                    manager.startUpdateFlowForResult(
                        info,
                        updateLauncher,
                        AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(),
                    )
                }.onFailure { openPlayStore() }
            }.addOnFailureListener { openPlayStore() }
    }

    private fun setSystemBarColor(colorResource: Int) {
        val color = ContextCompat.getColor(this, colorResource)
        // targetSdk 35 draws through the navigation bar. The window background is what fills the
        // safe-area strip that the normal content intentionally leaves empty.
        window.setBackgroundDrawableResource(colorResource)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(color, color),
            navigationBarStyle = SystemBarStyle.light(color, color),
        )
    }

    private companion object {
        // Permanent release package. Debug and staging suffixes are not Play listings.
        const val PLAY_PACKAGE = "dev.pocketledger.app"
    }
}
