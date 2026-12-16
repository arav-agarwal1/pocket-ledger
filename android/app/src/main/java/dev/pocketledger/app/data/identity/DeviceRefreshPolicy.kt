package dev.pocketledger.app.data.identity

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

interface DeviceRefreshPolicy {
    fun due(nowMillis: Long = System.currentTimeMillis()): Boolean

    fun markSucceeded(nowMillis: Long = System.currentTimeMillis())
}

object AlwaysDueDeviceRefreshPolicy : DeviceRefreshPolicy {
    override fun due(nowMillis: Long) = true

    override fun markSucceeded(nowMillis: Long) = Unit
}

/** The client-side half of §4.1's rolling 24-hour gate. The server independently guards writes. */
@Singleton
class AndroidDeviceRefreshPolicy
    @Inject
    constructor(
        @param:ApplicationContext context: Context,
    ) : DeviceRefreshPolicy {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        override fun due(nowMillis: Long): Boolean {
            val last = prefs.getLong(KEY_LAST_SUCCESS, 0L)
            return last == 0L || nowMillis - last >= INTERVAL.toMillis()
        }

        override fun markSucceeded(nowMillis: Long) {
            prefs.edit { putLong(KEY_LAST_SUCCESS, nowMillis) }
        }

        private companion object {
            const val PREFS = "device_refresh"
            const val KEY_LAST_SUCCESS = "last_success_at"
            val INTERVAL: Duration = Duration.ofHours(24)
        }
    }
