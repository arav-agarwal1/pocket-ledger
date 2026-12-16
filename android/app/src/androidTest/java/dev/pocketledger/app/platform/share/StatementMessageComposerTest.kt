package dev.pocketledger.app.platform.share

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** Locks §8.2's exact receivable, payable and settled bodies in both shipped locales. */
@RunWith(AndroidJUnit4::class)
class StatementMessageComposerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun englishBodiesMatchTheApprovedCopy() {
        val composer = StatementMessageComposer(context.forLanguage("en"))

        assertEquals(
            "Hisaab from Sharma Kirana. You have to pay ₹1,234.",
            composer.compose("Sharma Kirana", 123_400),
        )
        assertEquals(
            "Hisaab from Sharma Kirana. I have to pay you ₹1,234.",
            composer.compose("Sharma Kirana", -123_400),
        )
        assertEquals(
            "Hisaab from Sharma Kirana. Your account is fully settled.",
            composer.compose("Sharma Kirana", 0),
        )
    }

    @Test
    fun hindiBodiesResolveFromHindiResources() {
        val composer = StatementMessageComposer(context.forLanguage("hi"))

        assertEquals(
            "शर्मा किराना का हिसाब। आपको ₹1,234 देने हैं।",
            composer.compose("शर्मा किराना", 123_400),
        )
        assertEquals(
            "शर्मा किराना का हिसाब। मुझे आपको ₹1,234 देने हैं।",
            composer.compose("शर्मा किराना", -123_400),
        )
        assertEquals(
            "शर्मा किराना का हिसाब। आपका पूरा हिसाब बराबर है।",
            composer.compose("शर्मा किराना", 0),
        )
    }

    private fun Context.forLanguage(tag: String): Context {
        val configuration = Configuration(resources.configuration)
        configuration.setLocales(LocaleList(Locale.forLanguageTag(tag)))
        return createConfigurationContext(configuration)
    }
}
