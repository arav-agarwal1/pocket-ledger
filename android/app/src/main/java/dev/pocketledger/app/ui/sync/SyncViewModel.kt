package dev.pocketledger.app.ui.sync

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.sync.ClockWarning
import dev.pocketledger.app.data.sync.SyncEngine
import dev.pocketledger.app.data.sync.SyncStatus
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * The two things sync ever puts on a screen: §6's chip and §7.5's clock notice.
 *
 * Both flows are owned by singletons that outlive any screen, so this holds no state of its own —
 * a cycle started by saving an entry must not be cancelled because the merchant navigated away, and
 * a warning must not re-appear every time a screen recomposes.
 */
@HiltViewModel
class SyncViewModel
    @Inject
    constructor(
        syncEngine: SyncEngine,
        private val clockWarning: ClockWarning,
    ) : ViewModel() {
        val status: StateFlow<SyncStatus> = syncEngine.status

        val clockWarningVisible: StateFlow<Boolean> = clockWarning.visible

        fun dismissClockWarning() = clockWarning.dismiss()
    }
