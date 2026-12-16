package dev.pocketledger.app.ui.splash

import androidx.lifecycle.ViewModel

/*
 * How long the cold-start frame stays up, and whether this launch gets one at all.
 *
 * **What it looks like is not here any more.** The frame is the platform splash, declared once in
 * `res/values/themes.xml` as `Theme.PocketLedger.Starting` and held by `MainActivity`. There used to
 * be a Compose `AppSplashScreen` composable in this file as well, drawn over the app after the
 * system's came down — the same wordmark on the same amber, at a different size, so the handoff
 * resized the mark in place. One splash cannot hand off to itself, which is why there is now one.
 *
 * What survives here is the timing, which is a decision rather than a drawing, and is unit-testable
 * without a device.
 */

internal const val SPLASH_DURATION_MILLIS = 1_500L

/**
 * The longest the splash waits for the screen underneath it.
 *
 * §12's `/config` gets 2 seconds and §4.4's `session/validate` retries on a ladder, so on a handset
 * with no signal "ready" can be a long way off. Past this the splash comes down regardless and
 * whatever §4.4 has settled on takes the screen — an amber hold is a cold start that looks stuck.
 */
internal const val SPLASH_MAX_HOLD_MILLIS = 4_000L

/**
 * What is left of the brand's minimum once the process start has already spent some of it.
 *
 * The clock starts when the activity is constructed, not when it is ready: a handset that took a
 * second to get here has already shown the merchant a second of amber, and making him wait the
 * full 1.5 on top would be counting the same time twice.
 */
internal fun remainingSplashDuration(elapsedMillis: Long): Long = (SPLASH_DURATION_MILLIS - elapsedMillis).coerceAtLeast(0L)

/** Survives configuration changes but resets for a genuinely new app process/task. */
internal class LaunchSplashState : ViewModel() {
    private var hasShown = false

    fun takeIfPending(): Boolean {
        if (hasShown) return false
        hasShown = true
        return true
    }
}
