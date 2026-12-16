package dev.pocketledger.app.ui.tips

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.EventSink
import dev.pocketledger.app.data.repo.FeatureFlagKeys
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.KhataPreferencesRepository
import dev.pocketledger.app.data.repo.NoOpEventSink
import dev.pocketledger.app.data.repo.RemoteSettingsRepository
import dev.pocketledger.app.data.repo.emitBestEffort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * §12b's five coach marks: whether they run, where they are, and the fact that they never run twice.
 *
 * Nothing here touches the network or blocks a frame. The khata screen composes and is usable
 * whatever this decides; the overlay arrives on top of it a moment later or not at all.
 */
@HiltViewModel
class TipsViewModel
    @Inject
    constructor(
        private val preferences: KhataPreferencesRepository,
        private val events: EventSink = NoOpEventSink,
        featureFlags: FeatureFlagRepository,
        remoteSettings: RemoteSettingsRepository,
    ) : ViewModel() {
        /**
         * §12's flag and §12a's cap, both instant local reads against maps the cold start loaded.
         *
         * The cap trims from the end rather than choosing which five to keep. The order in
         * [TipStep] is the order a merchant meets these controls, so the last one dropped is
         * always the least urgent — which is the only trimming rule that stays right without
         * someone re-deciding it every time the number moves.
         */
        private val enabled =
            featureFlags.isEnabled(FeatureFlagKeys.TIPS_ENABLED, default = FeatureFlagKeys.TIPS_ENABLED_DEFAULT)
        private val steps = TipStep.entries.take(remoteSettings.current().tipsMaxSteps())

        private val mutableState = MutableStateFlow(TipsState())
        val state: StateFlow<TipsState> = mutableState.asStateFlow()

        /**
         * Decide once, when the khata screen first appears.
         *
         * §12b puts these on the khata *after* P2, and nothing here has to enforce that:
         * `BootstrapScreen` composes `ShopSetupScreen` **instead of** `LedgerNavHost` until the
         * shop has a name, so a merchant who has not finished setup has not reached the screen
         * this overlay is drawn on. Re-checking it here would be a second copy of a rule that is
         * already structural, and the copy is the one that would go stale.
         */
        fun start() {
            if (mutableState.value.visible || steps.isEmpty() || !enabled) return
            viewModelScope.launch {
                if (preferences.tipsCompleted()) return@launch
                mutableState.value = TipsState(visible = true, index = 0, steps = steps)
                events.emitBestEffort("tips_shown")
                events.emitBestEffort("tips_step_view", mapOf("index" to 0))
            }
        }

        /** Advance, or finish on the last one. */
        fun next() {
            val current = mutableState.value
            if (!current.visible) return
            val nextIndex = current.index + 1
            if (nextIndex >= current.steps.size) {
                finish("tips_completed", props = emptyMap())
                return
            }
            mutableState.value = current.copy(index = nextIndex)
            viewModelScope.launch { events.emitBestEffort("tips_step_view", mapOf("index" to nextIndex)) }
        }

        /**
         * Skip, from any step.
         *
         * Ends the sequence for good, exactly as finishing does — §12b writes one flag for both
         * outcomes, because the question it answers is "has this merchant been shown the tips" and
         * a merchant who tapped Skip has been. The index travels with the event: *where* merchants
         * give up is the only thing that says whether there are too many.
         */
        fun skip() {
            val current = mutableState.value
            if (!current.visible) return
            finish("tips_skipped", mapOf("index" to current.index))
        }

        private fun finish(
            event: String,
            props: Map<String, Any?>,
        ) {
            mutableState.value = TipsState()
            viewModelScope.launch {
                // The flag first. It is the part that must survive: an event lost is a number
                // missing from a dashboard, and a flag lost is a merchant shown the tips again
                // every time he opens his khata.
                preferences.markTipsCompleted()
                events.emitBestEffort(event, props)
            }
        }
    }

data class TipsState(
    val visible: Boolean = false,
    val index: Int = 0,
    val steps: List<TipStep> = emptyList(),
) {
    val current: TipStep? get() = steps.getOrNull(index)

    val isLast: Boolean get() = index == steps.lastIndex
}
