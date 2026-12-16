package dev.pocketledger.app

import android.app.Activity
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
 * `docs/SPEC.md` §12 and §15.6 — what `account_closure_enabled` actually does to the screen.
 *
 * **Absent, not disabled.** The flag being off has to mean the row is not in the tree at all: not
 * greyed, not present-and-unclickable, not readable by a screen reader. Every other unavailable row
 * in Settings is dimmed and left in place on purpose, so "this one is different" is a claim worth a
 * test rather than a comment. A dimmed row would still be telling a merchant that closing his khata
 * is something this app offers, on a build where the operator has withdrawn it.
 *
 * The route half of the gate is structural — `LedgerNavHost` registers the destination inside the
 * same condition, so with the flag off it does not exist to be navigated to — and is verified by
 * reading that file rather than by a test that can only try one way in.
 *
 * Like [AccessibilityAuditTest] this reads the real accessibility tree rather than Compose's test
 * API: it is the output TalkBack consumes, and it avoids Espresso's API-37-incompatible input
 * injector.
 */
@RunWith(AndroidJUnit4::class)
class FeatureFlagGateTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val rowLabel =
        instrumentation.targetContext.getString(R.string.settings_delete_account)

    @Test
    fun theClosureRowIsPresentWhenTheFlagIsOn() {
        assertTrue(
            "the closure row should be reachable with the flag at its default of true",
            rowLabel in readWholeScreen(A11yProbeActivity.SCREEN_SETTINGS),
        )
    }

    @Test
    fun theClosureRowIsAbsentFromTheTreeWhenTheFlagIsOff() {
        assertFalse(
            "the closure row must be absent, not dimmed, when the flag is off",
            rowLabel in readWholeScreen(A11yProbeActivity.SCREEN_SETTINGS_CLOSURE_OFF),
        )
    }

    @Test
    fun turningTheFlagOffChangesNothingElseOnTheScreen() {
        // The gate removes one row and nothing more. Without this, a mistake that hid the whole
        // last section — or the screen — would still pass the two tests above.
        val on = readWholeScreen(A11yProbeActivity.SCREEN_SETTINGS)
        val off = readWholeScreen(A11yProbeActivity.SCREEN_SETTINGS_CLOSURE_OFF)

        assertTrue("the flag-off screen lost more than the closure row: on=$on off=$off", (on - off) == setOf(rowLabel))
        assertTrue("the flag-off screen gained text it should not have: on=$on off=$off", (off - on).isEmpty())
    }

    /**
     * Everything the screen can say, gathered the way a screen reader gets there: scroll to the end.
     *
     * Settings scrolls, and the closure row sits at the bottom of it — well below the fold on a
     * phone. A single read of `rootInActiveWindow` sees only the first viewport, so "the row is not
     * in the tree" would be true of both builds and the test would prove nothing.
     */
    private fun readWholeScreen(screen: String): Set<String> {
        val seen = linkedSetOf<String>()
        withScreen(screen) { root ->
            seen += root.allText()
            repeat(SCROLLS) {
                val scrollable = root.firstScrollable() ?: return@withScreen
                if (!scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                    return@withScreen
                }
                instrumentation.waitForIdleSync()
                SystemClock.sleep(RETRY_MILLIS)
                seen += (instrumentation.uiAutomation.rootInActiveWindow ?: root).allText()
            }
        }
        return seen
    }

    private fun withScreen(
        screen: String,
        assertion: (AccessibilityNodeInfo) -> Unit,
    ) {
        A11yProbeActivity.composed.remove(screen)
        val intent =
            Intent(instrumentation.targetContext, A11yProbeActivity::class.java)
                .putExtra(A11yProbeActivity.SCREEN, screen)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity: Activity = instrumentation.startActivitySync(intent)
        try {
            assertion(awaitComposedRoot(screen))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun AccessibilityNodeInfo.firstScrollable(): AccessibilityNodeInfo? {
        if (isScrollable) return this
        repeat(childCount) { index ->
            getChild(index)?.firstScrollable()?.let { return it }
        }
        return null
    }

    private fun awaitComposedRoot(screen: String): AccessibilityNodeInfo {
        repeat(ATTEMPTS) {
            instrumentation.waitForIdleSync()
            if (A11yProbeActivity.composed.contains(screen)) {
                instrumentation.uiAutomation.rootInActiveWindow?.let { return it }
            }
            SystemClock.sleep(RETRY_MILLIS)
        }
        error("$screen never produced a composed accessibility tree")
    }

    /** Every piece of text in the tree, which is everything a screen reader could announce. */
    private fun AccessibilityNodeInfo.allText(): List<String> {
        val found = mutableListOf<String>()

        fun walk(node: AccessibilityNodeInfo) {
            node.text
                ?.toString()
                ?.takeIf { it.isNotBlank() }
                ?.let { found += it }
            node.contentDescription
                ?.toString()
                ?.takeIf { it.isNotBlank() }
                ?.let { found += it }
            repeat(node.childCount) { index -> node.getChild(index)?.let(::walk) }
        }
        walk(this)
        return found
    }

    private companion object {
        const val ATTEMPTS = 40
        const val RETRY_MILLIS = 100L

        /** Enough to reach the bottom of Settings on a phone; the loop stops early when it does. */
        const val SCROLLS = 8
    }
}
