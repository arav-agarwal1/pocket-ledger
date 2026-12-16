package dev.pocketledger.app.data.sync

import dev.pocketledger.app.data.local.dao.AppStateDao
import dev.pocketledger.app.data.local.entity.AppStateEntity
import dev.pocketledger.app.data.repo.AppState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * §7.5: *"If `|client_ts - server_time| > 24h`, the push response sets `clock_skew: true` and the
 * app shows `entry_clock_warning` once per 24h."*
 *
 * The `clock_skew` field is on the push response; this is the
 * once-per-24h half of the same rule, gated on `app_state.clock_warning_shown_at` — §2 declares that
 * key and phase 4 is where it is first written.
 *
 * **The check is worth having because a wrong device clock is silent.** `entry_date` defaults to
 * the phone's own date, so a handset two days behind files every entry into the wrong day and every
 * §7.4 period total is quietly wrong. Nothing else in v1 can notice that; the server comparing
 * `client_ts` against its own clock is the only cross-check there is.
 *
 * The notice is not blocking (§6 allows the chip as the only blocking-free indicator, and §13 keeps
 * anything else out of the merchant's way). The persisted timestamp is what enforces "once per
 * 24h"; [visible] is only whether it is on screen right now, so a relaunch inside the window shows
 * nothing.
 */
@Singleton
class ClockWarning
    @Inject
    constructor(
        private val appStateDao: AppStateDao,
        private val clock: Clock,
    ) {
        private val shown = MutableStateFlow(false)
        val visible: StateFlow<Boolean> = shown.asStateFlow()

        suspend fun onPushResponse(clockSkew: Boolean) {
            if (!clockSkew) return
            val now = clock.millis()
            val lastShown = appStateDao.find(AppState.CLOCK_WARNING_SHOWN_AT)?.toLongOrNull()
            if (lastShown != null && now - lastShown < WINDOW_MILLIS) return

            appStateDao.upsert(AppStateEntity(AppState.CLOCK_WARNING_SHOWN_AT, now.toString()))
            shown.value = true
        }

        fun dismiss() {
            shown.value = false
        }

        private companion object {
            val WINDOW_MILLIS = Duration.ofHours(24).toMillis()
        }
    }
