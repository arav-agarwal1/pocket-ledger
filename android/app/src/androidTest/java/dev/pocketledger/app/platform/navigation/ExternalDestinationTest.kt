package dev.pocketledger.app.platform.navigation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExternalDestinationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun allSettingsDestinationsAreExactPublicHttpsActionViewIntents() {
        val destinations =
            listOf(
                R.string.settings_privacy_policy_url to "https://example.com/pocket-ledger/privacy/",
                R.string.settings_terms_url to "https://example.com/pocket-ledger/terms/",
                R.string.settings_help_url to "https://example.com/pocket-ledger/help/",
            )

        destinations.forEach { (resource, expected) ->
            val intent = externalDestinationIntent(context.getString(resource))

            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(expected, intent.data.toString())
            assertEquals("https", intent.data?.scheme)
            assertEquals("example.com", intent.data?.host)
        }
    }

    @Test
    fun noAvailableBrowserFailsSilently() =
        run {
            noBrowserContext().openExternalDestination(
                context.getString(R.string.settings_privacy_policy_url),
            )
        }

    /**
     * The Custom Tab's fallback, on a handset that can open nothing at all.
     *
     * `launchUrl` builds an `ACTION_VIEW` underneath, so it throws exactly where the external route
     * does — and `openInAppBrowser` hands it there rather than swallowing it itself, which is what
     * keeps the app's one silent no-op in one place. This asserts the *whole chain* survives:
     * a throwing context must not reach the merchant as a crash on the settings screen.
     */
    @Test
    fun noCustomTabsProviderAndNoBrowserStillFailsSilently() =
        run {
            listOf(
                R.string.settings_privacy_policy_url,
                R.string.settings_terms_url,
                R.string.settings_help_url,
            ).forEach { destination ->
                noBrowserContext().openInAppBrowser(context.getString(destination))
            }
        }

    private fun noBrowserContext(): ContextWrapper =
        object : ContextWrapper(context) {
            override fun startActivity(intent: Intent): Nothing = throw ActivityNotFoundException()

            // `CustomTabsIntent.launchUrl` goes through the two-argument overload.
            override fun startActivity(
                intent: Intent,
                options: android.os.Bundle?,
            ): Nothing = throw ActivityNotFoundException()
        }
}
