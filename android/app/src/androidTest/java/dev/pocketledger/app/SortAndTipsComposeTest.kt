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
 * `docs/SPEC.md` §7.7's sort control and §12b's coach marks, as they actually render.
 *
 * Both are geometry as much as logic — the control has to reach the merchant from inside a fixed
 * header, and the overlay measures real controls through `boundsInRoot()` and positions a card
 * against them. A unit test over the view models cannot see either. Reading the accessibility tree
 * rather than Compose's test API for the reason [LedgerHistoryComposeTest] gives: it is the output
 * TalkBack consumes, and it avoids Espresso's API-37-incompatible input injector.
 */
@RunWith(AndroidJUnit4::class)
class SortAndTipsComposeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    // --- §7.7 --------------------------------------------------------------------------------

    @Test
    fun theSortControlNamesTheCurrentOrderingWithoutBeingOpened() {
        withProbe(LocaleProbeActivity.MODE_SORT) { root ->
            val text = root.allText()
            // P8's lesson applied to this control: what the list is sorted by is exactly the thing
            // a merchant needs to know *without* tapping, because it explains why a name is not
            // where he expected it.
            assertTrue("the sort label is missing: $text", context.getString(R.string.home_sort_label) in text)
            assertTrue(
                "the current ordering should be named on the row: $text",
                context.getString(R.string.home_sort_outstanding) in text,
            )
            assertTrue(context.getString(R.string.cd_sort) in text)
        }
    }

    @Test
    fun openingTheControlOffersEveryOrderingAndChangingItUpdatesTheRow() {
        withProbe(LocaleProbeActivity.MODE_SORT) { root ->
            assertTrue(root.findClickableContainingText(context.getString(R.string.home_sort_label))!!.performAction(CLICK))

            val sheet = awaitText(context.getString(R.string.home_sort_title)).let { awaitAccessibilityRoot() }
            val offered = sheet.allText()
            listOf(
                R.string.home_sort_outstanding,
                R.string.home_sort_name,
                R.string.home_sort_recent_activity,
                R.string.home_sort_oldest_activity,
                R.string.home_sort_newest,
            ).forEach { label ->
                assertTrue("${context.getString(label)} is not offered: $offered", context.getString(label) in offered)
            }

            assertTrue(
                sheet
                    .findClickableContainingText(context.getString(R.string.home_sort_name))!!
                    .performAction(CLICK),
            )

            // The row now names what he chose, which is the whole point of naming it at all — and
            // the sheet is gone. Polled together rather than read off one snapshot: the click and
            // the recomposition are not the same frame, and grabbing the root straight after the
            // action reads the tree as it was before it.
            val after =
                awaitNode { node ->
                    node.takeIf {
                        val text = it.allText()
                        context.getString(R.string.home_sort_title) !in text &&
                            context.getString(R.string.home_sort_name) in text
                    }
                }.allText()

            assertTrue(context.getString(R.string.home_sort_label) in after)
            assertFalse(
                "the outstanding ordering should no longer be named on the row: $after",
                context.getString(R.string.home_sort_outstanding) in after,
            )
        }
    }

    // --- §12b --------------------------------------------------------------------------------

    @Test
    fun theTipsOverlayShowsTheFirstStepOverTheKhata() {
        withProbe(LocaleProbeActivity.MODE_TIPS) { root ->
            val text = root.allText()
            assertTrue("the first tip is missing: $text", context.getString(R.string.tips_shop_title) in text)
            assertTrue(context.getString(R.string.tips_shop_body) in text)
            // §12b: Skip is on every step, starting with the first.
            assertTrue(context.getString(R.string.tips_skip) in text)
            assertTrue(context.getString(R.string.tips_next) in text)
            // The khata is still underneath — this is an overlay, not a screen in front of it.
            assertTrue("the screen beneath should still be composed: $text", "Retail Counter" in text)
        }
    }

    /**
     * Every step renders, in order, and the last one ends the sequence.
     *
     * The step that matters most here is the add-customer button: it sits at the bottom of the
     * screen, so its card has to flip above the spotlight rather than below it. A card positioned
     * off-screen would leave the merchant looking at a hole with no explanation and no way past it
     * except Skip.
     */
    @Test
    fun everyStepRendersAndTheLastOneEndsTheSequence() {
        withProbe(LocaleProbeActivity.MODE_TIPS) { root ->
            assertTrue(context.getString(R.string.tips_shop_title) in root.allText())
            val steps =
                listOf(
                    R.string.tips_shop_title to R.string.tips_next,
                    R.string.tips_search_title to R.string.tips_next,
                    R.string.tips_add_customer_title to R.string.tips_next,
                    R.string.tips_summary_title to R.string.tips_next,
                    R.string.tips_profile_title to R.string.tips_done,
                )

            steps.forEachIndexed { index, (title, cta) ->
                // Wait for the step rather than reading whatever the tree held after the last
                // click: the action and the recomposition it causes are not the same frame.
                val current =
                    awaitNode { node -> node.takeIf { context.getString(title) in it.allText() } }
                val text = current.allText()
                assertTrue(
                    "the CTA should read ${context.getString(cta)} on step ${index + 1}: $text",
                    context.getString(cta) in text,
                )
                assertTrue(current.findClickableContainingText(context.getString(cta))!!.performAction(CLICK))
            }

            // Finished: the overlay is gone and the khata is plainly reachable.
            val after =
                awaitNode { node ->
                    node.takeIf { context.getString(R.string.tips_skip) !in it.allText() }
                }.allText()
            assertTrue("the khata should be usable straight away: $after", context.getString(R.string.home_add_customer) in after)
        }
    }

    @Test
    fun skipEndsTheSequenceFromTheFirstStep() {
        withProbe(LocaleProbeActivity.MODE_TIPS) { root ->
            assertTrue(root.findClickableContainingText(context.getString(R.string.tips_skip))!!.performAction(CLICK))

            awaitNode { node ->
                node.takeIf { context.getString(R.string.tips_shop_title) !in it.allText() }
            }
            val after = awaitAccessibilityRoot().allText()
            assertFalse(context.getString(R.string.tips_skip) in after)
            assertTrue("the khata should be usable straight away: $after", context.getString(R.string.home_add_customer) in after)
        }
    }

    // --- probe plumbing, as in `LedgerHistoryComposeTest` ----------------------------------------

    private fun withProbe(
        mode: String,
        assertion: (AccessibilityNodeInfo) -> Unit,
    ) {
        val intent =
            Intent(context, LocaleProbeActivity::class.java)
                .putExtra(LocaleProbeActivity.MODE, mode)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            assertion(awaitAccessibilityRoot())
        } finally {
            activity.finish()
        }
    }

    private fun awaitText(text: String): AccessibilityNodeInfo = awaitNode { root -> root.findByText(text) }

    private fun awaitAccessibilityRoot(): AccessibilityNodeInfo = awaitNode { root -> root }

    private fun awaitNode(find: (AccessibilityNodeInfo) -> AccessibilityNodeInfo?): AccessibilityNodeInfo {
        repeat(ACCESSIBILITY_ATTEMPTS) {
            instrumentation.waitForIdleSync()
            instrumentation.uiAutomation.rootInActiveWindow?.let { root ->
                find(root)?.let { return it }
            }
            SystemClock.sleep(ACCESSIBILITY_RETRY_MILLIS)
        }
        error("Expected Compose accessibility node did not become available")
    }

    private fun AccessibilityNodeInfo.findByText(expected: String): AccessibilityNodeInfo? {
        if (text?.toString() == expected) return this
        repeat(childCount) { index ->
            getChild(index)?.findByText(expected)?.let { return it }
        }
        return null
    }

    private fun AccessibilityNodeInfo.findClickableContainingText(expected: String): AccessibilityNodeInfo? {
        if (isClickable && allText().contains(expected)) return this
        repeat(childCount) { index ->
            getChild(index)?.findClickableContainingText(expected)?.let { return it }
        }
        return null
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
        const val CLICK = AccessibilityNodeInfo.ACTION_CLICK
        const val ACCESSIBILITY_ATTEMPTS = 100
        const val ACCESSIBILITY_RETRY_MILLIS = 20L
    }
}
