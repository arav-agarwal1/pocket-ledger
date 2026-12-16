package dev.pocketledger.app.ui.flags

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pocketledger.app.data.repo.FeatureFlagRepository
import dev.pocketledger.app.data.repo.FeatureFlags
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * §12's flags, for the places that decide what exists rather than what a screen shows.
 *
 * The navigation graph is the case this was written for: whether a route is registered at all is
 * not screen state, and reading it out of the screen's own view model would mean the screen has to
 * exist before the app can decide whether it should.
 *
 * Nothing here suspends or fetches. The map was loaded once by [dev.pocketledger.app.platform.update.VersionGate]
 * on cold start; this is the same in-memory snapshot, and a lookup against it is a map read.
 * Invariant 7 lives or dies on that being true.
 */
@HiltViewModel
class FeatureFlagsViewModel
    @Inject
    constructor(
        repository: FeatureFlagRepository,
    ) : ViewModel() {
        val flags: StateFlow<FeatureFlags> = repository.flags
    }
