package dev.pocketledger.app

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The accessibility floor for the five screens on the merchant's daily path: khata home, one
 * customer, the entry form, the hisaab summary and settings.
 *
 * Two rules, and both are about a shopkeeper holding a phone in one hand:
 *
 * - **48 dp in both dimensions on anything tappable.** Below that a control is missed, and a missed
 *   tap on this app is a mis-keyed amount in someone's ledger. 48 dp is the Material and Android
 *   accessibility minimum and roughly the width of an adult fingertip.
 * - **A name on anything tappable.** A control with neither text nor a content description is a
 *   control TalkBack announces as nothing at all.
 *
 * Then the same five screens are composed at a font scale of 2.0 — the largest a merchant can set —
 * and each has to reach the end of a composition. §19 asks for *"Devanagari rendering at every text
 * size, including the largest amount"*, and a screen that throws at 2.0 never gets that far.
 *
 * **This reads the real accessibility tree rather than Compose's test API.** It is the same public
 * output TalkBack consumes, with the bounds the window manager actually reports, and it avoids
 * Espresso's API-37-incompatible input injector — the reason `LocaleComposeTest` and
 * `LedgerHistoryComposeTest` are written the same way. Screens are hosted by [A11yProbeActivity].
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityAuditTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val density = instrumentation.targetContext.resources.displayMetrics.density

    @Test
    fun everyClickableControlMeetsTheMinimumTouchTarget() {
        val failures = mutableListOf<String>()
        val audited = mutableMapOf<String, Int>()

        A11yProbeActivity.SCREENS.forEach { screen ->
            withScreen(screen) { root ->
                val window = root.screenBounds()
                root.clickableNodes().forEach { candidate ->
                    val node = candidate.node
                    val bounds = Rect().also(node::getBoundsInScreen)
                    if (!node.isVisibleToUser || !window.contains(bounds) || candidate.isClipped(bounds)) return@forEach
                    audited[screen] = audited.getOrDefault(screen, 0) + 1

                    val widthDp = bounds.width() / density
                    val heightDp = bounds.height() / density
                    if (widthDp + TOLERANCE_DP < MINIMUM_TARGET_DP || heightDp + TOLERANCE_DP < MINIMUM_TARGET_DP) {
                        failures +=
                            "$screen: ${node.describe()} is ${widthDp.rounded()}x${heightDp.rounded()} dp, " +
                            "below the ${MINIMUM_TARGET_DP} dp minimum"
                    }
                }
            }
        }

        assertAllScreensContributed(audited)
        assertTrue(failures.joinToString(separator = "\n", prefix = "\n"), failures.isEmpty())
    }

    @Test
    fun everyClickableControlCarriesALabel() {
        val failures = mutableListOf<String>()
        val audited = mutableMapOf<String, Int>()

        A11yProbeActivity.SCREENS.forEach { screen ->
            withScreen(screen) { root ->
                root.clickableNodes().forEach { (node, _) ->
                    if (!node.isVisibleToUser) return@forEach
                    audited[screen] = audited.getOrDefault(screen, 0) + 1

                    // Compose emits a clickable container as its own node with the row's `Text`
                    // children hanging off it rather than folded into it, which is the tree a
                    // screen reader aggregates when focus lands on the container. So the label may
                    // sit on the node or on something under it — what must never happen is neither,
                    // which is a control TalkBack announces as nothing at all.
                    if (node.labelInSubtree().isBlank()) {
                        failures +=
                            "$screen: a clickable node at ${Rect().also(node::getBoundsInScreen).toShortString()} " +
                            "has no text and no content description, on it or anywhere under it"
                    }
                }
            }
        }

        assertAllScreensContributed(audited)
        assertTrue(failures.joinToString(separator = "\n", prefix = "\n"), failures.isEmpty())
    }

    /**
     * An audit that walked no controls passes every assertion in it, so the count is checked rather
     * than assumed: a screen that stops rendering, or stops being reachable from the probe, fails
     * here instead of quietly going uncovered.
     */
    private fun assertAllScreensContributed(audited: Map<String, Int>) {
        val silent = A11yProbeActivity.SCREENS.filter { audited.getOrDefault(it, 0) == 0 }
        assertTrue("no clickable control was audited on: $silent", silent.isEmpty())
    }

    /**
     * §19: *"Devanagari rendering at every text size, including the largest amount."* 2.0 is the top
     * of the system font-size slider, and the entry screen's amount is already 48 sp before it.
     *
     * A composition that throws takes the process with it, so the failure this asserts on is the
     * quieter one: the screen renders but never reaches the end of a composition.
     */
    @Test
    fun everyScreenComposesAtTheLargestFontScale() {
        A11yProbeActivity.SCREENS.forEach { screen ->
            withScreen(screen, fontScale = LARGEST_FONT_SCALE) { root ->
                assertTrue(
                    "$screen did not finish composing at font scale $LARGEST_FONT_SCALE",
                    A11yProbeActivity.composed.contains(screen),
                )
                assertTrue("$screen composed at font scale $LARGEST_FONT_SCALE but drew nothing", root.nodeCount() > 1)
            }
        }
    }

    private fun withScreen(
        screen: String,
        fontScale: Float = 1f,
        assertion: (AccessibilityNodeInfo) -> Unit,
    ) {
        A11yProbeActivity.composed.remove(screen)
        val intent =
            Intent(instrumentation.targetContext, A11yProbeActivity::class.java)
                .putExtra(A11yProbeActivity.SCREEN, screen)
                .putExtra(A11yProbeActivity.FONT_SCALE, fontScale)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity: Activity = instrumentation.startActivitySync(intent)
        try {
            assertion(awaitComposedRoot(screen))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    /** Waits for the probe to report a finished composition *and* for its tree to be readable. */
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

    private fun AccessibilityNodeInfo.screenBounds(): Rect = Rect().also(::getBoundsInScreen)

    /**
     * A clickable node together with the viewport of the nearest scrolling ancestor, if it has one.
     *
     * A row sitting across the fold of a scroll container reports bounds clipped to that container,
     * so measuring it would measure the fold rather than the control. [isClipped] drops those. The
     * rows above the fold are the same composable, so no control shape goes unaudited — and a bar
     * pinned outside any scroll container, which is where the primary CTA lives, is never dropped.
     */
    private data class Candidate(
        val node: AccessibilityNodeInfo,
        val viewport: Rect?,
    ) {
        fun isClipped(bounds: Rect): Boolean {
            val clip = viewport ?: return false
            return bounds.top <= clip.top || bounds.bottom >= clip.bottom ||
                bounds.left <= clip.left || bounds.right >= clip.right
        }
    }

    private fun AccessibilityNodeInfo.clickableNodes(): List<Candidate> {
        val found = mutableListOf<Candidate>()

        fun walk(
            node: AccessibilityNodeInfo,
            viewport: Rect?,
        ) {
            if (node.isClickable) found += Candidate(node, viewport)
            val nested = if (node.isScrollable) Rect().also(node::getBoundsInScreen) else viewport
            repeat(node.childCount) { index -> node.getChild(index)?.let { walk(it, nested) } }
        }
        walk(this, null)
        return found
    }

    /** Everything a screen reader can read out of this node and its descendants, concatenated. */
    private fun AccessibilityNodeInfo.labelInSubtree(): String {
        val parts = StringBuilder()

        fun walk(node: AccessibilityNodeInfo) {
            node.text?.let(parts::append)
            node.contentDescription?.let(parts::append)
            repeat(node.childCount) { index -> node.getChild(index)?.let(::walk) }
        }
        walk(this)
        return parts.toString()
    }

    private fun AccessibilityNodeInfo.nodeCount(): Int {
        var total = 1
        repeat(childCount) { index -> getChild(index)?.let { total += it.nodeCount() } }
        return total
    }

    /** Enough to find the control in the source without printing a merchant's data into a log. */
    private fun AccessibilityNodeInfo.describe(): String {
        val label = contentDescription?.toString() ?: text?.toString() ?: className?.toString().orEmpty()
        return "\"$label\""
    }

    private fun Float.rounded(): String = String.format(java.util.Locale.ROOT, "%.1f", this)

    private companion object {
        const val MINIMUM_TARGET_DP = 48f

        /** Bounds come back as integer pixels, so a target laid out at exactly 48 dp can round down. */
        const val TOLERANCE_DP = 0.5f
        const val LARGEST_FONT_SCALE = 2.0f
        const val ATTEMPTS = 100
        const val RETRY_MILLIS = 20L
    }
}
