package dev.pocketledger.app

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Resolves representative screen, empty/error and accessibility resources inside real Compose.
 *
 * The accessibility tree is the public output a screen reader receives from Compose. Reading it
 * avoids Espresso's API-37-incompatible input injector while still testing the rendered semantics.
 */
@RunWith(AndroidJUnit4::class)
class LocaleComposeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun hindiCompositionUsesHindiResourcesWithoutEnglishFallback() {
        withProbe("hi") { text ->
            assertTrue(text.contains("सेटिंग्स"))
            assertTrue(text.contains("अपना पहला खाता शुरू करें"))
            assertTrue(text.contains("यह नहीं हुआ। फिर कोशिश करें।"))
            assertTrue(text.contains("सेटिंग्स खोलें"))
            assertFalse(text.contains("Settings"))
        }
    }

    @Test
    fun englishRemainsTheExplicitDefaultResource() {
        withProbe("en") { text ->
            assertTrue(text.contains("Settings"))
            assertTrue(text.contains("Start your first ledger"))
            assertFalse(text.contains("सेटिंग्स"))
        }
    }

    private fun withProbe(
        language: String,
        assertion: (Set<String>) -> Unit,
    ) {
        val intent =
            Intent(instrumentation.targetContext, LocaleProbeActivity::class.java)
                .putExtra(LocaleProbeActivity.LANGUAGE, language)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            val root = awaitAccessibilityRoot()
            assertion(root.allText())
        } finally {
            activity.finish()
        }
    }

    private fun awaitAccessibilityRoot(): AccessibilityNodeInfo {
        repeat(ACCESSIBILITY_ATTEMPTS) {
            instrumentation.waitForIdleSync()
            instrumentation.uiAutomation.rootInActiveWindow?.let { return it }
            SystemClock.sleep(ACCESSIBILITY_RETRY_MILLIS)
        }
        error("Compose accessibility root did not become available")
    }

    private fun AccessibilityNodeInfo.allText(): Set<String> {
        val values = linkedSetOf<String>()
        text?.toString()?.let(values::add)
        contentDescription?.toString()?.let(values::add)
        repeat(childCount) { index ->
            getChild(index)?.allText()?.let(values::addAll)
        }
        return values
    }

    private companion object {
        const val ACCESSIBILITY_ATTEMPTS = 50
        const val ACCESSIBILITY_RETRY_MILLIS = 20L
    }
}
