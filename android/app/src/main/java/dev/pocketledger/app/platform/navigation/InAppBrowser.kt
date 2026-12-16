package dev.pocketledger.app.platform.navigation

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.ui.graphics.toArgb
import androidx.core.net.toUri
import dev.pocketledger.app.ui.theme.SurfaceWhite

/**
 * Terms, privacy and help, opened **over** the app rather than in another one.
 *
 * A Custom Tab is what "in-app browser" means on Android: the page loads in a tab this app
 * launched, styled with the app's own toolbar colour, with a close button that returns straight to
 * settings — rather than dropping the merchant into a browser's tab stack to find his own way
 * back, which is what an `ACTION_VIEW` does.
 *
 * **Not a WebView, and the app still declares none** — A
 * WebView would be in-process and would put this app in charge of JavaScript, file access, mixed
 * content and certificate handling for pages it does not own. A Custom Tab keeps the browser's own
 * sandbox *and* its address bar, and the address bar is the feature here rather than the cost:
 * these three are the app's published policy documents, and a merchant being able to see
 * `example.com` above them is most of the reason to show them.
 *
 * [openExternalDestination] stays, as the fallback below and as the only route for anything that
 * is not a web page — a Play Store link resolves to the Play app, which a Custom Tab cannot host.
 */
fun Context.openInAppBrowser(uri: String) {
    val intent =
        CustomTabsIntent
            .Builder()
            // The page's own title once loaded. Without it the toolbar shows the bare URL, which
            // is the one thing on this screen a merchant has no use for reading.
            .setShowTitle(true)
            .setDefaultColorSchemeParams(
                CustomTabColorSchemeParams
                    .Builder()
                    .setToolbarColor(SurfaceWhite.toArgb())
                    .build(),
            )
            // The address stays visible while the merchant scrolls. It is what tells him whose
            // policy he is reading, and a policy page is exactly where that matters.
            .setUrlBarHidingEnabled(false)
            .build()

    try {
        intent.launchUrl(this, uri.toUri())
    } catch (missing: ActivityNotFoundException) {
        // A handset with no browser at all — `launchUrl` builds an `ACTION_VIEW` underneath, so
        // this is the same failure the external route already knows how to swallow. Handed there
        // rather than dropped, so the one silent no-op in the app stays in one place.
        android.util.Log.i(TAG, "nothing can open $uri as a tab", missing)
        openExternalDestination(uri)
    }
}

private const val TAG = "InAppBrowser"
