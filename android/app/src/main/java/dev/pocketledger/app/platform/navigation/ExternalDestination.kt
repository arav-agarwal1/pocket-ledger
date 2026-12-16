package dev.pocketledger.app.platform.navigation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

/**
 * Opens an approved public destination outside the app.
 *
 * Settings owns no browser, WebView or policy copy. A handset with no activity able to handle the
 * URI has no approved error string, so the only permitted fallback is a silent no-op.
 */
fun Context.openExternalDestination(uri: String) {
    try {
        startActivity(externalDestinationIntent(uri))
    } catch (_: ActivityNotFoundException) {
        // The approved fallback is a silent no-op.
    }
}

internal fun externalDestinationIntent(uri: String): Intent =
    Intent(Intent.ACTION_VIEW, uri.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
