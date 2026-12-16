package dev.pocketledger.app.ui.tips

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import dev.pocketledger.app.R

/**
 * `docs/SPEC.md` §12b — the five controls first open points at, in the order it points at them.
 *
 * The order is the order a merchant meets them: the shop he is in, how to find someone in it, the
 * one button that starts a khata, where the totals live, and where everything about him lives. It
 * ends on the profile because that is the one he is least likely to find on his own and the least
 * urgent to have found.
 *
 * **Each names a control that already exists on screen.** A tip pointing at something the app does
 * not have yet is a tip that has to be maintained against a screen it does not belong to, and §12b
 * caps the sequence at five because a sixth would be the first one nobody reads.
 */
enum class TipStep(
    val titleRes: Int,
    val bodyRes: Int,
) {
    SHOP(R.string.tips_shop_title, R.string.tips_shop_body),
    SEARCH(R.string.tips_search_title, R.string.tips_search_body),
    ADD_CUSTOMER(R.string.tips_add_customer_title, R.string.tips_add_customer_body),
    SUMMARY(R.string.tips_summary_title, R.string.tips_summary_body),
    PROFILE(R.string.tips_profile_title, R.string.tips_profile_body),
}

/**
 * Where each spotlit control actually is, in root coordinates.
 *
 * The overlay cannot know: the add-customer button is in `KhataScreen`, the hisaab tab is in
 * `LedgerNavHost`'s bottom bar, and the two are in different subtrees with different padding. So
 * each control reports its own bounds through [tipAnchor] and the overlay reads them here.
 *
 * `boundsInRoot()` rather than anything window- or parent-relative, because the overlay is drawn
 * over the whole `LedgerNavHost` including the bottom bar — one coordinate space for every anchor,
 * whatever it is nested in.
 */
@Stable
class TipAnchors {
    val bounds = mutableStateMapOf<TipStep, Rect>()
}

val LocalTipAnchors = staticCompositionLocalOf { TipAnchors() }

/**
 * Marks this composable as §12b's target for [step].
 *
 * Deliberately inert: it measures and reports, and changes nothing about how the control draws or
 * behaves. A merchant who never sees the tips — the flag is off, or he has seen them already —
 * gets exactly the screen he would have got, and the only cost is one rect recorded per control.
 */
@Composable
fun Modifier.tipAnchor(step: TipStep): Modifier {
    val anchors = LocalTipAnchors.current
    return onGloballyPositioned { coordinates ->
        anchors.bounds[step] = coordinates.boundsInRoot()
    }
}
