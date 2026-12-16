package dev.pocketledger.app

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Compose accessibility output for multi-shop and retained-ledger history.
 *
 * The repository's API-37 emulator cannot use Espresso's obsolete `InputManager.getInstance`
 * injector. Accessibility actions still drive the actual Compose click semantics and are the same
 * public tree TalkBack receives.
 */
@RunWith(AndroidJUnit4::class)
class LedgerHistoryComposeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /**
     * One shop still offers the switcher, and what it offers him is his second one.
     *
     * It used to be hidden below two shops, which put the way to a second shop behind having one —
     * the merchant had no way of knowing the header did anything. So the chevron is always drawn and
     * `settings_add_shop` is in the sheet it opens.
     */
    @Test
    fun shopSwitcherIsOfferedWithOneShopAndLeadsToASecond() {
        withProbe(LocaleProbeActivity.MODE_ONE_SHOP) { root ->
            assertTrue(root.allText().contains("Retail Counter"))
            assertTrue(root.allText().contains(context.getString(R.string.cd_switch_shop)))
            assertTrue(root.findClickableContainingText("Retail Counter")!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            awaitText(context.getString(R.string.settings_add_shop))
        }
    }

    @Test
    fun secondShopMakesSwitcherShowTheActiveShopAndSwitchBothRows() {
        withProbe(LocaleProbeActivity.MODE_TWO_SHOPS) { root ->
            assertTrue(root.allText().contains(context.getString(R.string.cd_switch_shop)))
            assertTrue(root.findClickableContainingText("Retail Counter")!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            awaitText(context.getString(R.string.shop_active_label))
            val dialog = awaitAccessibilityRoot()
            assertTrue(dialog.allText().contains("Wholesale Counter"))
            assertTrue(dialog.findClickableContainingText("Wholesale Counter")!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            // The sheet is gone — `shop_active_label` appears only in it — and the header's own
            // switcher now names the shop he moved to. Not `shop_switch_title`, which is word for
            // word `cd_switch_shop` and so is on screen either way.
            awaitNode { activeRoot ->
                activeRoot
                    .findClickableContainingText("Wholesale Counter")
                    ?.takeIf {
                        it.allText().contains(context.getString(R.string.cd_switch_shop)) &&
                            !activeRoot.allText().contains(context.getString(R.string.shop_active_label))
                    }
            }
        }
    }

    @Test
    fun deletedEntryIsStillRenderedWithItsRemovedTreatment() {
        withProbe(LocaleProbeActivity.MODE_DELETED_ENTRY) { root ->
            assertTrue(root.allText().contains(context.getString(R.string.entry_gave)))
            assertTrue(root.allText().contains(context.getString(R.string.entry_deleted_label)))
        }
    }

    @Test
    fun deletedCustomerAndEditHistoryExposeRetainedRows() {
        withProbe(LocaleProbeActivity.MODE_HISTORY) { root ->
            val text = root.allText()
            assertTrue(text.contains(context.getString(R.string.customer_deleted_label)))
            assertTrue(text.contains("Ramesh"))
            assertTrue(text.contains(context.getString(R.string.entry_history_current)))
            assertTrue(text.contains(context.getString(R.string.entry_history_previous)))
        }
    }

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

    private fun AccessibilityNodeInfo.findByDescription(expected: String): AccessibilityNodeInfo? {
        if (contentDescription?.toString() == expected) return this
        repeat(childCount) { index ->
            getChild(index)?.findByDescription(expected)?.let { return it }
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
        const val ACCESSIBILITY_ATTEMPTS = 100
        const val ACCESSIBILITY_RETRY_MILLIS = 20L
    }
}
