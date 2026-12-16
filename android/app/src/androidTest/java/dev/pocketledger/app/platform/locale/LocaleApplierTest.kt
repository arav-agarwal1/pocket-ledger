package dev.pocketledger.app.platform.locale

import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pocketledger.app.LocaleProbeActivity
import dev.pocketledger.app.domain.AppLocale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exact-tag checks keep Android's test pseudo-locales from masquerading as shipped languages. */
@RunWith(AndroidJUnit4::class)
class LocaleApplierTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val applier = LocaleApplier()
    private lateinit var activity: LocaleProbeActivity

    @Before
    fun launchAppCompatHost() {
        activity =
            instrumentation.startActivitySync(
                Intent(instrumentation.targetContext, LocaleProbeActivity::class.java)
                    .putExtra(LocaleProbeActivity.LANGUAGE, "en")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as LocaleProbeActivity
    }

    @After
    fun restoreEnglish() {
        applier.apply(AppLocale.ENGLISH)
        instrumentation.waitForIdleSync()
        activity.finish()
    }

    @Test
    fun pseudoEnglishIsNotTreatedAsShippedEnglish() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en-XA"))

        assertNull(applier.current())

        applier.applyStored(AppLocale.ENGLISH)

        assertEquals("en", AppCompatDelegate.getApplicationLocales().toLanguageTags())
        assertEquals(AppLocale.ENGLISH, applier.current())
    }

    @Test
    fun exactHindiRemainsHindi() {
        applier.apply(AppLocale.HINDI)

        applier.applyStored(AppLocale.HINDI)

        assertEquals("hi", AppCompatDelegate.getApplicationLocales().toLanguageTags())
        assertEquals(AppLocale.HINDI, applier.current())
    }
}
